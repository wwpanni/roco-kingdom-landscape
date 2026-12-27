# 从 curl 镜像复制静态 curl，免去 apt 安装
FROM curlimages/curl:8.11.1 AS curltool

# 预装 Xvfb / ffmpeg / X11 / GTK / Python 的 GUI 基础镜像，避免 apt 源问题
FROM jlesage/baseimage-gui:ubuntu-22.04-v4

ENV DEBIAN_FRONTEND=noninteractive
ENV DISPLAY=:99
ENV PALE_MOON_VERSION=35.1.1
ENV FLASH_VERSION=32.0.0.465

# 基础镜像已自带 Xvfb / ffmpeg / xdotool / python3 / curl / ca-certificates，无需 apt
COPY --from=curltool /usr/local/bin/curl /usr/local/bin/curl

# Pale Moon（支持 NPAPI 的浏览器）+ 去时间炸弹的 Flash Player 32 NPAPI
RUN set -eux; \
    (curl -fsSL --retry 3 --connect-timeout 20 \
        "https://rm-eu.palemoon.org/release/palemoon-${PALE_MOON_VERSION}.linux-x86_64-gtk2.tar.xz" \
        -o /tmp/palemoon.tar.xz \
      || curl -fsSL --retry 3 --connect-timeout 20 \
        "https://rm-us.palemoon.org/release/palemoon-${PALE_MOON_VERSION}.linux-x86_64-gtk2.tar.xz" \
        -o /tmp/palemoon.tar.xz); \
    mkdir -p /opt/palemoon; \
    tar -xJf /tmp/palemoon.tar.xz -C /opt/palemoon --strip-components=1; \
    rm -f /tmp/palemoon.tar.xz; \
    (curl -fsSL --retry 3 --connect-timeout 20 \
        "https://github.com/darktohka/clean-flash-builds/releases/download/v1.7/flash_player_patched_npapi_linux.x86_64.tar.gz" \
        -o /tmp/flash.tar.gz \
      || curl -fsSL --retry 3 --connect-timeout 20 \
        "https://git.6666519.xyz/https://github.com/darktohka/clean-flash-builds/releases/download/v1.7/flash_player_patched_npapi_linux.x86_64.tar.gz" \
        -o /tmp/flash.tar.gz); \
    mkdir -p /opt/palemoon/browser/plugins; \
    tar -xzf /tmp/flash.tar.gz -C /opt/palemoon/browser/plugins libflashplayer.so; \
    rm -f /tmp/flash.tar.gz; \
    chmod 755 /opt/palemoon/browser/plugins/libflashplayer.so

WORKDIR /opt/roco
COPY server.py /opt/roco/server.py
COPY entrypoint.sh /opt/roco/entrypoint.sh
COPY start_browser.sh /opt/roco/start_browser.sh
COPY web/roco.html /opt/roco/web/roco.html
RUN chmod +x /opt/roco/entrypoint.sh /opt/roco/start_browser.sh

EXPOSE 8765
ENTRYPOINT ["/opt/roco/entrypoint.sh"]
