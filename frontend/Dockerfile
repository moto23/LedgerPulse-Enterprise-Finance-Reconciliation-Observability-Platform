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

FROM nginxinc/nginx-unprivileged:stable-alpine@sha256:f5116ed4606f3eb015dd4a8e28cb9b351476dc0ad4bc6e9f93b19cec130cdf03
USER root
RUN apk upgrade --no-cache
COPY --from=build /tmp/ledgerpulse-nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/dist /usr/share/nginx/html
USER 101
EXPOSE 8080
