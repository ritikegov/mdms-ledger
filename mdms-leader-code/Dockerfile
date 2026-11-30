# One image: the React UI is built and served by the backend (same origin, no proxy needed).
# To update the tool: `git pull`, then `docker compose up -d --build`.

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

# kubectl, for the optional port-forward to mdms-v2 (KUBE_CONTEXT in .env). Checksum-verified.
FROM maven:3.9.9-eclipse-temurin-17 AS kubectl
ARG KUBECTL_VERSION=v1.35.0
ARG TARGETARCH=amd64
RUN curl -fsSLo /kubectl "https://dl.k8s.io/release/${KUBECTL_VERSION}/bin/linux/${TARGETARCH}/kubectl" \
 && echo "$(curl -fsSL "https://dl.k8s.io/release/${KUBECTL_VERSION}/bin/linux/${TARGETARCH}/kubectl.sha256")  /kubectl" | sha256sum -c - \
 && chmod 0755 /kubectl

FROM eclipse-temurin:17-jre-jammy
RUN useradd --create-home --uid 1000 app
COPY --from=kubectl /kubectl /usr/local/bin/kubectl
COPY --from=api /src/target/mdms-ledger.jar /opt/ledger/app.jar
COPY --chmod=0755 entrypoint.sh /usr/local/bin/ledger-entrypoint
WORKDIR /home/app
EXPOSE 8080
# Runs as root only to copy the kubeconfig, then as `app` (see entrypoint.sh).
ENTRYPOINT ["/usr/local/bin/ledger-entrypoint"]
