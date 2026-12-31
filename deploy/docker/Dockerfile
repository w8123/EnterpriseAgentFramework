# ReachAI 镜像：从源码构建后端服务（server，含 5 个核心服务与可选 document 服务）和管理台前端（web）。
# 构建上下文是仓库根目录：
#   docker build -f deploy/docker/Dockerfile --target server -t reachai-server .
#   docker build -f deploy/docker/Dockerfile --target web    -t reachai-web .
# GitHub Actions（.github/workflows/images.yml）用它发布 ghcr.io/w8123/reachai-server-public 和 reachai-web-public。

# C# SDK 作为业务系统的 NuGet 下载制品随 Control 发布。
FROM --platform=$BUILDPLATFORM mcr.microsoft.com/dotnet/sdk:10.0.403@sha256:212fe4cb74627d5adf9817a4088906ae3edff1bd853bb27565d4b46731efe61e AS dotnet-sdk
WORKDIR /src/sdks/dotnet
COPY sdks/dotnet/global.json sdks/dotnet/LICENSE ./
COPY sdks/dotnet/ReachAI.AspNetCore ReachAI.AspNetCore
RUN dotnet pack ReachAI.AspNetCore/ReachAI.AspNetCore.csproj -c Release -o /out \
    -p:Deterministic=true -p:DeterministicTimestamp=2026-01-01T00:00:00Z \
    -p:SuppressImplicitGitSourceLink=true -p:EnableSourceControlManagerQueries=false \
    -p:IncludeSourceRevisionInInformationalVersion=false -p:DebugType=none -p:DebugSymbols=false \
    -p:PathMap=/src/sdks/dotnet/ReachAI.AspNetCore=/_/src

FROM node:22-bookworm-slim@sha256:be979e5523c76fa4d5ca4ebd3099078f220aa47ec39c48ad5b5df9314debd6eb AS dotnet-sdk-package
WORKDIR /package
COPY scripts/sdk/canonicalize-nuget.mjs ./canonicalize-nuget.mjs
COPY --from=dotnet-sdk /out/ReachAI.AspNetCore.*.nupkg /raw/
RUN set -eu; set -- /raw/ReachAI.AspNetCore.*.nupkg; test "$#" = 1; node canonicalize-nuget.mjs "$1" "$(basename "$1")"

FROM --platform=$BUILDPLATFORM python:3.12-slim@sha256:5b5fe805d367f8f5a359ded6ab2652b7f9a206453ee6ee789c0045ba6ec15016 AS python-sdk-package
WORKDIR /src
COPY sdks/python/pyproject.toml sdks/python/LICENSE sdks/python/
COPY sdks/python/src sdks/python/src
COPY scripts/sdk/pack-python-sdk-artifacts.py scripts/sdk/pack-python-sdk-artifacts.py
COPY sdks/python/wheel-metadata sdks/python/wheel-metadata
COPY services/reachai-control-service/src/main/resources/ai-assist/artifacts/python-sdk/*.sha256 services/reachai-control-service/src/main/resources/ai-assist/artifacts/python-sdk/
RUN python scripts/sdk/pack-python-sdk-artifacts.py --assemble services/reachai-control-service/src/main/resources/ai-assist/artifacts/python-sdk

FROM --platform=$BUILDPLATFORM node:22-bookworm-slim@sha256:be979e5523c76fa4d5ca4ebd3099078f220aa47ec39c48ad5b5df9314debd6eb AS node-sdk-package
WORKDIR /src
COPY sdks/node/package.json sdks/node/package-lock.json sdks/node/tsconfig.json sdks/node/build-html.mjs sdks/node/README.md sdks/node/LICENSE sdks/node/
COPY sdks/node/src sdks/node/src
COPY scripts/sdk/pack-node-sdk-artifacts.mjs scripts/sdk/pack-node-sdk-artifacts.mjs
RUN node scripts/sdk/pack-node-sdk-artifacts.mjs

FROM --platform=$BUILDPLATFORM python:3.12-slim@sha256:5b5fe805d367f8f5a359ded6ab2652b7f9a206453ee6ee789c0045ba6ec15016 AS go-sdk-package
WORKDIR /src
COPY sdks/go/ sdks/go/
COPY scripts/sdk/pack-go-sdk-artifacts.py scripts/sdk/pack-go-sdk-artifacts.py
RUN python scripts/sdk/pack-go-sdk-artifacts.py

# jar 和前端静态文件与 CPU 架构无关，在构建机本身的架构上编译，多架构镜像不用模拟编译
FROM --platform=$BUILDPLATFORM maven:3.9-eclipse-temurin-17@sha256:1a352420f7aba21f5ad08df31bab55f74c013fb491f1ae8ab1dd7ff9ed698584 AS backend-build
WORKDIR /src
COPY pom.xml ./
COPY shared/reachai-database shared/reachai-database
COPY shared/ai-common shared/ai-common
COPY shared/ai-runtime-contract shared/ai-runtime-contract
COPY sdks/java/reachai-capability-sdk sdks/java/reachai-capability-sdk
COPY sdks/java/reachai-workflow-jvm sdks/java/reachai-workflow-jvm
COPY sdks/java/reachai-spring-boot2-starter sdks/java/reachai-spring-boot2-starter
COPY services/reachai-model-service services/reachai-model-service
COPY services/reachai-knowledge-service services/reachai-knowledge-service
COPY services/reachai-capability-service services/reachai-capability-service
COPY services/reachai-runtime-service services/reachai-runtime-service
COPY services/reachai-document-service services/reachai-document-service
COPY services/reachai-control-service services/reachai-control-service
COPY --from=dotnet-sdk-package /package/ReachAI.AspNetCore.*.nupkg services/reachai-control-service/src/main/resources/ai-assist/artifacts/dotnet-sdk/
COPY --from=python-sdk-package /src/services/reachai-control-service/src/main/resources/ai-assist/artifacts/python-sdk/ services/reachai-control-service/src/main/resources/ai-assist/artifacts/python-sdk/
COPY --from=node-sdk-package /src/services/reachai-control-service/src/main/resources/ai-assist/artifacts/node-sdk/ services/reachai-control-service/src/main/resources/ai-assist/artifacts/node-sdk/
COPY --from=go-sdk-package /src/services/reachai-control-service/src/main/resources/ai-assist/artifacts/go-sdk/ services/reachai-control-service/src/main/resources/ai-assist/artifacts/go-sdk/
RUN cd services/reachai-control-service/src/main/resources/ai-assist/artifacts/dotnet-sdk \
 && for file in ReachAI.AspNetCore.*.nupkg; do \
      test "$(sha256sum "$file" | cut -d ' ' -f 1)" = "$(tr -d '[:space:]' < "$file.sha256")" || exit 1; \
    done
# Database resources are packaged once for all services and the offline CLI.
COPY sql sql
RUN --mount=type=cache,target=/root/.m2 \
    set -eu; mvn -B -q -pl :reachai-spring-boot2-starter,:reachai-workflow-jvm -am package -Dmaven.test.skip=true \
 && mkdir /java-sdk \
 && version=$(sed -n 's|.*<reachai.sdk.version>\([^<]*\)</reachai.sdk.version>.*|\1|p' pom.xml) \
 && test -n "$version" \
 && echo "$version" >/java-sdk/version \
 && for module in reachai-capability-sdk reachai-spring-boot2-starter reachai-workflow-jvm; do \
      cp "sdks/java/$module/target/$module-$version.jar" /java-sdk/; \
    done

FROM python-sdk-package AS java-sdk-package
COPY scripts/sdk/canonicalize-java-sdk.py scripts/sdk/canonicalize-java-sdk.py
COPY --from=backend-build /java-sdk /java-sdk
COPY services/reachai-control-service/src/main/resources/ai-assist/artifacts/java-sdk /published
RUN set -eu; mkdir /out; version=$(cat /java-sdk/version); \
    for module in reachai-capability-sdk reachai-spring-boot2-starter reachai-workflow-jvm; do \
      name="$module-$version"; \
      python scripts/sdk/canonicalize-java-sdk.py "$module" "$version" <"/java-sdk/$name.jar" >"/out/$name.jar"; \
      for ext in jar pom; do \
        file="/published/$name.$ext"; \
        if [ "$ext" = jar ]; then file="/out/$name.jar"; fi; \
        test "$(sha256sum "$file" | cut -d ' ' -f 1)" = "$(tr -d '[:space:]' < "/published/$name.$ext.sha256")" || exit 1; \
      done; \
    done

FROM backend-build AS backend
COPY --from=java-sdk-package /out/ services/reachai-control-service/src/main/resources/ai-assist/artifacts/java-sdk/
RUN --mount=type=cache,target=/root/.m2 \
    mvn -B -q package -DskipTests -Dreachai.python.prebuilt=true \
 && mkdir -p /out \
 && for s in model knowledge capability runtime document control; do \
      cp services/reachai-$s-service/target/reachai-$s-service-1.0.0-SNAPSHOT.jar /out/reachai-$s-service.jar; \
    done

FROM --platform=$BUILDPLATFORM node:22-bookworm-slim@sha256:be979e5523c76fa4d5ca4ebd3099078f220aa47ec39c48ad5b5df9314debd6eb AS frontend
WORKDIR /src/ai-admin-front
COPY ai-admin-front/package.json ai-admin-front/package-lock.json ./
RUN --mount=type=cache,target=/root/.npm npm ci --no-audit --no-fund
COPY ai-admin-front ./
# SDK 包会带上 Control 里的嵌入对话速查文档
COPY services/reachai-control-service/src/main/resources/ai-assist/skills/reachai-onboarding/references /src/services/reachai-control-service/src/main/resources/ai-assist/skills/reachai-onboarding/references
RUN NODE_OPTIONS=--max-old-space-size=4096 npm run build

FROM eclipse-temurin:17-jre@sha256:d5ba8a33c5ed157816c148ec3010926438430d197cd435324c9ef17fd86df75f AS server
ARG REACHAI_VERSION=dev
LABEL org.opencontainers.image.title="ReachAI server" \
      org.opencontainers.image.source="https://github.com/w8123/EnterpriseAgentFramework" \
      org.opencontainers.image.version="${REACHAI_VERSION}"
WORKDIR /app
COPY services/reachai-document-service/requirements-pdf.txt /opt/reachai-pdf/requirements.txt
# GHSA-rr9w-vmjp-9cg9: omit the unused native ImageMath extension until Pillow is patched.
RUN apt-get update && apt-get install -y --no-install-recommends curl python3-venv poppler-utils fonts-wqy-zenhei \
 && python3 -m venv /opt/reachai-pdf/venv \
 && /opt/reachai-pdf/venv/bin/pip install --require-hashes --no-cache-dir --only-binary=:all: -r /opt/reachai-pdf/requirements.txt \
 && rm -f /opt/reachai-pdf/venv/lib/python*/site-packages/PIL/_imagingmath*.so \
 && /opt/reachai-pdf/venv/bin/python -I -c "from importlib.util import find_spec; from PIL import Image, ImageChops; assert find_spec('PIL._imagingmath') is None" \
 && /opt/reachai-pdf/venv/bin/python -I -c "import pdfluent, pypdfium2, PIL, fontTools, pikepdf" \
 && rm -rf /var/lib/apt/lists/*
ENV REACHAI_PDF_PYTHON=/opt/reachai-pdf/venv/bin/python
COPY --from=backend /out/ /app/
COPY deploy/docker/start-service.sh /app/start-service.sh
# 各后端服务共用 /app/data：首次启动生成的密钥 secrets.properties、知识库原件、Skill 产物都在这里
ENV REACHAI_HOME=/app/data REACHAI_VERSION=${REACHAI_VERSION}
RUN chmod +x /app/start-service.sh && mkdir -p /app/data
VOLUME ["/app/data"]
ENTRYPOINT ["/app/start-service.sh"]

FROM nginx:1.27-alpine@sha256:65645c7bb6a0661892a8b03b89d0743208a18dd2f3f17a54ef4b76fb8e2f2a10 AS web
ARG REACHAI_VERSION=dev
LABEL org.opencontainers.image.title="ReachAI web" \
      org.opencontainers.image.source="https://github.com/w8123/EnterpriseAgentFramework" \
      org.opencontainers.image.version="${REACHAI_VERSION}"
COPY --from=frontend /src/ai-admin-front/dist /usr/share/nginx/html
COPY --from=frontend /src/ai-admin-front/dist/sdk/embed-chat/versions /opt/reachai-sdk-versions
COPY deploy/docker/nginx.conf /etc/nginx/templates/default.conf.template
COPY deploy/docker/40-publish-embed-versions.sh /docker-entrypoint.d/40-publish-embed-versions.sh
RUN chmod +x /docker-entrypoint.d/40-publish-embed-versions.sh
# nginx 官方镜像启动时把模板里的 ${REACHAI_CONTROL_UPSTREAM} 换成实际地址
ENV REACHAI_CONTROL_UPSTREAM=reachai-control:18603 NGINX_ENVSUBST_FILTER=^REACHAI_

FROM node:22-bookworm-slim@sha256:be979e5523c76fa4d5ca4ebd3099078f220aa47ec39c48ad5b5df9314debd6eb AS sandbox-node

FROM python:3.12-slim@sha256:5b5fe805d367f8f5a359ded6ab2652b7f9a206453ee6ee789c0045ba6ec15016 AS sandbox
ARG REACHAI_VERSION=dev
LABEL org.opencontainers.image.title="ReachAI sandbox" \
      org.opencontainers.image.description="Optional zero-privilege isolated execution sidecar for Agent Skill scripts and Workflow CODE nodes" \
      org.opencontainers.image.source="https://github.com/w8123/EnterpriseAgentFramework" \
      org.opencontainers.image.version="${REACHAI_VERSION}"
COPY --from=sandbox-node /usr/local/bin/node /usr/local/bin/node
RUN apt-get update && apt-get install -y --no-install-recommends bubblewrap util-linux \
 && rm -rf /var/lib/apt/lists/* \
 && node --version && python3 --version
RUN groupadd --gid 65532 reachai \
 && useradd --uid 65532 --gid 65532 --create-home --home-dir /home/reachai --shell /usr/sbin/nologin reachai \
 && mkdir -p /app /workspace /tmp/reachai-sandbox-cache /tmp/reachai-sandbox-runs \
 && chown -R 65532:65532 /app /workspace /tmp/reachai-sandbox-cache /tmp/reachai-sandbox-runs
WORKDIR /app
COPY --chown=65532:65532 workers/sandbox-worker/package.json ./package.json
COPY --chown=65532:65532 workers/sandbox-worker/src ./src
ENV NODE_ENV=production \
    REACHAI_VERSION=${REACHAI_VERSION} \
    REACHAI_SANDBOX_HOST=0.0.0.0 \
    REACHAI_SANDBOX_PORT=18608 \
    REACHAI_SANDBOX_CACHE_DIR=/tmp/reachai-sandbox-cache \
    REACHAI_SANDBOX_WORK_DIR=/tmp/reachai-sandbox-runs \
    REACHAI_SANDBOX_NODE_MODULES=/opt/reachai-node/node_modules
EXPOSE 18608
USER 65532:65532
ENTRYPOINT ["node", "/app/src/cli.mjs"]

FROM sandbox AS sandbox-office
USER root
COPY workers/sandbox-worker/office-requirements.txt /tmp/office-requirements.txt
# GHSA-rr9w-vmjp-9cg9: omit the unused native ImageMath extension until Pillow is patched.
RUN apt-get update && apt-get install -y --no-install-recommends fonts-noto-cjk \
 && rm -rf /var/lib/apt/lists/* \
 && python3 -m pip install --no-cache-dir --require-hashes --only-binary=:all: -r /tmp/office-requirements.txt \
 && rm -f /usr/local/lib/python*/site-packages/PIL/_imagingmath*.so \
 && python3 -I -c "from importlib.util import find_spec; from PIL import Image, ImageChops; assert find_spec('PIL._imagingmath') is None" \
 && python3 -c "import openpyxl, docx, pptx, matplotlib, pandas"
ENV REACHAI_SANDBOX_PROFILE=office
USER 65532:65532

FROM sandbox-node AS sandbox-full-node-deps
WORKDIR /opt/reachai-node
COPY workers/sandbox-worker/full-node/package.json workers/sandbox-worker/full-node/package-lock.json ./
RUN npm ci --omit=dev --no-audit --no-fund \
 && npm cache clean --force

FROM sandbox-office AS sandbox-full
USER root
COPY workers/sandbox-worker/full-requirements.txt /tmp/full-requirements.txt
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
