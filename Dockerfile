# 出廠放行單電子化作業系統：容器映像檔（前端、後端一起建置成單一可執行檔）
#
#   docker build -t gatepass:1.0.0 .

# ---- 1. 建置前端（React + TypeScript） ----
FROM node:22-alpine AS web
WORKDIR /src/frontend
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci
COPY frontend/ ./
RUN npm run build

# ---- 2. 建置後端（Spring Boot），並把前端成品打包進去 ----
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY backend/pom.xml backend/pom.xml
RUN mvn -B -q -f backend/pom.xml dependency:go-offline
COPY backend/ backend/
COPY --from=web /src/frontend/dist frontend/dist
# 測試需要資料庫，由 CI 執行；映像檔建置時略過
RUN mvn -B -q -f backend/pom.xml -DskipTests package

# ---- 3. 執行環境：只有 JRE 與應用程式，以非 root 身分執行 ----
FROM eclipse-temurin:21-jre
RUN useradd --system --uid 10001 --no-create-home gatepass
WORKDIR /app
COPY --from=build /src/backend/target/gatepass.jar /app/gatepass.jar
ENV TZ=Asia/Taipei \
    JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8"
USER 10001
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/gatepass.jar"]
