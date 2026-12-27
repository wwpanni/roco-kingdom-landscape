#!/bin/bash
set -euo pipefail

TOKEN="${ROCO_TOKEN:-roco}"
FPS="${ROCO_FPS:-20}"
QUALITY="${ROCO_QUALITY:-5}"
WIDTH="${ROCO_WIDTH:-960}"
HEIGHT="${ROCO_HEIGHT:-560}"

export TOKEN FPS QUALITY WIDTH HEIGHT

Xvfb :99 -screen 0 "${WIDTH}x${HEIGHT}x24" -ac +extension GLX +render -noreset >/tmp/xvfb.log 2>&1 &
sleep 1

mkdir -p /opt/palemoon-profile
cat > /opt/palemoon-profile/prefs.js <<'EOF'
user_pref("plugin.state.flash", 2);
user_pref("browser.shell.checkDefaultBrowser", false);
user_pref("browser.startup.homepage", "http://127.0.0.1:18080/index.html");
user_pref("browser.cache.disk.enable", false);
user_pref("browser.sessionstore.enabled", false);
EOF

python3 -m http.server 18080 --bind 127.0.0.1 --directory /opt/roco/web >/tmp/http.log 2>&1 &
/opt/roco/start_browser.sh '{}'

exec python3 /opt/roco/server.py \
    --token "$TOKEN" --fps "$FPS" --quality "$QUALITY" \
    --width "$WIDTH" --height "$HEIGHT"
