# builder：容器内 Maven 编译（JDK 21），避免 Jenkins 节点 JDK 版本不足
ARG MAVEN_IMAGE=docker.m.daocloud.io/library/maven:3.9-eclipse-temurin-21
ARG JRE_IMAGE=docker.m.daocloud.io/library/eclipse-temurin:21-jre-jammy

FROM ${MAVEN_IMAGE} AS builder

WORKDIR /app

COPY .mvn/settings.xml /root/.m2/settings.xml

COPY pom.xml .
COPY fork/pom.xml fork/
COPY sdk/pom.xml sdk/
COPY sdk/common/pom.xml sdk/common/
COPY sdk/api/pom.xml sdk/api/
COPY sdk/api/api-base/pom.xml sdk/api/api-base/
COPY sdk/api/api-permissions/pom.xml sdk/api/api-permissions/
COPY sdk/api/api-sync/pom.xml sdk/api/api-sync/
COPY sdk/distributed/pom.xml sdk/distributed/
COPY sdk/extensions/pom.xml sdk/extensions/
COPY sdk/extensions/extensions-view/pom.xml sdk/extensions/extensions-view/
COPY sdk/extensions/extensions-datasource/pom.xml sdk/extensions/extensions-datasource/
COPY sdk/extensions/extensions-datafilling/pom.xml sdk/extensions/extensions-datafilling/
COPY core/pom.xml core/
COPY core/core-frontend/pom.xml core/core-frontend/
COPY core/core-backend/pom.xml core/core-backend/

RUN mvn -s /root/.m2/settings.xml dependency:go-offline -pl core/core-backend -am -DskipTests -U || true

COPY . .

ARG MS_BUILD_VERSION=dev
ENV MS_BUILD_VERSION=${MS_BUILD_VERSION}
RUN mvn -s /root/.m2/settings.xml package -pl core/core-backend -am -DskipTests -U

FROM ${JRE_IMAGE}

WORKDIR /app

ENV JAVA_OPTS_AUTO=true
ENV JAVA_OPTS_HEAP_RATIO=10
ENV JAVA_OPTS_HEAP_MIN_MB=512
ENV JAVA_OPTS_HEAP_MAX_MB=16384
ENV JAVA_HOME=/opt/java/openjdk
ENV PATH="${JAVA_HOME}/bin:${PATH}"
ENV MS_SERVER_PORT=8090
ENV SPRING_PROFILES_ACTIVE=standalone,fork

RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && mkdir -p /app/data /opt/ai-metric-studio/drivers

COPY --from=builder /app/core/core-backend/target/ai-metric-studio.jar /app/ai-metric-studio.jar
COPY docker-entrypoint.sh /app/docker-entrypoint.sh
RUN chmod +x /app/docker-entrypoint.sh

EXPOSE 8090
HEALTHCHECK --interval=15s --timeout=5s --retries=20 --start-period=60s \
  CMD curl -sf http://127.0.0.1:8090/api/ai-metric-studio/health || exit 1

ENTRYPOINT ["/app/docker-entrypoint.sh"]
