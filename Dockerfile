FROM eclipse-temurin:21-jre-jammy

RUN mkdir -p /app/data /opt/ai-metric-studio/drivers
WORKDIR /app

COPY core/core-backend/target/ai-metric-studio.jar /app/ai-metric-studio.jar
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
