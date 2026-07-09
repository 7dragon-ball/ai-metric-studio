#!/bin/bash
set -euo pipefail

if [ "${JAVA_OPTS_AUTO:-}" = "true" ]; then
  TOTAL_MEM=$(awk '/MemTotal/ {print $2}' /proc/meminfo)
  HEAP_MB=$((TOTAL_MEM / 1024 / ${JAVA_OPTS_HEAP_RATIO:-10}))
  HEAP_MB=$((HEAP_MB > ${JAVA_OPTS_HEAP_MAX_MB:-16384} ? ${JAVA_OPTS_HEAP_MAX_MB:-16384} : HEAP_MB))
  HEAP_MB=$((HEAP_MB < ${JAVA_OPTS_HEAP_MIN_MB:-512} ? ${JAVA_OPTS_HEAP_MIN_MB:-512} : HEAP_MB))
  export JAVA_OPTS="${JAVA_OPTS:-} -Xms${HEAP_MB}m -Xmx${HEAP_MB}m -XX:+UseG1GC"
fi

export JAVA_OPTS="${JAVA_OPTS:-} -Dspring.profiles.active=${SPRING_PROFILES_ACTIVE:-standalone}"
export JAVA_OPTS="${JAVA_OPTS} -Dserver.port=${MS_SERVER_PORT:-8090}"

exec java ${JAVA_OPTS} -jar /app/ai-metric-studio.jar
