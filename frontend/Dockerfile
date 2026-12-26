# stage 1: install pnpm dependencies, typecheck, and build the vite bundle
FROM node:22-alpine AS build
WORKDIR /app

# enable pnpm v12 via corepack to match pnpm-lock.yaml
ENV COREPACK_ENABLE_DOWNLOAD_PROMPT=0
RUN corepack enable && corepack prepare pnpm@12 --activate

COPY package.json pnpm-lock.yaml pnpm-workspace.yaml ./
RUN pnpm install --frozen-lockfile

COPY . .
# typecheck before building so broken types fail the docker build
RUN pnpm typecheck && pnpm build

# stage 2: serve static files and proxy /api calls to the internal backend
FROM nginx:1.27-alpine AS runtime
COPY --from=build /app/dist /usr/share/nginx/html
COPY nginx.conf.template /etc/nginx/templates/default.conf.template

ENV BACKEND_HOST=backend \
    BACKEND_PORT=8080
EXPOSE 80
