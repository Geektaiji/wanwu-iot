#!/usr/bin/env python3
"""
C3 远程控制中继（银月 2026-12-06）

为什么需要它：家里的 ESP32-C3 没有公网 IP，手机在外面连不进来。
做法：设备主动向本中继长轮询取命令，手机通过中继下发命令——两边都是出站连接，天然穿 NAT。

接口（全部挂在 https://dl.8-138-252-227.sslip.io/c3relay/ 下，由 Caddy 反代到 127.0.0.1:8123）：

  设备侧
    POST /dev/<id>/status?tok=<token>     body: JSON 状态，覆盖保存
    GET  /dev/<id>/cmd?tok=<token>&wait=25 长轮询取命令；有命令立刻返回 JSON，超时返回 204

  手机侧
    GET  /app/<id>/status?tok=<token>    返回 {"ok":1,"online":0/1,"age":秒,"status":{...}}
    POST /app/<id>/cmd?tok=<token>       body: JSON 命令，入队给设备，返回 {"ok":1,"queued":n}

只有一个进程、一个内存字典，够单设备/少量设备用；重启后状态清空，设备 3 秒内会自动补上。
"""
import json
import sys
import threading
import time
import urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

LISTEN = ("127.0.0.1", 8123)
ONLINE_WINDOW = 15.0      # 状态超过这个秒数没更新就算离线
MAX_BODY = 8192

_lock = threading.Lock()
_devs = {}                # id -> {"status": str, "ts": float, "cmds": [json], "ev": Event, "seen": float}


def dev(id_):
    with _lock:
        d = _devs.get(id_)
        if d is None:
            d = {"status": None, "ts": 0.0, "cmds": [], "ev": threading.Event(), "seen": 0.0}
            _devs[id_] = d
        return d


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):
        sys.stderr.write("%s %s\n" % (time.strftime("%H:%M:%S"), fmt % args))

    # ---------------- 工具 ----------------
    def _send(self, code, obj=None, raw=None):
        body = b""
        if obj is not None:
            body = json.dumps(obj, ensure_ascii=False).encode("utf-8")
            ctype = "application/json; charset=utf-8"
        elif raw is not None:
            body = raw
            ctype = "application/json; charset=utf-8"
        else:
            ctype = "text/plain"
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Cache-Control", "no-store")
        self.end_headers()
        if body:
            self.wfile.write(body)

    def _body(self):
        n = int(self.headers.get("Content-Length") or 0)
        if n <= 0 or n > MAX_BODY:
            return b""
        return self.rfile.read(n)

    def _parse(self):
        u = urllib.parse.urlparse(self.path)
        parts = [p for p in u.path.split("/") if p]
        if parts and parts[0] == "c3relay":      # Caddy 反代保留前缀，这里剥掉
            parts = parts[1:]
        q = urllib.parse.parse_qs(u.query)
        return parts, q

    def _auth(self, q):
        tok = (q.get("tok") or [self.headers.get("X-Token") or ""])[0]
        return tok

    # ---------------- GET ----------------
    def do_GET(self):
        parts, q = self._parse()
        # /dev/<id>/cmd
        if len(parts) == 3 and parts[0] == "dev" and parts[2] == "cmd":
            did, tok = parts[1], self._auth(q)
            if not tok:
                return self._send(403, {"ok": 0, "err": "no token"})
            wait = min(float((q.get("wait") or ["0"])[0] or 0), 30.0)
            d = dev(did)
            d["seen"] = time.time()
            deadline = time.time() + wait
            while True:
                with _lock:
                    if d["cmds"]:
                        cmd = d["cmds"].pop(0)
                        return self._send(200, cmd)
                    d["ev"].clear()
                left = deadline - time.time()
                if left <= 0:
                    return self._send(204)
                d["ev"].wait(min(left, 1.0))

        # /app/<id>/status
        if len(parts) == 3 and parts[0] == "app" and parts[2] == "status":
            did = parts[1]
            d = dev(did)
            with _lock:
                st = d["status"]
                age = time.time() - d["ts"] if d["ts"] else -1
            online = bool(st) and age >= 0 and age <= ONLINE_WINDOW
            out = {"ok": 1, "online": 1 if online else 0, "age": int(age)}
            out["status"] = json.loads(st) if st else None
            return self._send(200, out)

        if len(parts) == 2 and parts[0] == "health":
            with _lock:
                return self._send(200, {"ok": 1, "devs": list(_devs.keys()),
                                        "t": int(time.time())})
        return self._send(404, {"ok": 0, "err": "unknown path"})

    # ---------------- POST ----------------
    def do_POST(self):
        parts, q = self._parse()
        tok = self._auth(q)
        if not tok:
            return self._send(403, {"ok": 0, "err": "no token"})
        raw = self._body()
        if not raw:
            return self._send(400, {"ok": 0, "err": "empty body"})
        try:
            obj = json.loads(raw.decode("utf-8"))
        except Exception:
            return self._send(400, {"ok": 0, "err": "bad json"})

        # 设备上报状态
        if len(parts) == 3 and parts[0] == "dev" and parts[2] == "status":
            did = parts[1]
            d = dev(did)
            with _lock:
                d["status"] = json.dumps(obj, ensure_ascii=False)
                d["ts"] = time.time()
                d["seen"] = time.time()
            return self._send(200, {"ok": 1})

        # 手机下发命令
        if len(parts) == 3 and parts[0] == "app" and parts[2] == "cmd":
            did = parts[1]
            d = dev(did)
            with _lock:
                if len(d["cmds"]) > 10:          # 防止堆积
                    d["cmds"] = d["cmds"][-10:]
                d["cmds"].append(obj)
                n = len(d["cmds"])
                d["ev"].set()
            return self._send(200, {"ok": 1, "queued": n})

        return self._send(404, {"ok": 0, "err": "unknown path"})

    def do_OPTIONS(self):
        self.send_response(204)
        self.send_header("Access-Control-Allow-Origin", "*")
        self.send_header("Access-Control-Allow-Methods", "GET,POST,OPTIONS")
        self.send_header("Access-Control-Allow-Headers", "Content-Type,X-Token")
        self.send_header("Content-Length", "0")
        self.end_headers()


def main():
    srv = ThreadingHTTPServer(LISTEN, Handler)
    srv.daemon_threads = True
    sys.stderr.write("c3 relay listening on %s:%d\n" % LISTEN)
    srv.serve_forever()


if __name__ == "__main__":
    main()
