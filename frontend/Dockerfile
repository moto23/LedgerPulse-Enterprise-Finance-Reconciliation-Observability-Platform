FROM node:22.23.5-alpine@sha256:1314fb30ec37592d5845e5a160d522c0e680972aa534549940b8d73bde88481a AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci
COPY . .
ENV VITE_API_BASE_URL=""
RUN npm run build
ARG IMPORT_BODY_LIMIT=3m
RUN case "$IMPORT_BODY_LIMIT" in 3m|50m) ;; *) exit 1 ;; esac \
    && sed "s/client_max_body_size 3m;/client_max_body_size $IMPORT_BODY_LIMIT;/" nginx.conf > /tmp/ledgerpulse-nginx.conf

FROM ubuntu:26.04@sha256:2431ef40ba297198424288808116592542a461063c4abe97e2bbe048582b8d49
RUN apt-get update \
    && apt-get install -y --no-install-recommends nginx \
    && dpkg --compare-versions "$(dpkg-query -W -f='${Version}' nginx)" ge 1.28.3-2ubuntu1.13 \
    && rm -rf /var/lib/apt/lists/* \
    && install -d -o 10001 -g 10001 /app/nginx \
    && touch /app/nginx/access.conf
COPY nginx-runtime.conf /app/nginx.conf
COPY --from=build /tmp/ledgerpulse-nginx.conf /app/nginx/site.conf
COPY --from=build /app/dist /usr/share/nginx/html
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["nginx", "-e", "stderr", "-c", "/app/nginx.conf", "-g", "daemon off;"]
