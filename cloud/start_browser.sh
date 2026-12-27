#!/bin/bash
# 根据手机传来的令牌生成页面并启动/重启 Pale Moon
set -euo pipefail
TOKENS_JSON="${1:-{}}"

export DISPLAY=:99
export HOME=/root
export LD_LIBRARY_PATH="/opt/palemoon:${LD_LIBRARY_PATH:-}"
export MOZ_DISABLE_CONTENT_SANDBOX=1
export MOZ_DISABLE_GMP_SANDBOX=1
export MOZ_DISABLE_SOCKET_PROCESS_SANDBOX=1

python3 - "$TOKENS_JSON" <<'PY'
import html, json, sys, time, urllib.parse
tokens = json.loads(sys.argv[1]) if len(sys.argv) > 1 else {}
flashvars = {"config": "https://res.17roco.qq.com/Global.xml"}
for key in ("angel_uin", "angel_key", "skey", "pskey"):
    flashvars[key] = str(tokens.get(key, ""))
page = open("/opt/roco/web/roco.html", encoding="utf-8").read()
page = page.replace("__TS__", str(int(time.time() * 1000)))
page = page.replace("__FLASHVARS__", html.escape(urllib.parse.urlencode(flashvars), quote=True))
page = page.replace("</head>", "<script>window.__ROCO_TOKENS__ = "
                    + json.dumps(tokens, ensure_ascii=False) + ";</script></head>")
with open("/opt/roco/web/index.html", "w", encoding="utf-8") as f:
    f.write(page)
PY

mkdir -p /opt/palemoon/browser/plugins /root/.mozilla/plugins /usr/lib/mozilla/plugins
pkill -f '/opt/palemoon/palemoon' 2>/dev/null || true
sleep 0.5
/opt/palemoon/palemoon -no-remote -profile /opt/palemoon-profile -kiosk \
    "http://127.0.0.1:18080/index.html" >/proc/1/fd/2 2>&1 &
