#!/bin/sh
set -eu

# 严格限制可插入 Nginx 和 HTML 的配置字符，同时拒绝站点根路径。
YITU_BASE_PATH=${YITU_BASE_PATH:-/yitu}
YITU_MAX_REQUEST_BODY=${YITU_MAX_REQUEST_BODY:-128m}
case "$YITU_BASE_PATH" in
    /*) segment=${YITU_BASE_PATH#/} ;;
    *) segment= ;;
esac
case "$segment" in
    ''|-*|*[!a-z0-9-]*|api|assets|actuator)
        echo 'YITU_BASE_PATH 必须是独立的单段路径，例如 /yitu' >&2
        exit 1
        ;;
esac
case "$YITU_MAX_REQUEST_BODY" in
    *[!0-9kKmMgG]*) echo 'YITU_MAX_REQUEST_BODY 含不支持的字符' >&2; exit 1 ;;
esac
if ! printf '%s\n' "$YITU_MAX_REQUEST_BODY" | grep -Eq '^[1-9][0-9]*[kKmMgG]?$'; then
    echo 'YITU_MAX_REQUEST_BODY 必须是正数，可带 Nginx 单位' >&2
    exit 1
fi

# HTTP 和 HTTPS 由部署者声明；入口转发过来的任意协议头不会覆盖本配置。
case "${YITU_PUBLIC_HTTPS:-false}" in
    true) YITU_UPSTREAM_SCHEME=https ;;
    false) YITU_UPSTREAM_SCHEME=http ;;
    *) echo 'YITU_PUBLIC_HTTPS 必须是 true 或 false' >&2; exit 1 ;;
esac
export YITU_BASE_PATH YITU_MAX_REQUEST_BODY YITU_UPSTREAM_SCHEME

# 只写配置和 HTML 入口，静态构建产物以只读路径链接到前缀内。
target="/srv/yitu${YITU_BASE_PATH}"
mkdir -p "$target"
ln -sfn /opt/yitu/dist/assets "$target/assets"
sed "s|/__YITU_BASE__/|${YITU_BASE_PATH}/|" /opt/yitu/dist/index.html > "$target/index.html"
envsubst '${YITU_BASE_PATH} ${YITU_MAX_REQUEST_BODY} ${YITU_UPSTREAM_SCHEME}' \
    < /opt/yitu/web.conf.template > /etc/nginx/conf.d/default.conf

exec nginx -g 'daemon off;'
