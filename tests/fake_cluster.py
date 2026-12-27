"""A pretend instrument cluster for Carkit's Loudspeaker tests: an SSH-2 server (written here, independently of
Carkit's client, with the "cryptography" package) that plays the cluster's side of the commands in
android/app/src/main/java/dev/ex5/carkit/speaker/ClusterScript.java.

It does not run the commands: it recognises each by its first line ("# carkit-ls:probe", ":start", ":stream",
":alive", ":stop") and keeps a model of the cluster: AVAS (app_1.8.service) active or not, the guard unit, the
marker "restore-avas", the stream. The guard ends as the real guard.sh does: no heartbeat for STALE seconds, the
stream ended, asked to stop, or MAX seconds; and then AVAS is given back if it was owed. (The scripts themselves are
run under stand-ins by the desk test ClusterScriptTest.)

    py -3 -I fake_cluster.py --port 2222 --control 2223 [--auth password|kbdint|none] [--kex <list>]

Control (HTTP on --control):
    GET  /state               everything, as JSON
    POST /mode?startFail=1    the next starts fail as when systemd-run cannot start the guard
    POST /mode?aplayBusy=1    aplay fails: "Device or resource busy"
    POST /mode?mute=1         the cluster stops answering (heartbeats time out; the guard then ends by itself)
    POST /drop                close every connection at once (the network gone)
    POST /reset               back to the start (AVAS active, no guard)
    POST /quit
Nothing here touches a real car.
"""
import argparse
import hashlib
import hmac
import http.server
import json
import os
import re
import socket
import struct
import threading
import time
import urllib.parse

from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import ec, ed25519, x25519
from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes

P14 = int(
    "FFFFFFFFFFFFFFFFC90FDAA22168C234C4C6628B80DC1CD129024E088A67CC74020BBEA63B139B22514A08798E3404DD"
    "EF9519B3CD3A431B302B0A6DF25F14374FE1356D6D51C245E485B576625E7EC6F44C42E9A637ED6B0BFF5CB6F406B7ED"
    "EE386BFB5A899FA5AE9F24117C4B1FE649286651ECE45B3DC2007CB8A163BF0598DA48361C55D39A69163FA8FD24CF5F"
    "83655D23DCA3AD961C62F356208552BB9ED529077096966D670C354E4ABC9804F1746C08CA18217C32905E462E36CE3B"
    "E39E772C180E86039B2783A2EC07A28FB5C55DF06F4C52C9DE2BCBF6955817183995497CEA956AE515D2261898FA0510"
    "15728E5A8AACAA68FFFFFFFFFFFFFFFF", 16)

HOST_KEY = ed25519.Ed25519PrivateKey.generate()
HOST_PUB = HOST_KEY.public_key().public_bytes(serialization.Encoding.Raw, serialization.PublicFormat.Raw)


def u32(v): return struct.pack(">I", v & 0xFFFFFFFF)
def sstr(b): b = b.encode() if isinstance(b, str) else b; return u32(len(b)) + b
def mpint(n):
    if n == 0: return u32(0)
    b = n.to_bytes((n.bit_length() + 8) // 8, "big")
    return sstr(b)


class Reader:
    def __init__(self, d): self.d, self.i = d, 0
    def byte(self): v = self.d[self.i]; self.i += 1; return v
    def u32(self): v = struct.unpack(">I", self.d[self.i:self.i + 4])[0]; self.i += 4; return v
    def raw(self, n): v = self.d[self.i:self.i + n]; self.i += n; return v
    def str(self): return self.raw(self.u32())
    def utf8(self): return self.str().decode()
    def bool(self): return self.byte() != 0
    def mpint(self): return int.from_bytes(self.str(), "big", signed=True)


# ---------------------------------------------------------------- the pretend cluster's state

class Cluster:
    def __init__(self):
        self.lock = threading.RLock()
        self.reset()

    def reset(self):
        with self.lock:
            self.avas = "active"
            self.guard = False
            self.marker = False
            self.guard_started = 0.0
            self.heartbeat = 0.0
            self.max_sec = 120
            self.stale = 5
            self.stop_avas = True
            self.stream_active = False
            self.stream_bytes = 0
            self.stream_first = 0.0
            self.stream_last = 0.0
            self.stream_channel = None
            self.events = []
            self.commands = []
            self.starts = 0
            self.connections = 0
            self.auth_methods = []
            self.kex_used = []
            self.start_fail = False
            self.aplay_busy = False
            self.mute = False
            self.last_start = ""
            self.last_stream = ""
            self.guard_end = ""
            self.avas_history = [("active", time.time())]

    def event(self, text):
        with self.lock:
            self.events.append("%.3f %s" % (time.time(), text))
            print(text, flush=True)

    def set_avas(self, v, why):
        with self.lock:
            if self.avas != v:
                self.avas = v
                self.avas_history.append((v, time.time()))
                self.event("AVAS %s (%s)" % (v, why))

    def end_guard(self, why):
        with self.lock:
            if not self.guard:
                return
            self.guard = False
            self.guard_end = why
            self.event("guard ended: " + why)
            # restore.sh: end the stream, give AVAS back if owed
            ch = self.stream_channel
            self.stream_active = False
            self.stream_channel = None
            if self.marker:
                self.marker = False
                self.set_avas("active", "restore.sh")
        if ch is not None:
            ch.kill("aplay: killed by restore.sh")

    def watch(self):
        while True:
            time.sleep(0.25)
            with self.lock:
                if not self.guard:
                    continue
                now = time.time()
                if now - self.guard_started >= self.max_sec:
                    why = "%d s reached" % self.max_sec
                elif now - self.heartbeat > self.stale:
                    why = "no heartbeat from the head unit for %d s" % int(now - self.heartbeat)
                elif self.stream_started_once and not self.stream_active:
                    why = "the stream ended"
                else:
                    continue
            self.end_guard(why)

    def state(self):
        with self.lock:
            dur = self.stream_last - self.stream_first if self.stream_first else 0
            return {
                "avas": self.avas, "guard": self.guard, "marker": self.marker, "maxSec": self.max_sec, "stale": self.stale,
                "streamActive": self.stream_active, "streamBytes": self.stream_bytes,
                "streamSeconds": round(dur, 3), "streamRate": round(self.stream_bytes / dur) if dur > 0.5 else 0,
                "starts": self.starts, "connections": self.connections, "authMethods": self.auth_methods, "kex": self.kex_used,
                "commands": self.commands[-200:], "events": self.events[-200:], "lastStart": self.last_start, "lastStream": self.last_stream,
                "guardEnd": self.guard_end, "avasHistory": [[v, round(t, 3)] for v, t in self.avas_history][-50:],
                "modes": {"startFail": self.start_fail, "aplayBusy": self.aplay_busy, "mute": self.mute},
            }


CLUSTER = Cluster()
CLUSTER.stream_started_once = False
CONNS = set()
CONNS_LOCK = threading.Lock()


# ---------------------------------------------------------------- SSH server

class Conn:
    def __init__(self, sock, args):
        self.s = sock
        self.args = args
        self.seq_in = self.seq_out = 0
        self.enc_in = self.enc_out = None
        self.mac_in = self.mac_out = None
        self.mac_alg_in = self.mac_alg_out = None
        self.block_in = self.block_out = 8
        self.wlock = threading.Lock()
        self.channels = {}
        self.next_id = 100
        self.closed = False

    # -- packets
    def recv_exact(self, n):
        b = b""
        while len(b) < n:
            c = self.s.recv(n - len(b))
            if not c:
                raise EOFError("client closed")
            b += c
        return b

    def send(self, payload):
        with self.wlock:
            block = self.block_out
            pad = block - ((5 + len(payload)) % block)
            if pad < 4:
                pad += block
            pkt = u32(1 + len(payload) + pad) + bytes([pad]) + payload + os.urandom(pad)
            mac = b""
            if self.mac_out:
                mac = hmac.new(self.mac_out, u32(self.seq_out) + pkt, self.mac_alg_out).digest()
            if self.enc_out:
                pkt = self.enc_out.update(pkt)
            self.s.sendall(pkt + mac)
            self.seq_out += 1

    def read(self):
        block = self.block_in
        first = self.recv_exact(block)
        if self.enc_in:
            first = self.enc_in.update(first)
        length = struct.unpack(">I", first[:4])[0]
        if length > 300000 or length < 5:
            raise ValueError("bad length %d" % length)
        rest = self.recv_exact(4 + length - block)
        if self.enc_in:
            rest = self.enc_in.update(rest)
        pkt = first + rest
        if self.mac_in:
            got = self.recv_exact(hashlib.new(self.mac_alg_in).digest_size)
            want = hmac.new(self.mac_in, u32(self.seq_in) + pkt, self.mac_alg_in).digest()
            if not hmac.compare_digest(got, want):
                raise ValueError("bad MAC")
        self.seq_in += 1
        pad = pkt[4]
        return pkt[5:4 + length - pad]

    # -- the exchange
    def run(self):
        version = b"SSH-2.0-CarkitFakeCluster_1.0"
        self.s.sendall(version + b"\r\n")
        line = b""
        while not line.startswith(b"SSH-"):
            line = b""
            while not line.endswith(b"\n"):
                line += self.recv_exact(1)
            line = line.rstrip(b"\r\n")
        v_c = line
        kexes = self.args.kex
        i_s = (bytes([20]) + os.urandom(16) + sstr(kexes) + sstr("ssh-ed25519") + sstr("aes128-ctr,aes256-ctr") * 2
               + sstr("hmac-sha2-256,hmac-sha1") * 2 + sstr("none") * 2 + sstr("") * 2 + b"\x00" + u32(0))
        self.send(i_s)
        i_c = self.read()
        r = Reader(i_c); r.byte(); r.raw(16)
        c_kex, c_host, c_enc_cs, c_enc_sc, c_mac_cs, c_mac_sc = [r.utf8() for _ in range(6)]
        def pick(client, server):
            for a in client.split(","):
                if a in server.split(","):
                    return a
            raise ValueError("no common algorithm: %s / %s" % (client, server))
        kex = pick(c_kex, kexes)
        enc_cs, enc_sc = pick(c_enc_cs, "aes128-ctr,aes256-ctr"), pick(c_enc_sc, "aes128-ctr,aes256-ctr")
        mac_cs, mac_sc = pick(c_mac_cs, "hmac-sha2-256,hmac-sha1"), pick(c_mac_sc, "hmac-sha2-256,hmac-sha1")
        with CLUSTER.lock:
            CLUSTER.kex_used.append(" ".join([kex, enc_cs, mac_cs]))
        init = Reader(self.read())
        assert init.byte() == 30
        hostkey = sstr("ssh-ed25519") + sstr(HOST_PUB)
        hname = "sha1" if kex.endswith("sha1") else "sha256"
        if kex.startswith("curve25519"):
            q_c = init.str()
            priv = x25519.X25519PrivateKey.generate()
            q_s = priv.public_key().public_bytes(serialization.Encoding.Raw, serialization.PublicFormat.Raw)
            shared = priv.exchange(x25519.X25519PublicKey.from_public_bytes(q_c))
            k = int.from_bytes(shared, "big")
            h_in = sstr(v_c) + sstr(version) + sstr(i_c) + sstr(i_s) + sstr(hostkey) + sstr(q_c) + sstr(q_s) + mpint(k)
            reply_mid = sstr(q_s)
        elif kex == "ecdh-sha2-nistp256":
            q_c = init.str()
            priv = ec.generate_private_key(ec.SECP256R1())
            q_s = priv.public_key().public_bytes(serialization.Encoding.X962, serialization.PublicFormat.UncompressedPoint)
            peer = ec.EllipticCurvePublicKey.from_encoded_point(ec.SECP256R1(), q_c)
            k = int.from_bytes(priv.exchange(ec.ECDH(), peer), "big")
            h_in = sstr(v_c) + sstr(version) + sstr(i_c) + sstr(i_s) + sstr(hostkey) + sstr(q_c) + sstr(q_s) + mpint(k)
            reply_mid = sstr(q_s)
        else:
            e = init.mpint()
            y = int.from_bytes(os.urandom(64), "big")
            f = pow(2, y, P14)
            k = pow(e, y, P14)
            h_in = sstr(v_c) + sstr(version) + sstr(i_c) + sstr(i_s) + sstr(hostkey) + mpint(e) + mpint(f) + mpint(k)
            reply_mid = mpint(f)
        h = hashlib.new(hname, h_in).digest()
        sig = sstr("ssh-ed25519") + sstr(HOST_KEY.sign(h))
        self.send(bytes([31]) + sstr(hostkey) + reply_mid + sstr(sig))
        self.send(bytes([21]))
        nk = self.read()
        assert nk[0] == 21, "expected NEWKEYS"
        kb = mpint(k)
        def derive(letter, n):
            out = hashlib.new(hname, kb + h + letter + h).digest()
            while len(out) < n:
                out += hashlib.new(hname, kb + h + out).digest()
            return out[:n]
        klen = lambda c: 32 if c.startswith("aes256") else 16
        mlen = lambda m: 20 if m == "hmac-sha1" else 32
        iv_c, iv_s = derive(b"A", 16), derive(b"B", 16)
        ek_c, ek_s = derive(b"C", klen(enc_cs)), derive(b"D", klen(enc_sc))
        mk_c, mk_s = derive(b"E", mlen(mac_cs)), derive(b"F", mlen(mac_sc))
        self.enc_in = Cipher(algorithms.AES(ek_c), modes.CTR(iv_c)).decryptor()
        self.enc_out = Cipher(algorithms.AES(ek_s), modes.CTR(iv_s)).encryptor()
        self.mac_in, self.mac_alg_in = mk_c, ("sha1" if mac_cs == "hmac-sha1" else "sha256")
        self.mac_out, self.mac_alg_out = mk_s, ("sha1" if mac_sc == "hmac-sha1" else "sha256")
        self.block_in = self.block_out = 16
        # -- login
        p = Reader(self.read())
        assert p.byte() == 5 and p.utf8() == "ssh-userauth"
        self.send(bytes([6]) + sstr("ssh-userauth"))
        mode = self.args.auth
        while True:
            p = Reader(self.read())
            t = p.byte()
            if t != 50:
                continue
            user, _svc, method = p.utf8(), p.utf8(), p.utf8()
            ok = False
            if user == "root":
                if method == "none" and mode == "none":
                    ok = True
                elif method == "password" and mode == "password":
                    p.bool()
                    ok = p.utf8() == self.args.password
                elif method == "keyboard-interactive" and mode == "kbdint":
                    self.send(bytes([60]) + sstr("") + sstr("") + sstr("") + u32(1) + sstr("Password: ") + b"\x00")
                    a = Reader(self.read())
                    assert a.byte() == 61
                    n = a.u32()
                    ok = n == 1 and a.utf8() == self.args.password
            if ok:
                with CLUSTER.lock:
                    CLUSTER.auth_methods.append(method)
                self.send(bytes([52]))
                break
            self.send(bytes([51]) + sstr({"password": "password", "kbdint": "keyboard-interactive", "none": "publickey"}[mode]) + b"\x00")
        # -- channels
        while not self.closed:
            self.handle(Reader(self.read()))

    def handle(self, p):
        t = p.byte()
        if t == 90:
            p.utf8(); sender = p.u32(); win = p.u32(); maxp = p.u32()
            ch = Channel(self, self.next_id, sender, win, maxp)
            self.channels[ch.id] = ch
            self.next_id += 1
            self.send(bytes([91]) + u32(sender) + u32(ch.id) + u32(ch.window) + u32(32768))
        elif t == 98:
            ch = self.channels.get(p.u32())
            what = p.utf8(); want = p.bool()
            if what == "exec" and ch:
                cmd = p.utf8()
                if want:
                    self.send(bytes([99]) + u32(ch.peer))
                threading.Thread(target=ch.run, args=(cmd,), daemon=True).start()
            elif want and ch:
                self.send(bytes([100]) + u32(ch.peer))
        elif t == 94:
            ch = self.channels.get(p.u32())
            if ch: ch.data(p.str())
        elif t == 93:
            ch = self.channels.get(p.u32())
            if ch: ch.adjust(p.u32())
        elif t == 96:
            ch = self.channels.get(p.u32())
            if ch: ch.eof()
        elif t == 97:
            ch = self.channels.get(p.u32())
            if ch: ch.closed_by_client()
        elif t == 1:
            self.closed = True
        elif t in (2, 4):
            pass
        elif t == 80:
            p.utf8()
            if p.bool(): self.send(bytes([82]))


class Channel:
    WINDOW = 256 * 1024

    def __init__(self, conn, cid, peer, win, maxp):
        self.c, self.id, self.peer = conn, cid, peer
        self.peer_window, self.peer_max = win, maxp
        self.window = self.WINDOW
        self.consumed = 0
        self.got_eof = threading.Event()
        self.client_closed = threading.Event()
        self.ended = threading.Event()
        self.is_stream = False
        self.lock = threading.Lock()
        self.sent_close = False

    def out(self, text, ext=False):
        if not text: return
        b = text.encode()
        if ext: self.c.send(bytes([95]) + u32(self.peer) + u32(1) + sstr(b))
        else: self.c.send(bytes([94]) + u32(self.peer) + sstr(b))

    def finish(self, status):
        with self.lock:
            if self.sent_close: return
            self.sent_close = True
        try:
            self.c.send(bytes([98]) + u32(self.peer) + sstr("exit-status") + b"\x00" + u32(status))
            self.c.send(bytes([96]) + u32(self.peer))
            self.c.send(bytes([97]) + u32(self.peer))
        except OSError:
            pass
        self.ended.set()

    def kill(self, why):
        self.out(why + "\n", True)
        self.finish(143)

    def adjust(self, n): self.peer_window += n

    def data(self, b):
        self.consumed += len(b)
        if self.is_stream:
            with CLUSTER.lock:
                now = time.time()
                if not CLUSTER.stream_first: CLUSTER.stream_first = now
                CLUSTER.stream_last = now
                CLUSTER.stream_bytes += len(b)
                CLUSTER.last = (getattr(CLUSTER, "last", b"") + b)[-192000:]      # 0.11.0: the last second, GET /last
        if self.consumed >= self.WINDOW // 2:
            n, self.consumed = self.consumed, 0
            try: self.c.send(bytes([93]) + u32(self.peer) + u32(n))
            except OSError: pass

    def eof(self): self.got_eof.set()

    def closed_by_client(self):
        self.client_closed.set()
        self.got_eof.set()
        if self.is_stream:
            with CLUSTER.lock:
                if CLUSTER.stream_channel is self:
                    CLUSTER.stream_active = False
                    CLUSTER.stream_channel = None
            CLUSTER.event("stream: the client closed it")
        with self.lock:
            if not self.sent_close:
                self.sent_close = True
                try: self.c.send(bytes([97]) + u32(self.peer))
                except OSError: pass

    def run(self, cmd):
        tag = cmd.split("\n", 1)[0].strip()
        with CLUSTER.lock:
            CLUSTER.commands.append(tag if tag.startswith("# carkit-ls:") else cmd[:80])
        if CLUSTER.mute:
            return       # never answers (the real one would have hung)
        try:
            self.dispatch(tag, cmd)
        except OSError:
            pass

    def dispatch(self, tag, cmd):
        C = CLUSTER
        if tag == "# carkit-ls:probe":
            with C.lock:
                avas, unit = C.avas, "active" if C.guard else "inactive"
                marker = "yes" if C.marker else "no"
            self.out("aplay=/usr/bin/aplay\nsystemd-run=/usr/bin/systemd-run\nsystemctl=/bin/systemctl\namixer=\nstat=1700000000\n"
                     "date=1700000000\nrun=writable\navas=%s\navasEnabled=enabled\nunit=%s\nmarker=%s\nsystemd=systemd 244 (fake)\n"
                     "uname=Linux fake-cluster 5.4.0 aarch64\n"
                     "alsa: **** List of PLAYBACK Hardware Devices ****\n"
                     "alsa: card 0: fakecard [fakecard], device 10: chime []\n"
                     "alsa: card 0: fakecard [fakecard], device 11: avas []\n"
                     "pcm11: state: RUNNING\npcm11: owner_pid   : 812\n" % (avas, unit, marker))
            self.finish(0)
        elif tag == "# carkit-ls:start":
            m = re.search(r"guard\.sh (\d+) (\d+)", cmd)
            ok_text = all(x in cmd for x in ["--unit=carkit-loudspeaker", "ExecStopPost=", "cat > $D/guard.sh <<'CARKIT_EOF'", "RuntimeMaxSec="])
            stop_avas = "systemctl stop app_1.8.service" in cmd
            with C.lock:
                C.starts += 1
                C.last_start = cmd
                before = C.avas
            if not ok_text or not m:
                self.out("bad start command\n", True); self.finish(2); return
            if C.start_fail:
                self.out("avasBefore=%s\nguard=failed\nsystemd-run: Failed to start transient service unit: fake failure\n" % before)
                self.finish(11); return
            if C.guard:
                C.end_guard("replaced by a new start")
            with C.lock:
                C.max_sec, C.stale = int(m.group(1)), int(m.group(2))
                C.stop_avas = stop_avas
                C.guard = True
                C.guard_started = C.heartbeat = time.time()
                C.stream_started_once = False
                C.guard_end = ""
                if stop_avas and C.avas == "active":
                    C.marker = True
            C.event("guard started: max %s s, stale %s s, AVAS %s" % (m.group(1), m.group(2), "paused" if stop_avas else "left running"))
            if stop_avas:
                C.set_avas("inactive", "paused for the talk")
            self.out("avasBefore=%s\nguard=active\navasNow=%s\nstarted\n" % (before, C.avas))
            self.finish(0)
        elif tag == "# carkit-ls:stream":
            with C.lock:
                C.last_stream = cmd
                guard = C.guard
            if not guard:
                self.out("the guard is not running: not started\n", True); self.finish(20); return
            if C.aplay_busy or (not C.stop_avas and C.avas == "active"):
                time.sleep(0.2)
                self.out("aplay: main:831: audio open error: Device or resource busy\n", True); self.finish(1); return
            with C.lock:
                self.is_stream = True
                C.stream_active = True
                C.stream_started_once = True
                C.stream_channel = self
                C.stream_bytes = 0
                C.stream_first = C.stream_last = 0.0
            C.event("stream: aplay started (%s)" % cmd.strip().split("\n")[-1])
            self.got_eof.wait()
            with C.lock:
                if C.stream_channel is self:
                    C.stream_active = False
                    C.stream_channel = None
            C.event("stream: aplay ended (input closed), %d bytes" % C.stream_bytes)
            self.finish(0)
        elif tag == "# carkit-ls:alive":
            with C.lock:
                g = C.guard
                if g: C.heartbeat = time.time()
                frames = C.stream_bytes // 4 if C.stream_active else -1
            # 0.8.2: the sound card's status, as /proc/asound/card0/pcm11p/sub0/status gives it (prefixed "pcm: ");
            # the pretend device has played all but 80 ms of what came in
            if frames >= 0 and getattr(C, "ppm", None) is not None:
                # 0.11.0: a sound card with a clock of its own (POST /mode?ppm=300): it starts at 200 ms, plays at its
                # own rate, and when it runs dry its counters start again at 0
                now = time.time(); c = getattr(C, "clk", None)
                if c is None or c["ch"] is not C.stream_channel: c = C.clk = {"ch": C.stream_channel, "from": 0, "t": 0, "dry": 0}
                have = frames - c["from"]
                if not c["t"] and have >= 9600: c["t"] = now - (have - 9600) / 48000 if c["dry"] else C.stream_first + 0.2
                hw = int((now - c["t"]) * 48000 * (1 + C.ppm / 1e6)) if c["t"] else 0
                if c["t"] and hw >= have: c.update({"from": frames, "t": 0, "dry": c["dry"] + 1}); hw = have = 0; C.event("the pretend sound card ran dry")
                pcm = "pcm: state: RUNNING\npcm: hw_ptr      : %d\npcm: appl_ptr    : %d\n" % (hw, have)
            else: pcm = ("pcm: state: RUNNING\npcm: hw_ptr      : %d\npcm: appl_ptr    : %d\n" % (max(0, frames - 3840), frames)) if frames >= 0 else "pcm: closed\n"
            self.out(("active\n" if g else "inactive\n") + pcm)
            self.finish(0 if g else 3)
        elif tag == "# carkit-ls:stop":
            with C.lock:
                owed = 1 if C.marker else 0
            C.end_guard("asked to stop")
            with C.lock:
                if C.marker:
                    C.marker = False
                    C.set_avas("active", "restore.sh run by the stop")
            self.out("owed=%d\navasAfter=%s\nunit=inactive\n" % (owed, C.avas))
            self.finish(0)
        else:
            self.out("sh: command not known to the pretend cluster\n", True)
            self.finish(127)


def serve_ssh(port, args):
    srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    srv.bind(("127.0.0.1", port))
    srv.listen(8)
    while True:
        s, _ = srv.accept()
        s.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        with CLUSTER.lock:
            CLUSTER.connections += 1
        def go(sock=s):
            c = Conn(sock, args)
            with CONNS_LOCK: CONNS.add(c)
            try:
                c.run()
            except (EOFError, OSError, ValueError, AssertionError) as e:
                pass
            finally:
                with CONNS_LOCK: CONNS.discard(c)
                for ch in list(c.channels.values()):
                    ch.got_eof.set()
                try: sock.close()
                except OSError: pass
        threading.Thread(target=go, daemon=True).start()


class Control(http.server.BaseHTTPRequestHandler):
    def log_message(self, *a): pass

    def reply(self, obj):
        b = json.dumps(obj).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(b)))
        self.end_headers()
        self.wfile.write(b)

    def do_GET(self):
        if self.path == "/last":
            with CLUSTER.lock: b = getattr(CLUSTER, "last", b"")
            self.send_response(200); self.send_header("Content-Length", str(len(b))); self.end_headers(); self.wfile.write(b); return
        self.reply(CLUSTER.state())

    def do_POST(self):
        u = urllib.parse.urlparse(self.path)
        q = dict(urllib.parse.parse_qsl(u.query))
        if u.path == "/mode":
            with CLUSTER.lock:
                if "startFail" in q: CLUSTER.start_fail = q["startFail"] == "1"
                if "aplayBusy" in q: CLUSTER.aplay_busy = q["aplayBusy"] == "1"
                if "mute" in q: CLUSTER.mute = q["mute"] == "1"
                if "ppm" in q: CLUSTER.ppm = float(q["ppm"]) if q["ppm"] != "off" else None
        elif u.path == "/drop":
            with CONNS_LOCK:
                for c in list(CONNS):
                    try: c.s.shutdown(socket.SHUT_RDWR)
                    except OSError: pass
            CLUSTER.event("all connections dropped (pretend network loss)")
        elif u.path == "/reset":
            CLUSTER.reset()
            CLUSTER.stream_started_once = False
        elif u.path == "/quit":
            self.reply({"ok": True})
            threading.Thread(target=lambda: (time.sleep(0.2), os._exit(0)), daemon=True).start()
            return
        self.reply({"ok": True})


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--port", type=int, default=2222)
    ap.add_argument("--control", type=int, default=2223)
    ap.add_argument("--auth", default="password", choices=["password", "kbdint", "none"])
    ap.add_argument("--password", default="")
    ap.add_argument("--kex", default="curve25519-sha256,ecdh-sha2-nistp256,diffie-hellman-group14-sha256,diffie-hellman-group14-sha1")
    args = ap.parse_args()
    threading.Thread(target=serve_ssh, args=(args.port, args), daemon=True).start()
    threading.Thread(target=CLUSTER.watch, daemon=True).start()
    print("pretend cluster: ssh on 127.0.0.1:%d, control on %d, auth %s, kex %s" % (args.port, args.control, args.auth, args.kex), flush=True)
    http.server.ThreadingHTTPServer(("127.0.0.1", args.control), Control).serve_forever()


if __name__ == "__main__":
    main()
