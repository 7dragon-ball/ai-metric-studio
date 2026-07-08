# builder：JDK 21 + Maven，避免 Jenkins 节点 JDK 版本不足（DataEase 2.10.x 需 Java 21）
FROM docker.m.daocloud.io/library/maven:3.9-eclipse-temurin-21 AS builder

WORKDIR /build

COPY .mvn/settings.xml /root/.m2/settings.xml
COPY pom.xml .
COPY sdk/ sdk/
COPY core/ core/
COPY fork/ fork/

RUN mvn -s /root/.m2/settings.xml clean package -pl core/core-backend -am -DskipTests -q

FROM docker.m.daocloud.io/library/eclipse-temurin:21-jre-jammy

RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && mkdir -p /app/data /opt/ai-metric-studio/drivers

WORKDIR /app

COPY --from=builder /build/core/core-backend/target/ai-metric-studio.jar /app/ai-metric-studio.jar
COPY docker-entrypoint.sh /app/docker-entrypoint.sh
RUN chmod +x /app/docker-entrypoint.sh

ENV JAVA_OPTS_AUTO=true
ENV JAVA_OPTS_HEAP_RATIO=10
ENV JAVA_OPTS_HEAP_MIN_MB=512
ENV JAVA_OPTS_HEAP_MAX_MB=16384
ENV MS_SERVER_PORT=8090
ENV SPRING_PROFILES_ACTIVE=standalone,fork

EXPOSE 8090
HEALTHCHECK --interval=15s --timeout=5s --retries=20 --start-period=60s \
  CMD curl -sf http://127.0.0.1:8090/api/ai-metric-studio/health || exit 1

ENTRYPOINT ["/app/docker-entrypoint.sh"]
