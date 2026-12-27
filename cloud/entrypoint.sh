#!/bin/bash
set -euo pipefail

TOKEN="${ROCO_TOKEN:-roco}"
FPS="${ROCO_FPS:-20}"
QUALITY="${ROCO_QUALITY:-5}"
WIDTH="${ROCO_WIDTH:-960}"
HEIGHT="${ROCO_HEIGHT:-560}"

export TOKEN FPS QUALITY WIDTH HEIGHT

for bin in Xvfb ffmpeg python3 xdotool; do
    if ! command -v "$bin" >/dev/null 2>&1; then
        echo "Roco Cloud: missing required command: $bin" >&2
        exit 1
    fi
done
if [ ! -x /opt/palemoon/palemoon ]; then
    echo "Roco Cloud: Pale Moon binary not found at /opt/palemoon/palemoon" >&2
    exit 1
fi

Xvfb :99 -screen 0 "${WIDTH}x${HEIGHT}x24" -ac +extension GLX +render -noreset >/tmp/xvfb.log 2>&1 &
sleep 1

mkdir -p /opt/palemoon-profile
cat > /opt/palemoon-profile/prefs.js <<'EOF'
user_pref("plugin.state.flash", 2);
user_pref("browser.shell.checkDefaultBrowser", false);
user_pref("browser.startup.homepage", "http://127.0.0.1:18080/index.html");
user_pref("browser.cache.disk.enable", false);
user_pref("browser.sessionstore.enabled", false);
user_pref("plugin.scan.plid.all", true);
user_pref("plugin.scan.SunJRE", 0);
user_pref("plugins.click_to_play", false);
user_pref("extensions.blocklist.enabled", false);
user_pref("toolkit.telemetry.enabled", false);
user_pref("datareporting.policy.dataSubmissionEnabled", false);
user_pref("browser.startup.homepage_override.mstone", "ignore");
EOF

python3 -m http.server 18080 --bind 127.0.0.1 --directory /opt/roco/web >/tmp/http.log 2>&1 &
/opt/roco/start_browser.sh '{}'

exec python3 /opt/roco/server.py \
    --token "$TOKEN" --fps "$FPS" --quality "$QUALITY" \
    --width "$WIDTH" --height "$HEIGHT"
