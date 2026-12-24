# The admin console: stage 1 builds the pages, stage 2 is nginx with the files and nothing else.
FROM node:24-alpine AS build
WORKDIR /src
COPY package.json package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY . .
# The login link stays on this address; nginx sends it on to AgentPass (nginx/console.conf.template).
RUN VITE_AGENTPASS_LOGIN_URL=/login npm run build

# Runs as uid 101 and listens on 8080: no root needed.
FROM nginxinc/nginx-unprivileged:stable-alpine-slim
# Base images are rebuilt only now and then. This adds the security updates that exist on the day of the build.
# nginx itself comes from nginx.org, whose signing key the image already has.
USER root
RUN apk upgrade --no-cache \
    && apk add --no-cache --upgrade \
        --repository "https://nginx.org/packages/alpine/v$(cut -d. -f1,2 /etc/alpine-release)/main" nginx \
    && find /etc/nginx -name '*.apk-new' -delete
COPY nginx/console.conf.template /etc/nginx/templates/default.conf.template
COPY nginx/security-headers.conf /etc/nginx/security-headers.conf
COPY --from=build /src/dist /usr/share/nginx/html/console
# AgentPass as this container reaches it, and as the admin's browser does. Set both when running the image.
ENV AGENTPASS_UPSTREAM=http://server:8080 \
    AGENTPASS_PUBLIC_URL=http://localhost:8080 \
    NGINX_ENVSUBST_FILTER=^AGENTPASS_
USER 101
EXPOSE 8080
