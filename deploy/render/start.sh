#!/bin/bash
set -euo pipefail

# Keep Java loopback-only and use the assigned HTTPS origin for session requests.
export SERVER_ADDRESS=127.0.0.1 SERVER_PORT=8081
export PUBLIC_HTTPS_ORIGIN="${PUBLIC_HTTPS_ORIGIN:-${RENDER_EXTERNAL_URL:?HTTPS origin required}}"
umask 077
if [[ "${LEDGERPULSE_REQUIRE_PROXY_AUTH:-false}" == true ]]; then
    if [[ ! "${LEDGERPULSE_GATEWAY_TOKEN:-}" =~ ^[a-f0-9]{64}$ ]]; then
        echo 'Missing or invalid gateway credential' >&2
        exit 1
    fi
    printf 'map "$uri:$http_x_ledgerpulse_gateway" $reject_gateway { default 1; ~^/healthz: 0; ~:%s$ 0; }\n' \
        "$LEDGERPULSE_GATEWAY_TOKEN" > /app/nginx/access.conf
    sed -e 's|http://backend:8080|http://127.0.0.1:8081|g' \
        -e '/server_name _;/a\    if ($reject_gateway) { return 403; }' \
        /app/site-template.conf > /app/nginx/site.conf
    unset LEDGERPULSE_GATEWAY_TOKEN
else
    : > /app/nginx/access.conf
    sed 's|http://backend:8080|http://127.0.0.1:8081|g' /app/site-template.conf > /app/nginx/site.conf
fi
nginx -e stderr -t -c /app/nginx.conf

java -jar /app/app.jar &
java_pid=$!
nginx -e stderr -c /app/nginx.conf -g 'daemon off;' &
nginx_pid=$!

stop() {
    kill -TERM "$java_pid" "$nginx_pid" 2>/dev/null || true
    wait "$java_pid" "$nginx_pid" 2>/dev/null || true
}

trap 'stop; exit 0' TERM INT
status=0
wait -n "$java_pid" "$nginx_pid" || status=$?
stop
# Both children are expected to run for the container lifetime.
exit "$((status == 0 ? 1 : status))"
