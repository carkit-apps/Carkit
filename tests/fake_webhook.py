#!/usr/bin/env python3
"""A pretend webhook of Home Assistant for the emulator tests of "Also away from home" (never pointed at anything real).

    py -3 -I -X utf8 tests\\fake_webhook.py --port 40510 --control 40511 --cert good=cert.pem,key.pem --cert own=cert.pem,key.pem

HTTPS on 127.0.0.1:<port> (the emulator reaches it as 10.0.2.2). It keeps every request and answers 200 with a body that
asks for something, which Carkit has to ignore. Control, over HTTP on 127.0.0.1:<control>:
    GET  /posts                 every request: time, method, path, content type, user agent, body
    POST /answer?code=302       the answer from now on (302 points to /elsewhere on the same server)
    POST /cert?name=own         the certificate shown from now on
"""
import argparse
import json
import ssl
import threading
import time
from http.server import BaseHTTPRequestHandler, HTTPServer, ThreadingHTTPServer
from urllib.parse import parse_qsl, urlparse


class Quiet(BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def say(self, code, body=b'', headers=()):
        self.send_response(code)
        for k, v in headers:
            self.send_header(k, v)
        self.send_header('Content-Length', str(len(body)))
        self.end_headers()
        self.wfile.write(body)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--port', type=int, required=True)
    ap.add_argument('--control', type=int, required=True)
    ap.add_argument('--cert', action='append', required=True)
    args = ap.parse_args()
    contexts = {}
    for c in args.cert:
        name, files = c.split('=', 1)
        cert, key = files.split(',', 1)
        contexts[name] = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        contexts[name].load_cert_chain(cert, key)
    now = {'code': 200, 'cert': next(iter(contexts))}
    posts = []

    class Hook(Quiet):
        timeout = 10

        def any(self):
            body = self.rfile.read(int(self.headers.get('Content-Length') or 0)).decode('utf-8', 'replace')
            posts.append({'at': time.time(), 'method': self.command, 'path': self.path, 'type': self.headers.get('Content-Type'),
                          'agent': self.headers.get('User-Agent'), 'body': body})
            self.say(now['code'], b'{"command":"door_lock","value":"UNLOCK"}', [('Location', '/elsewhere')] if 300 <= now['code'] < 400 else [])
        do_GET = do_POST = do_PUT = any

    class Server(ThreadingHTTPServer):
        def finish_request(self, request, client_address):      # the handshake in the request's own thread
            try:
                request.settimeout(10)
                with contexts[now['cert']].wrap_socket(request, server_side=True) as tls:
                    self.RequestHandlerClass(tls, client_address, self)
            except (ssl.SSLError, OSError):
                pass

    class Control(Quiet):
        def do_GET(self):
            self.say(200, json.dumps(posts).encode())

        def do_POST(self):
            u = urlparse(self.path)
            q = dict(parse_qsl(u.query))
            if u.path == '/answer':
                now['code'] = int(q['code'])
            elif u.path == '/cert':
                now['cert'] = q['name']
            self.say(200)

    threading.Thread(target=Server(('127.0.0.1', args.port), Hook).serve_forever, daemon=True).start()
    HTTPServer(('127.0.0.1', args.control), Control).serve_forever()


if __name__ == '__main__':
    main()
