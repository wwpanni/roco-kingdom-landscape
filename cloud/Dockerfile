FROM ubuntu:22.04

ENV DEBIAN_FRONTEND=noninteractive
ENV DISPLAY=:99
ENV PALE_MOON_VERSION=35.1.1
ENV FLASH_VERSION=32.0.0.465

# 用 HTTP 国内源（基础镜像尚无 ca-certificates，不能用 https 源），更新失败自动切阿里云
RUN cp /etc/apt/sources.list /etc/apt/sources.list.bak; \
    sed -i 's|http://archive.ubuntu.com/ubuntu|http://mirrors.tuna.tsinghua.edu.cn/ubuntu|g; \
            s|http://security.ubuntu.com/ubuntu|http://mirrors.tuna.tsinghua.edu.cn/ubuntu|g' \
        /etc/apt/sources.list; \
    (apt-get update -o Acquire::Retries=3 \
      || (sed -i 's|mirrors.tuna.tsinghua.edu.cn|mirrors.aliyun.com|g' /etc/apt/sources.list \
          && apt-get update -o Acquire::Retries=3)) \
    && apt-get install -y --no-install-recommends \
        xvfb xdotool ffmpeg python3 python3-pip python3-websockets \
        curl ca-certificates xz-utils tar gzip \
        libgtk-3-0 libdbus-glib-1-2 libasound2 libxt6 libx11-6 \
        libxrender1 libxext6 libxcomposite1 libxdamage1 libxfixes3 \
        libxrandr1 libxi1 libxinerama1 libxcursor1 libxss1 \
        libnss3 libnspr4 libfontconfig1 libfreetype6 libgl1 libglib2.0-0 \
        fonts-noto-cjk \
    && rm -rf /var/lib/apt/lists/*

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
