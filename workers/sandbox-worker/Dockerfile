FROM node:22-bookworm-slim@sha256:be979e5523c76fa4d5ca4ebd3099078f220aa47ec39c48ad5b5df9314debd6eb AS node-runtime

FROM python:3.12-slim@sha256:5b5fe805d367f8f5a359ded6ab2652b7f9a206453ee6ee789c0045ba6ec15016 AS sandbox

ARG REACHAI_VERSION=dev
LABEL org.opencontainers.image.title="ReachAI Sandbox Worker" \
      org.opencontainers.image.description="Zero-privilege isolated execution sidecar for Agent Skill scripts and Workflow CODE nodes" \
      org.opencontainers.image.source="https://github.com/w8123/EnterpriseAgentFramework" \
      org.opencontainers.image.version="${REACHAI_VERSION}"

COPY --from=node-runtime /usr/local/bin/node /usr/local/bin/node

RUN apt-get update && apt-get install -y --no-install-recommends bubblewrap util-linux \
    && rm -rf /var/lib/apt/lists/*

RUN groupadd --gid 65532 reachai \
    && useradd --uid 65532 --gid 65532 --create-home --home-dir /home/reachai --shell /usr/sbin/nologin reachai \
    && mkdir -p /app /workspace /tmp/reachai-sandbox-cache /tmp/reachai-sandbox-runs \
    && chown -R 65532:65532 /app /workspace /tmp/reachai-sandbox-cache /tmp/reachai-sandbox-runs

WORKDIR /app
COPY --chown=65532:65532 package.json ./package.json
COPY --chown=65532:65532 src ./src

ENV NODE_ENV=production \
    REACHAI_SANDBOX_HOST=0.0.0.0 \
    REACHAI_SANDBOX_PORT=18608 \
    REACHAI_SANDBOX_CACHE_DIR=/tmp/reachai-sandbox-cache \
    REACHAI_SANDBOX_WORK_DIR=/tmp/reachai-sandbox-runs \
    REACHAI_SANDBOX_NODE_MODULES=/opt/reachai-node/node_modules

EXPOSE 18608
USER 65532:65532

HEALTHCHECK --interval=10s --timeout=3s --start-period=5s --retries=3 \
  CMD ["node", "-e", "fetch('http://127.0.0.1:' + (process.env.REACHAI_SANDBOX_PORT || 18608) + '/healthz').then(r => process.exit(r.ok ? 0 : 1)).catch(() => process.exit(1))"]

ENTRYPOINT ["node", "/app/src/cli.mjs"]

FROM sandbox AS sandbox-office
USER root
COPY office-requirements.txt /tmp/office-requirements.txt
# GHSA-rr9w-vmjp-9cg9: omit the unused native ImageMath extension until Pillow is patched.
RUN apt-get update && apt-get install -y --no-install-recommends fonts-noto-cjk \
 && rm -rf /var/lib/apt/lists/* \
 && python3 -m pip install --no-cache-dir --require-hashes --only-binary=:all: -r /tmp/office-requirements.txt \
 && rm -f /usr/local/lib/python*/site-packages/PIL/_imagingmath*.so \
 && python3 -I -c "from importlib.util import find_spec; from PIL import Image, ImageChops; assert find_spec('PIL._imagingmath') is None" \
 && python3 -c "import openpyxl, docx, pptx, matplotlib, pandas"
ENV REACHAI_SANDBOX_PROFILE=office
USER 65532:65532

# --- Built-in Full Sandbox Target ---
FROM node-runtime AS sandbox-full-node-deps
WORKDIR /opt/reachai-node
COPY full-node/package.json full-node/package-lock.json ./
RUN npm ci --omit=dev --no-audit --no-fund \
 && npm cache clean --force

FROM sandbox-office AS sandbox-full
USER root
COPY full-requirements.txt /tmp/full-requirements.txt
RUN apt-get update && apt-get install -y --no-install-recommends \
    libreoffice-writer-nogui libreoffice-calc-nogui libreoffice-impress-nogui \
    ffmpeg chromium tesseract-ocr tesseract-ocr-chi-sim tesseract-ocr-eng \
 && rm -rf /var/lib/apt/lists/* \
 && soffice --headless --version >/dev/null \
 && ffmpeg -version >/dev/null \
 && chromium --version >/dev/null \
 && tesseract --version >/dev/null \
 && dpkg-query -W fonts-noto-cjk >/dev/null \
 && python3 -m pip install --no-cache-dir --require-hashes --only-binary=:all: -r /tmp/full-requirements.txt \
 && python3 -I -c "from importlib.util import find_spec; assert find_spec('PIL._imagingmath') is None"
COPY --from=sandbox-full-node-deps /opt/reachai-node/node_modules /opt/reachai-node/node_modules
RUN chmod -R a+rX /opt/reachai-node \
 && ln -sfn /opt/reachai-node/node_modules /node_modules
ENV REACHAI_SANDBOX_NODE_MODULES=/opt/reachai-node/node_modules \
    NODE_PATH=/opt/reachai-node/node_modules \
    REACHAI_SANDBOX_PROFILE=full
USER 65532:65532
RUN MPLCONFIGDIR=/tmp OPENBLAS_NUM_THREADS=1 python3 -I -c "import openpyxl, docx, pptx, matplotlib, pandas, PIL, PIL.Image, numpy; import importlib.util; importlib.util.find_spec('pymupdf') and importlib.import_module('pymupdf') or importlib.import_module('fitz')" \
 && cd /tmp && node --disable-proto=delete --input-type=module -e 'import { createRequire } from "node:module"; const req = createRequire(import.meta.url); for (const m of ["dayjs","exceljs","sharp","lodash"]) { await import(m); req(m); }'

FROM sandbox-full AS sandbox-default
