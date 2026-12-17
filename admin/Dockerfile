FROM node:22-alpine AS client
WORKDIR /src
COPY admin/package*.json ./
RUN npm ci --ignore-scripts
COPY admin .
RUN npm run build
FROM caddy:2-alpine
COPY --from=client /src/dist /srv
