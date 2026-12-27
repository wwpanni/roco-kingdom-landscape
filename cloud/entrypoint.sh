#!/bin/bash
set -euo pipefail

TOKEN="${ROCO_TOKEN:-roco}"
FPS="${ROCO_FPS:-20}"
QUALITY="${ROCO_QUALITY:-5}"
WIDTH="${ROCO_WIDTH:-960}"
HEIGHT="${ROCO_HEIGHT:-560}"

# 生成带令牌的页面
python3 - <<'PY'
import html, json, os, time, urllib.parse
tokens = json.loads(os.environ.get("ROCO_TOKENS", "{}"))
flashvars = {"config": "https://res.17roco.qq.com/Global.xml"}
for key in ("angel_uin", "angel_key", "skey", "pskey"):
    flashvars[key] = tokens.get(key, "")
query = urllib.parse.urlencode(flashvars)
page = open("/opt/roco/web/roco.html", encoding="utf-8").read()
page = page.replace("__TS__", str(int(time.time() * 1000)))
page = page.replace("__FLASHVARS__", html.escape(query, quote=True))
page = page.replace("</head>", "<script>window.__ROCO_TOKENS__ = "
                    + json.dumps(tokens, ensure_ascii=False) + ";</script></head>")
with open("/opt/roco/web/index.html", "w", encoding="utf-8") as f:
    f.write(page)
PY

# 启动虚拟显示器
Xvfb :99 -screen 0 "${WIDTH}x${HEIGHT}x24" -ac +extension GLX +render -noreset >/tmp/xvfb.log 2>&1 &
sleep 1

# 启动 Flash 浏览器（kiosk 模式，无边框）
mkdir -p /opt/palemoon-profile
cat > /opt/palemoon-profile/prefs.js <<'EOF'
user_pref("plugin.state.flash", 2);
user_pref("browser.shell.checkDefaultBrowser", false);
user_pref("browser.startup.homepage", "http://127.0.0.1:18080/index.html");
user_pref("browser.cache.disk.enable", false);
user_pref("browser.sessionstore.enabled", false);
user_pref("dom.ipc.plugins.enabled.libflashplayer.so", true);
EOF
python3 -m http.server 18080 --bind 127.0.0.1 --directory /opt/roco/web >/tmp/http.log 2>&1 &
/opt/palemoon/palemoon -no-remote -profile /opt/palemoon-profile -kiosk \
    "http://127.0.0.1:18080/index.html" >/tmp/palemoon.log 2>&1 &
sleep 3

exec python3 /opt/roco/server.py \
    --token "$TOKEN" --fps "$FPS" --quality "$QUALITY" \
    --width "$WIDTH" --height "$HEIGHT"
