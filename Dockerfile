# 多阶段构建：后端、独立体验前端与 StaffOS 平台前端。
# api：Spring Boot 4 后端（Java 21）。
# web：独立体验前端，Nginx 转发 /api 请求。
# web-platform：平台前端，API 由 StaffOS 网关转发。

FROM eclipse-temurin:21-jdk AS backend-build
WORKDIR /workspace
COPY config config
COPY backend backend
WORKDIR /workspace/backend
RUN chmod +x mvnw && ./mvnw -q install -DskipTests -Dquality.skip=true

FROM node:24-alpine AS frontend-build
WORKDIR /workspace/frontend
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci
COPY frontend .
RUN npm run build

FROM eclipse-temurin:21-jre AS api
WORKDIR /app
COPY --from=backend-build /workspace/backend/bi-app/target/bi-app.jar /app/bi-app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-Xms256m", "-Xmx1024m", "-XX:+UseG1GC", "-jar", "/app/bi-app.jar"]

FROM nginx:alpine AS web
COPY --from=frontend-build /workspace/frontend/dist /usr/share/nginx/html
COPY deploy/nginx.quickstart.conf /etc/nginx/conf.d/default.conf
EXPOSE 80

FROM web AS web-platform
COPY deploy/nginx.conf /etc/nginx/conf.d/default.conf
