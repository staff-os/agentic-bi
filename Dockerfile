# Multi-stage Dockerfile for standalone agentic-bi quickstart.
# Targets:
#   - api : Spring Boot 4 backend (Java 21)
#   - web : React 19 frontend served by Nginx with /api reverse proxy

FROM eclipse-temurin:21-jdk AS backend-build
WORKDIR /workspace
COPY mvnw pom.xml ./
COPY .mvn .mvn
COPY bi-bom bi-bom
COPY bi-common bi-common
COPY bi-semantic bi-semantic
COPY bi-query-engine bi-query-engine
COPY bi-datasource bi-datasource
COPY bi-modeling bi-modeling
COPY bi-dashboard bi-dashboard
COPY bi-monitor bi-monitor
COPY bi-permission bi-permission
COPY bi-freshness bi-freshness
COPY bi-metrics bi-metrics
COPY bi-analysis bi-analysis
COPY bi-skill-hub bi-skill-hub
COPY bi-review bi-review
COPY bi-agent-runtime bi-agent-runtime
COPY bi-evolution bi-evolution
COPY bi-scheduler bi-scheduler
COPY bi-governance bi-governance
COPY bi-app bi-app
RUN chmod +x mvnw && ./mvnw -q install -DskipTests -Dquality.skip=true

FROM node:24-alpine AS frontend-build
WORKDIR /workspace/bi-web
COPY bi-web/package.json bi-web/package-lock.json ./
RUN npm ci
COPY bi-web .
RUN npm run build

FROM eclipse-temurin:21-jre AS api
WORKDIR /app
COPY --from=backend-build /workspace/bi-app/target/bi-app.jar /app/bi-app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-Xms256m", "-Xmx1024m", "-XX:+UseG1GC", "-jar", "/app/bi-app.jar"]

FROM nginx:alpine AS web
COPY --from=frontend-build /workspace/bi-web/dist /usr/share/nginx/html
COPY deploy/nginx.quickstart.conf /etc/nginx/conf.d/default.conf
EXPOSE 80
