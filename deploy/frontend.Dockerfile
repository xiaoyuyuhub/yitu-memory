FROM public.ecr.aws/docker/library/node:24-bookworm-slim@sha256:d6aa754f16b3197301076f047b5def2f02ea1dbbc2ca920407d46d7ec7f87b20 AS build
WORKDIR /build
RUN npm install -g pnpm@11.5.2
COPY frontend/package.json frontend/pnpm-lock.yaml ./
RUN pnpm install --frozen-lockfile
COPY frontend/index.html frontend/tsconfig.json frontend/vite.config.ts ./
COPY frontend/src src
RUN pnpm build

FROM nginx:1.30.5-alpine@sha256:0985e772fb9f729e6fa0980da05fca5d9c468e870eed43071545afa9d2e27d94
COPY --from=build /build/dist /opt/yitu/dist
COPY deploy/web.conf.template /opt/yitu/web.conf.template
COPY deploy/start-web.sh /opt/yitu/start-web.sh
ENTRYPOINT ["/bin/sh", "/opt/yitu/start-web.sh"]
