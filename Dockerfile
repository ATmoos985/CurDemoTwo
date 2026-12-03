FROM ubuntu:24.04 AS cutkernel
WORKDIR /cutkernel
RUN apt-get -o Acquire::Retries=5 update \
    && apt-get -o Acquire::Retries=5 install -y --no-install-recommends g++ cmake ninja-build \
    && rm -rf /var/lib/apt/lists/*
COPY native-kernel ./native-kernel
RUN cmake -S native-kernel -B build -G Ninja -DCMAKE_BUILD_TYPE=Release \
    && cmake --build build --parallel 2 \
    && ctest --test-dir build --output-on-failure \
    && mkdir -p /output/licenses \
    && cp build/cutkernel_guillotine /output/cutkernel_guillotine \
    && cp build/cutkernel_irregular /output/cutkernel_irregular \
    && cp native-kernel/third_party/nlohmann/LICENSE.MIT /output/licenses/LICENSE-nlohmann-json.MIT \
    && cp native-kernel/third_party/clipper2/LICENSE /output/licenses/LICENSE-clipper2.txt

FROM ubuntu:24.04 AS solver
ARG PACKINGSOLVER_REVISION=3f4faae1a4bc42e2276c5729878933010d37ca14
RUN apt-get -o Acquire::Retries=5 update \
    && apt-get -o Acquire::Retries=5 install -y --no-install-recommends ca-certificates cmake g++ git make curl \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /solver
RUN git init && git remote add origin https://github.com/fontanf/packingsolver.git \
    && git fetch --depth 1 origin ${PACKINGSOLVER_REVISION} && git checkout --detach FETCH_HEAD
RUN cmake -S . -B build -DCMAKE_BUILD_TYPE=Release -DPACKINGSOLVER_BUILD_TEST=OFF -DPACKINGSOLVER_USE_CLP=OFF \
    && cmake --build build --target PackingSolver_rectangleguillotine_main PackingSolver_irregular_main --parallel 2 \
    && mkdir /output && cp build/src/rectangleguillotine/packingsolver_rectangleguillotine /output/ \
    && cp build/src/irregular/packingsolver_irregular /output/ \
    && mkdir /output/licenses && cp LICENSE /output/licenses/LICENSE-packingsolver \
    && find build/_deps -maxdepth 2 -type f \( -iname 'license*' -o -iname 'copying*' -o -iname 'copyright*' \) \
       -exec cp --parents '{}' /output/licenses/ \;

FROM node:22-bookworm-slim AS frontend-tests
WORKDIR /workspace
COPY src ./src
COPY frontend ./frontend
COPY integrations/mcp ./integrations/mcp
COPY integrations/inventory ./integrations/inventory
COPY benchmark ./benchmark
COPY scripts ./scripts
COPY .github/workflows/image.yml ./.github/workflows/image.yml
COPY .agents/skills/verify-cutdemotwo ./.agents/skills/verify-cutdemotwo
COPY Dockerfile ./Dockerfile
RUN npm ci --ignore-scripts --prefix frontend \
    && npm run typecheck --prefix frontend \
    && npm test --prefix frontend \
    && npm run build --prefix frontend \
    && node --test src/test/js/*.test.mjs \
    && node --test benchmark/*.test.mjs \
    && npm ci --ignore-scripts --prefix integrations/mcp \
    && npm test --prefix integrations/mcp \
    && node --test integrations/inventory/test/sync-worker.test.mjs \
    && node --test scripts/arch-coupling-audit.test.mjs \
    && node scripts/arch-coupling-audit.mjs --fail-on-cycle \
    && node --test scripts/workflow-closure-audit.test.mjs \
    && node scripts/workflow-closure-audit.mjs --fail \
    && touch /frontend-tests-passed

FROM ubuntu:24.04 AS slitting-python
RUN apt-get -o Acquire::Retries=5 update \
    && apt-get -o Acquire::Retries=5 install -y --no-install-recommends python3-venv ca-certificates \
    && rm -rf /var/lib/apt/lists/*
COPY scripts/solver-python-requirements.txt /tmp/solver-requirements.txt
RUN python3 -m venv /opt/slitting-python \
    && /opt/slitting-python/bin/pip install --no-cache-dir --only-binary=:all: -r /tmp/solver-requirements.txt

FROM maven:3.9-eclipse-temurin-17-noble AS build
ARG REQUIRE_NATIVE_SOLVERS=true
WORKDIR /workspace
RUN apt-get -o Acquire::Retries=5 update \
    && apt-get -o Acquire::Retries=5 install -y --no-install-recommends python3 \
    && rm -rf /var/lib/apt/lists/*
COPY --from=slitting-python /opt/slitting-python /opt/slitting-python
ENV HIGHS_PYTHON_PATH=/opt/slitting-python/bin/python
COPY --from=solver /output /opt/solver
COPY --from=cutkernel /output/cutkernel_guillotine /opt/solver/cutkernel_guillotine
COPY --from=cutkernel /output/cutkernel_irregular /opt/solver/cutkernel_irregular
COPY --from=frontend-tests /frontend-tests-passed /tmp/frontend-tests-passed
ENV PACKINGSOLVER_PATH=/opt/solver/packingsolver_rectangleguillotine
ENV PACKINGSOLVER_IRREGULAR_PATH=/opt/solver/packingsolver_irregular
ENV CUTKERNEL_GUILLOTINE_PATH=/opt/solver/cutkernel_guillotine
ENV CUTKERNEL_IRREGULAR_PATH=/opt/solver/cutkernel_irregular
COPY pom.xml .
COPY src ./src
COPY --from=frontend-tests /workspace/src/main/resources/static/app ./src/main/resources/static/app
RUN mvn -B -Dcutdemo.requireNativeSolvers=${REQUIRE_NATIVE_SOLVERS} verify

FROM eclipse-temurin:17-jre-noble
WORKDIR /app
RUN apt-get -o Acquire::Retries=5 update \
    && apt-get -o Acquire::Retries=5 install -y --no-install-recommends curl libstdc++6 libgomp1 python3 \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --system cutdemo && useradd --system --gid cutdemo cutdemo \
    && mkdir /app/data && chown cutdemo:cutdemo /app/data
COPY --from=build /workspace/target/CutDemoTwo-0.0.1-SNAPSHOT.jar /app/app.jar
COPY --from=slitting-python /opt/slitting-python /opt/slitting-python
ENV HIGHS_PYTHON_PATH=/opt/slitting-python/bin/python
COPY --from=solver /output /opt/solver
COPY --from=cutkernel /output/cutkernel_guillotine /opt/solver/cutkernel_guillotine
COPY --from=cutkernel /output/cutkernel_irregular /opt/solver/cutkernel_irregular
COPY --from=cutkernel /output/licenses/LICENSE-nlohmann-json.MIT /opt/solver/licenses/LICENSE-nlohmann-json.MIT
COPY --from=cutkernel /output/licenses/LICENSE-clipper2.txt /opt/solver/licenses/LICENSE-clipper2.txt
ENV PACKINGSOLVER_PATH=/opt/solver/packingsolver_rectangleguillotine
ENV PACKINGSOLVER_IRREGULAR_PATH=/opt/solver/packingsolver_irregular
ENV CUTKERNEL_GUILLOTINE_PATH=/opt/solver/cutkernel_guillotine
ENV CUTKERNEL_IRREGULAR_PATH=/opt/solver/cutkernel_irregular
USER cutdemo
EXPOSE 8080
HEALTHCHECK --interval=15s --timeout=5s --start-period=60s --retries=5 CMD curl --fail --silent http://127.0.0.1:8080/api/health || exit 1
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
