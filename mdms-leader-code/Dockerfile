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

FROM eclipse-temurin:17-jre-jammy
RUN useradd --create-home --uid 1000 app
COPY --from=api /src/target/mdms-ledger.jar /opt/ledger/app.jar
USER app
WORKDIR /home/app
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/opt/ledger/app.jar"]
