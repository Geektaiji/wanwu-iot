#!/usr/bin/env python3
"""本地假设备：模拟 C3-SensorHub 的 HTTP 接口，用来在没有真板子时验证 App 的 HTTP 通道。

跑在宿主 127.0.0.1:18080（8080 常被占用），模拟器里用 http://10.0.2.2:18080 访问。
控制开关（GET）：
  /api/_mock/dht0  DHT 读不到（t/h 为 null）
  /api/_mock/dht1  DHT 正常
  /api/_mock/ap0   热点关闭
  /api/_mock/ap1   热点开启
"""
import json
import sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

STATE = {"dht_ok": 1, "ap": 1, "led_on": 1, "led_pwm": 70, "dir": 1, "pwm": 40}


class H(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def _json(self, code, obj):
        body = json.dumps(obj).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self):
        p = self.path.split("?")[0]
        if p == "/api/status":
            if STATE["dht_ok"]:
                dht = {"ok": 1, "t": 26.4, "h": 58.2, "age": 1, "fails": 0}
            else:
                dht = {"ok": 0, "t": None, "h": None, "age": 99, "fails": 7}
            self._json(200, {
                "ok": 1, "dev": "c3-hub", "fw": "1.0.0", "uptime": 1234,
                "wifi": 1, "ssid": "mywifi", "ip": "10.0.2.15", "rssi": -55,
                "dht": dht,
                "led": {"on": STATE["led_on"], "pwm": STATE["led_pwm"]},
                "motor": {"dir": STATE["dir"], "pwm": STATE["pwm"]},
                "ap": STATE["ap"], "apssid": "C3-SensorHub", "apip": "192.168.4.1",
            })
        elif p == "/api/scan":
            self._json(200, {"ok": 1, "nets": [
                {"ssid": "mywifi", "rssi": -40, "auth": 3},
                {"ssid": "C3-SensorHub", "rssi": -30, "auth": 3},
            ]})
        elif p.startswith("/api/_mock/"):
            what = p.rsplit("/", 1)[-1]
            if what in ("dht0", "dht1"):
                STATE["dht_ok"] = 1 if what == "dht1" else 0
            elif what in ("ap0", "ap1"):
                STATE["ap"] = 1 if what == "ap1" else 0
            print("MOCK state ->", STATE, flush=True)
            self._json(200, {"ok": 1, "state": STATE})
        else:
            self._json(404, {"ok": 0})

    def do_POST(self):
        n = int(self.headers.get("Content-Length", "0"))
        body = self.rfile.read(n).decode("utf-8", "replace")
        print("POST", self.path, body, flush=True)
        try:
            o = json.loads(body) if body else {}
        except Exception:
            o = {}
        if self.path.endswith("/api/led"):
            STATE["led_on"] = o.get("on", 0)
            STATE["led_pwm"] = o.get("pwm", 0)
        elif self.path.endswith("/api/motor"):
            STATE["dir"] = o.get("dir", 0)
            STATE["pwm"] = o.get("pwm", 0)
        self._json(200, {"ok": 1})

    def log_message(self, *a):
        pass


if __name__ == "__main__":
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 18080
    ThreadingHTTPServer(("127.0.0.1", port), H).serve_forever()
