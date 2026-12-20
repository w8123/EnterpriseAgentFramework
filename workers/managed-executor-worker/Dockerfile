FROM node:20.12.2-bookworm-slim@sha256:72f2f046a5f8468db28730b990b37de63ce93fd1a72a40f531d6aa82afdf0d46 AS build

WORKDIR /build
COPY package.json package-lock.json tsconfig.json ./
RUN npm ci --ignore-scripts
COPY src ./src
RUN npm run build

FROM node:20.12.2-bookworm-slim@sha256:72f2f046a5f8468db28730b990b37de63ce93fd1a72a40f531d6aa82afdf0d46 AS runtime

ARG CODEX_VERSION=0.144.3
ARG OPENCODE_VERSION=1.2.27
LABEL org.opencontainers.image.title="ReachAI Managed Executor Worker" \
      org.opencontainers.image.description="Isolated Codex and OpenCode harness adapter and evidence collector" \
      ai.reach.executor.codex-version="${CODEX_VERSION}" \
      ai.reach.executor.opencode-version="${OPENCODE_VERSION}"

WORKDIR /opt/reachai-runners
COPY runners/package*.json ./
ENV PATH="/opt/reachai-runners/node_modules/.bin:${PATH}"
RUN apt-get update \
    && apt-get install -y --no-install-recommends ca-certificates git \
    && rm -rf /var/lib/apt/lists/* \
    && node -e "const d = require('./package.json').dependencies; if (d['@openai/codex'] !== process.env.CODEX_VERSION || d['opencode-ai'] !== process.env.OPENCODE_VERSION) throw Error('Update runners/package.json and package-lock.json to match the requested versions')" \
    && npm ci --omit=dev --ignore-scripts --no-audit --no-fund \
    && opencode run --help | grep -q -- '--format' \
    && npm cache clean --force \
    && groupadd --gid 65532 reachai \
    && useradd --uid 65532 --gid 65532 --create-home --home-dir /home/reachai reachai

WORKDIR /app
RUN mkdir -p /app/.reachai-bootstrap
COPY package.json package-lock.json ./
RUN npm ci --omit=dev --ignore-scripts \
    && npm cache clean --force
COPY --from=build /build/dist ./dist

ENV NODE_ENV=production \
    HOME=/home/reachai \
    CODEX_HOME=/run/reachai/codex-home

USER 65532:65532
ENTRYPOINT ["node", "/app/dist/src/remote-cli.js"]
