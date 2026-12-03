FROM node:24-alpine AS build
WORKDIR /app/tc-ui
COPY tc-ui/package.json tc-ui/package-lock.json ./
RUN npm ci
COPY tc-ui/ ./
COPY tc-query-api/src/main/resources/openapi/tc-query-api.openapi.yaml /app/tc-query-api/src/main/resources/openapi/tc-query-api.openapi.yaml
RUN npm run build

FROM nginx:1.27-alpine
RUN apk add --no-cache jq
COPY tc-ui/nginx.conf /etc/nginx/conf.d/default.conf
COPY tc-ui/docker/40-runtime-config.sh /docker-entrypoint.d/40-runtime-config.sh
COPY --from=build /app/tc-ui/dist /usr/share/nginx/html
RUN chmod +x /docker-entrypoint.d/40-runtime-config.sh
