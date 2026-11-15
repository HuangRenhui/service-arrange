# 构建：JDK 21 + Maven
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml ./
COPY backend/pom.xml ./backend/
COPY backend/engine/pom.xml ./backend/engine/
COPY backend/web/pom.xml ./backend/web/
# 先装父 POM 与模块 POM，利用 Docker 层缓存
RUN mvn -q -N install \
    && cd backend && mvn -q -N install \
    && mvn -q -pl engine install -DskipTests
COPY backend ./backend
# clean 必须保留：构建上下文可能带入本地 target，不 clean 会把旧 class 打进镜像
RUN cd backend && mvn -q -DskipTests clean package

# 运行：仅 JRE，非 root 用户
FROM eclipse-temurin:21-jre
WORKDIR /app
# curl 仅用于容器健康检查，装完立即清理包索引
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && useradd -r -m sa \
    && mkdir -p /app/data/files \
    && chown -R sa /app
COPY --from=build /build/backend/web/target/service-arrange.jar /app/service-arrange.jar
USER sa
EXPOSE 8082
ENV JAVA_OPTS="-Xms256m -Xmx1024m -Duser.timezone=Asia/Shanghai"
ENV SPRING_PROFILES_ACTIVE=prod
# MongoDB 不可达时 /health 会在 server-selection-timeout（默认 3s）内返回 503，留足 10s 预算
HEALTHCHECK --interval=30s --timeout=10s --start-period=60s --retries=3 \
    CMD curl -fsS http://127.0.0.1:8082/servicearrange/health || exit 1
ENTRYPOINT ["sh", "-c", "java $JAVA_OPTS -jar /app/service-arrange.jar"]
