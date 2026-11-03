# One image: the React UI is built and served by the backend (same origin, no proxy needed).
#
# The image is a self-updating launcher (launcher.sh): on every start, and every few minutes
# while running, it fetches the latest mdms-leader-code/ from GitHub, builds it and runs it.
# So teammates only run `docker compose up -d`; nobody has to `git pull` or rebuild the image.
# The copy built below is the fallback for when GitHub cannot be reached.

FROM node:20.19-bookworm-slim AS ui
WORKDIR /ui
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY frontend/ ./
RUN npm run build

FROM maven:3.9.9-eclipse-temurin-17 AS api
WORKDIR /src
COPY backend/pom.xml .
RUN mvn -q -B dependency:go-offline
COPY backend/src ./src
COPY --from=ui /ui/dist ./src/main/resources/static
RUN mvn -q -B -DskipTests package

FROM eclipse-temurin:17-jdk-jammy
# git/ssh: the developer's SSH agent and identity work unchanged. JDK, Maven and Node: the
# launcher builds newer code inside the container.
RUN apt-get update \
    && apt-get install -y --no-install-recommends git openssh-client curl \
    && rm -rf /var/lib/apt/lists/* \
    && useradd --create-home --uid 1000 app \
    && mkdir -p /data && chown app:app /data
COPY --from=api /usr/share/maven /usr/share/maven
COPY --from=ui /usr/local/bin/node /usr/local/bin/node
COPY --from=ui /usr/local/lib/node_modules/npm /usr/local/lib/node_modules/npm
RUN ln -s /usr/share/maven/bin/mvn /usr/local/bin/mvn \
    && ln -s ../lib/node_modules/npm/bin/npm-cli.js /usr/local/bin/npm \
    && ln -s ../lib/node_modules/npm/bin/npx-cli.js /usr/local/bin/npx

# Fallback build, plus dependency caches that make the launcher's first build fast.
COPY --from=api /src/target/mdms-ledger.jar /opt/ledger/app.jar
COPY --from=api /root/.m2/repository /opt/ledger/m2-seed
COPY --from=ui /root/.npm /opt/ledger/npm-seed
COPY launcher.sh /opt/ledger/launcher.sh
RUN chmod -R a+rX /opt/ledger && chmod +x /opt/ledger/launcher.sh

USER app
WORKDIR /home/app
EXPOSE 8080
ENTRYPOINT ["bash", "/opt/ledger/launcher.sh"]
