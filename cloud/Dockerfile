# 从 Docker Hub 的 Pale Moon 镜像直接取浏览器文件，避免从缓慢的官方源下载 39MB 压缩包。
FROM vasilev/palemoon:35.0.3 AS palemoon

FROM ubuntu:22.04

ENV DEBIAN_FRONTEND=noninteractive \
    DISPLAY=:99 \
    HOME=/root \
    TZ=Asia/Shanghai \
    LD_LIBRARY_PATH=/opt/palemoon \
    LIBGL_ALWAYS_SOFTWARE=1 \
    MOZ_DISABLE_CONTENT_SANDBOX=1 \
    MOZ_DISABLE_GMP_SANDBOX=1 \
    MOZ_DISABLE_SOCKET_PROCESS_SANDBOX=1

# 重写为国内 HTTP 镜像源，并自动在清华 / 阿里 / 中科大之间回退。
# 注意：Ubuntu 22.04 运行时库包名是 libxrandr2、libxi6，不是 libxrandr1 / libxi1。
RUN set -eux; \
    rm -f /etc/apt/sources.list.d/*; \
    for mirror in mirrors.tuna.tsinghua.edu.cn mirrors.aliyun.com mirrors.ustc.edu.cn; do \
        printf '%s\n' \
            "deb http://${mirror}/ubuntu/ jammy main restricted universe multiverse" \
            "deb http://${mirror}/ubuntu/ jammy-updates main restricted universe multiverse" \
            "deb http://${mirror}/ubuntu/ jammy-security main restricted universe multiverse" \
            > /etc/apt/sources.list; \
        rm -rf /var/lib/apt/lists/*; \
        if apt-get -o Acquire::ForceIPv4=true -o Acquire::Retries=2 update; then \
            echo "apt mirror selected: ${mirror}"; \
            break; \
        fi; \
    done; \
    apt-get -o Acquire::ForceIPv4=true install -y --no-install-recommends \
        xvfb xdotool ffmpeg python3 curl ca-certificates procps \
        libgtk2.0-0 libdbus-glib-1-2 libasound2 libxt6 libice6 libsm6 \
        libatk1.0-0 libcairo2 libpango-1.0-0 libpangocairo-1.0-0 libpangoft2-1.0-0 \
        libgdk-pixbuf-2.0-0 libxkbcommon0 libjpeg-turbo8 \
        libx11-6 libx11-xcb1 libxcb1 libxcb-shm0 libxcb-xfixes0 \
        libxrender1 libxext6 libxcomposite1 libxdamage1 libxfixes3 \
        libxrandr2 libxi6 libxinerama1 libxcursor1 libxss1 \
        libnss3 libnspr4 libfontconfig1 libfreetype6 libgl1 libgl1-mesa-dri libglx-mesa0 libglib2.0-0 \
        fonts-noto-cjk tar gzip; \
    rm -rf /var/lib/apt/lists/*

# 浏览器本体从 Docker Hub 镜像复制，避免 Pale Moon 官方下载源在国内过慢。
COPY --from=palemoon /usr/local/palemoon /opt/palemoon
RUN test -x /opt/palemoon/palemoon

# Flash Player 32 NPAPI（已去除时间炸弹）从 GitHub 下载，带多个国内加速回退。
RUN set -eux; \
    for url in \
        "https://github.com/darktohka/clean-flash-builds/releases/download/v1.7/flash_player_patched_npapi_linux.x86_64.tar.gz" \
        "https://ghproxy.net/https://github.com/darktohka/clean-flash-builds/releases/download/v1.7/flash_player_patched_npapi_linux.x86_64.tar.gz" \
        "https://gh-proxy.com/https://github.com/darktohka/clean-flash-builds/releases/download/v1.7/flash_player_patched_npapi_linux.x86_64.tar.gz" \
        "https://git.6666519.xyz/https://github.com/darktohka/clean-flash-builds/releases/download/v1.7/flash_player_patched_npapi_linux.x86_64.tar.gz"; do \
        if curl -fsSL --retry 1 --connect-timeout 20 --max-time 120 "$url" -o /tmp/flash.tar.gz; then \
            echo "flash downloaded from: $url"; \
            break; \
        fi; \
    done; \
    test -s /tmp/flash.tar.gz; \
    tar -xzf /tmp/flash.tar.gz -C /tmp libflashplayer.so; \
    mkdir -p /opt/palemoon/browser/plugins /root/.mozilla/plugins /usr/lib/mozilla/plugins; \
    cp /tmp/libflashplayer.so /opt/palemoon/browser/plugins/; \
    cp /tmp/libflashplayer.so /root/.mozilla/plugins/; \
    cp /tmp/libflashplayer.so /usr/lib/mozilla/plugins/; \
    chmod 755 /opt/palemoon/browser/plugins/libflashplayer.so; \
    rm -f /tmp/flash.tar.gz /tmp/libflashplayer.so

WORKDIR /opt/roco
RUN mkdir -p /opt/roco/web
COPY server.py /opt/roco/server.py
COPY entrypoint.sh /opt/roco/entrypoint.sh
COPY start_browser.sh /opt/roco/start_browser.sh
COPY web/roco.html /opt/roco/web/roco.html
RUN chmod +x /opt/roco/entrypoint.sh /opt/roco/start_browser.sh

EXPOSE 8765
ENTRYPOINT ["/opt/roco/entrypoint.sh"]
