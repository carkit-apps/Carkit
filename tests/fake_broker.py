#!/usr/bin/env python3
"""A small MQTT 3.1.1 broker for the emulator tests of the Home Assistant bridge (stands in for Home Assistant's
Mosquitto; it is never pointed at anything real).

    py -3 -I -X utf8 tests\\fake_broker.py [--port 18830] [--control 18831] [--user carkit --password ...]
                                            [--tls-cert cert.pem --tls-key key.pem]   (MQTT over TLS on --port)

It listens on 127.0.0.1 only; the emulator reaches it as 10.0.2.2. What it does, like Mosquitto: CONNECT (user name
and password checked when --user is given: CONNACK 4 otherwise), clean sessions only, SUBSCRIBE with + and #,
PUBLISH QoS 0 and 1 (PUBACK), retained messages (an empty one deletes), the last will (published when a connection
ends without DISCONNECT, or when the client is silent for 1.5 times its keep-alive; dropped when a second connection
takes its client id over, as Mosquitto does), PINGREQ. Nothing is queued for a client that is not connected.

Control, over HTTP on 127.0.0.1:<control> (used by tests\\emulator.ps1):
    GET  /log?since=N           every PUBLISH the broker took in (from clients and from /publish, and the wills), from index N
    GET  /retained              the retained messages: topic -> payload
    GET  /clients               the connections open now and every CONNECT seen (client id, user, will, keep-alive)
    POST /publish?topic=..&payload=..&retain=0|1&qos=0|1   publish as if Home Assistant had (to the subscribers)
    POST /kick                  close every client connection abruptly (their wills are published)
    POST /down                  stop listening and close every connection (the broker is gone)
    POST /up                    listen again
    POST /quit
"""
import argparse
import json
import socket
import ssl
import sys
import threading
import time
from http.server import BaseHTTPRequestHandler, HTTPServer
from urllib.parse import parse_qsl, urlparse

CONNECT, CONNACK, PUBLISH, PUBACK, SUBSCRIBE, SUBACK, PINGREQ, PINGRESP, DISCONNECT = 1, 2, 3, 4, 8, 9, 12, 13, 14


def enc_len(n):
    out = bytearray()
    while True:
        b = n % 128
        n //= 128
        out.append(b | (0x80 if n else 0))
        if not n:
            return bytes(out)


def packet(first, body):
    return bytes([first]) + enc_len(len(body)) + body


def mstr(s):
    b = s.encode('utf-8') if isinstance(s, str) else s
    return len(b).to_bytes(2, 'big') + b


def matches(pattern, topic):
    p, t = pattern.split('/'), topic.split('/')
    for i, part in enumerate(p):
        if part == '#':
            return True
        if i >= len(t):
            return False
        if part != '+' and part != t[i]:
            return False
    return len(p) == len(t)


class Client:
    def __init__(self, broker, sock, addr):
        self.broker, self.sock, self.addr = broker, sock, addr
        self.id = ''
        self.user = None
        self.will = None
        self.keepalive = 0
        self.subs = []
        self.connected = False
        self.clean_end = False
        self.wlock = threading.Lock()
        self.next_id = 1

    def send(self, data):
        with self.wlock:
            try:
                self.sock.sendall(data)
                return True
            except OSError:
                return False

    def recv_exact(self, n):
        buf = b''
        while len(buf) < n:
            chunk = self.sock.recv(n - len(buf))
            if not chunk:
                raise EOFError
            buf += chunk
        return buf

    def read_packet(self):
        first = self.recv_exact(1)[0]
        n, mul = 0, 1
        for _ in range(4):
            b = self.recv_exact(1)[0]
            n += (b & 0x7F) * mul
            if not b & 0x80:
                break
            mul *= 128
        return first, (self.recv_exact(n) if n else b'')

    def deliver(self, topic, payload, qos, retain):
        q = min(qos, 1)
        body = mstr(topic)
        if q:
            body += self.next_id.to_bytes(2, 'big')
            self.next_id = self.next_id % 65535 + 1
        body += payload
        self.send(packet((PUBLISH << 4) | (q << 1) | (1 if retain else 0), body))

    def run(self):
        b = self.broker
        try:
            if b.tls:
                self.sock.settimeout(10)
                self.sock = b.tls.wrap_socket(self.sock, server_side=True)
                self.sock.settimeout(None)
            first, body = self.read_packet()
            if first >> 4 != CONNECT:
                return
            i = 0
            ln = int.from_bytes(body[0:2], 'big'); proto = body[2:2 + ln].decode(); i = 2 + ln
            level = body[i]; flags = body[i + 1]; self.keepalive = int.from_bytes(body[i + 2:i + 4], 'big'); i += 4
            ln = int.from_bytes(body[i:i + 2], 'big'); self.id = body[i + 2:i + 2 + ln].decode(); i += 2 + ln
            if flags & 0x04:
                ln = int.from_bytes(body[i:i + 2], 'big'); wt = body[i + 2:i + 2 + ln].decode(); i += 2 + ln
                ln = int.from_bytes(body[i:i + 2], 'big'); wp = body[i + 2:i + 2 + ln]; i += 2 + ln
                self.will = (wt, wp, (flags >> 3) & 3, bool(flags & 0x20))
            password = None
            if flags & 0x80:
                ln = int.from_bytes(body[i:i + 2], 'big'); self.user = body[i + 2:i + 2 + ln].decode(); i += 2 + ln
            if flags & 0x40:
                ln = int.from_bytes(body[i:i + 2], 'big'); password = body[i + 2:i + 2 + ln].decode(); i += 2 + ln
            record = {'at': time.time(), 'clientId': self.id, 'user': self.user, 'passwordGiven': password is not None,
                      'cleanSession': bool(flags & 0x02), 'keepAlive': self.keepalive, 'protocol': proto, 'level': level,
                      'will': None if not self.will else {'topic': self.will[0], 'payload': self.will[1].decode('utf-8', 'replace'),
                                                         'qos': self.will[2], 'retain': self.will[3]}, 'addr': self.addr[0]}
            if proto != 'MQTT' or level != 4:
                self.send(packet(CONNACK << 4, b'\x00\x01'))
                record['refused'] = 'protocol'
                b.note_connect(record)
                return
            if b.user is not None and (self.user != b.user or password != b.password):
                self.send(packet(CONNACK << 4, b'\x00\x04'))
                record['refused'] = 'bad user name or password'
                b.note_connect(record)
                self.will = None
                return
            b.note_connect(record)
            b.take_over(self)
            self.connected = True
            self.send(packet(CONNACK << 4, b'\x00\x00'))
            if self.keepalive:
                self.sock.settimeout(self.keepalive * 1.5)
            while True:
                try:
                    first, body = self.read_packet()
                except socket.timeout:
                    b.note('keep-alive timeout for ' + self.id)
                    return
                t = first >> 4
                if t == PUBLISH:
                    qos = (first >> 1) & 3
                    retain = bool(first & 1)
                    ln = int.from_bytes(body[0:2], 'big')
                    topic = body[2:2 + ln].decode('utf-8', 'replace')
                    j = 2 + ln
                    if qos:
                        pid = body[j:j + 2]; j += 2
                        self.send(packet(PUBACK << 4, pid))
                    b.publish(topic, body[j:], qos, retain, self.id)
                elif t == SUBSCRIBE:
                    pid = body[0:2]
                    j = 2
                    codes = b''
                    new = []
                    while j < len(body):
                        ln = int.from_bytes(body[j:j + 2], 'big')
                        f = body[j + 2:j + 2 + ln].decode()
                        q = body[j + 2 + ln]
                        j += 3 + ln
                        allowed = b.allowed_sub(self.user, f)
                        codes += bytes([min(q, 1) if allowed else 0x80])
                        if allowed:
                            self.subs.append((f, min(q, 1)))
                            new.append((f, min(q, 1)))
                    self.send(packet(SUBACK << 4, pid + codes))
                    b.note('subscribe ' + self.id + ' ' + json.dumps([f for f, _ in new]))
                    for f, q in new:
                        for topic, payload in b.retained_matching(f):
                            self.deliver(topic, payload, q, True)
                elif t == PINGREQ:
                    self.send(packet(PINGRESP << 4, b''))
                elif t == DISCONNECT:
                    self.clean_end = True
                    return
                elif t == PUBACK:
                    pass
        except ssl.SSLError as e:
            b.note('TLS handshake or read failed: %s' % e)
        except (EOFError, OSError, IndexError, UnicodeDecodeError):
            pass
        finally:
            b.gone(self)


class Broker:
    def __init__(self, port, user, password, deny, tls=None):
        self.port, self.user, self.password = port, user, password
        self.tls = tls
        self.deny = deny          # topic filters the test user may not subscribe to
        self.lock = threading.RLock()
        self.clients = []
        self.retained = {}
        self.log = []
        self.connects = []
        self.notes = []
        self.server = None
        self.up()

    def up(self):
        with self.lock:
            if self.server:
                return
            s = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
            s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            s.bind(('127.0.0.1', self.port))
            s.listen(8)
            self.server = s
            threading.Thread(target=self.accept_loop, args=(s,), daemon=True).start()
            self.note('listening on 127.0.0.1:%d' % self.port)

    def down(self):
        with self.lock:
            s, self.server = self.server, None
            clients = list(self.clients)
        if s:
            try:
                s.close()
            except OSError:
                pass
        for c in clients:
            c.will = None             # the broker itself is gone: nobody is left to hear a will
            self.close(c)
        self.note('down')

    def accept_loop(self, s):
        while True:
            try:
                sock, addr = s.accept()
            except OSError:
                return
            c = Client(self, sock, addr)
            threading.Thread(target=c.run, daemon=True).start()

    def note(self, text):
        with self.lock:
            self.notes.append({'at': time.time(), 'text': text})
            del self.notes[:-200]
        print(text, flush=True)

    def note_connect(self, rec):
        with self.lock:
            self.connects.append(rec)
        print('connect', json.dumps(rec), flush=True)

    def take_over(self, client):
        with self.lock:
            old = [c for c in self.clients if c.id == client.id and c is not client]
            self.clients.append(client)
        for c in old:
            # like Mosquitto (connect__on_authorised: will__clear on the old context): the old connection's will is
            # dropped, not published, so it cannot overwrite what the new connection says
            self.note('client id %s taken over by a new connection (its will is dropped)' % c.id)
            c.will = None
            self.close(c)

    def close(self, c):
        try:
            c.sock.shutdown(socket.SHUT_RDWR)
        except OSError:
            pass
        try:
            c.sock.close()
        except OSError:
            pass

    def gone(self, c):
        with self.lock:
            was = c in self.clients
            if was:
                self.clients.remove(c)
        try:
            c.sock.close()
        except OSError:
            pass
        if was and not c.clean_end and c.will:
            t, p, q, r = c.will
            self.note('will of %s published: %s=%s' % (c.id, t, p.decode('utf-8', 'replace')))
            self.publish(t, p, q, r, c.id + ' (will)')
        if was:
            self.note('%s disconnected (%s)' % (c.id, 'DISCONNECT' if c.clean_end else 'no DISCONNECT'))

    def allowed_sub(self, user, f):
        return not any(matches(d, f) or d == f for d in self.deny)

    def retained_matching(self, f):
        with self.lock:
            return [(t, p) for t, p in self.retained.items() if matches(f, t)]

    def publish(self, topic, payload, qos, retain, source):
        with self.lock:
            self.log.append({'i': len(self.log), 'at': time.time(), 'topic': topic, 'payload': payload.decode('utf-8', 'replace'),
                             'qos': qos, 'retain': retain, 'from': source})
            if retain:
                if payload:
                    self.retained[topic] = payload
                else:
                    self.retained.pop(topic, None)
            targets = [(c, q) for c in self.clients for f, q in c.subs if matches(f, topic)]
        sent = set()
        for c, q in targets:
            if id(c) in sent:
                continue
            sent.add(id(c))
            c.deliver(topic, payload, min(q, qos), False)


def control(broker, port, stop):
    class H(BaseHTTPRequestHandler):
        def log_message(self, *a):
            pass

        def reply(self, obj, code=200):
            body = json.dumps(obj).encode()
            self.send_response(code)
            self.send_header('Content-Type', 'application/json')
            self.send_header('Content-Length', str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def do_GET(self):
            u = urlparse(self.path)
            q = dict(parse_qsl(u.query))
            with broker.lock:
                if u.path == '/log':
                    self.reply(broker.log[int(q.get('since', '0')):])
                elif u.path == '/retained':
                    self.reply({t: p.decode('utf-8', 'replace') for t, p in broker.retained.items()})
                elif u.path == '/clients':
                    self.reply({'open': [{'clientId': c.id, 'user': c.user, 'subs': [f for f, _ in c.subs], 'addr': c.addr[0]} for c in broker.clients],
                                'connects': broker.connects, 'listening': broker.server is not None, 'notes': broker.notes[-60:]})
                else:
                    self.reply({'error': 'unknown'}, 404)

        def do_POST(self):
            u = urlparse(self.path)
            q = dict(parse_qsl(u.query, keep_blank_values=True))
            if u.path == '/publish':
                broker.publish(q['topic'], q.get('payload', '').encode('utf-8'), int(q.get('qos', '1')), q.get('retain', '0') == '1', 'test (as Home Assistant)')
                self.reply({'ok': True})
            elif u.path == '/kick':
                with broker.lock:
                    clients = list(broker.clients)
                for c in clients:
                    broker.close(c)
                self.reply({'ok': True, 'kicked': len(clients)})
            elif u.path == '/down':
                broker.down()
                self.reply({'ok': True})
            elif u.path == '/up':
                broker.up()
                self.reply({'ok': True})
            elif u.path == '/quit':
                self.reply({'ok': True})
                stop.set()
            else:
                self.reply({'error': 'unknown'}, 404)

    httpd = HTTPServer(('127.0.0.1', port), H)
    threading.Thread(target=httpd.serve_forever, daemon=True).start()
    return httpd


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--port', type=int, default=18830)
    ap.add_argument('--control', type=int, default=18831)
    ap.add_argument('--user')
    ap.add_argument('--password')
    ap.add_argument('--deny', action='append', default=[], help='a topic filter subscriptions to are refused (SUBACK 0x80)')
    ap.add_argument('--tls-cert')
    ap.add_argument('--tls-key')
    a = ap.parse_args()
    tls = None
    if a.tls_cert:
        tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        tls.load_cert_chain(a.tls_cert, a.tls_key)
    broker = Broker(a.port, a.user, a.password, a.deny, tls)
    stop = threading.Event()
    httpd = control(broker, a.control, stop)
    print(f'fake MQTT broker on 127.0.0.1:{a.port}{" (TLS)" if tls else ""}, control on 127.0.0.1:{a.control}', flush=True)
    try:
        while not stop.wait(0.5):
            pass
    except KeyboardInterrupt:
        pass
    httpd.shutdown()
    broker.down()
    return 0


if __name__ == '__main__':
    sys.exit(main())
