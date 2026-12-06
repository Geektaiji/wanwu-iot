#!/usr/bin/env python3
"""在 dl 站的 Caddyfile 里给 /c3relay/* 开反代 + 免登录（幂等，可重复跑）"""
import re
import sys

P = "/etc/caddy/Caddyfile"
src = open(P, encoding="utf-8").read()
orig = src

# 1) 免登录路径里加上 /c3relay/*
src = re.sub(r"@private not path ([^\n]*?)(\n)",
             lambda m: "@private not path " + m.group(1) + ("" if "/c3relay/*" in m.group(1) else " /c3relay/*") + m.group(2),
             src, count=1)

# 2) 插入反代 block（放在 /jsonrpc 之后，通用 handle 之前）
block = "\thandle /c3relay/* {\n\t\treverse_proxy 127.0.0.1:8123\n\t}\n"
if "/c3relay/*" not in src.split("@private")[1][:2000] or "reverse_proxy 127.0.0.1:8123" not in src:
    anchor = "\thandle /jsonrpc {"
    if anchor not in src:
        print("找不到 /jsonrpc 锚点", file=sys.stderr)
        sys.exit(1)
    idx = src.index(anchor)
    end = src.index("\n\t}\n", idx) + len("\n\t}\n")
    src = src[:end] + block + src[end:]

if src != orig:
    open(P + ".tmp", "w", encoding="utf-8").write(src)
    print("已修改")
else:
    print("无需修改（已是目标状态）")
