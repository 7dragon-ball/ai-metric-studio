#!/bin/bash
set -euo pipefail

ARCH="${ARCH:-$(uname -m | grep -q x86_64 && echo amd64 || echo arm64)}"
DOCKER_REGISTRY="${DOCKER_REGISTRY:-192.168.23.5:8083}"
VERSION="${BUILD_NUMBER:-local}"
COMMIT="${GIT_COMMIT:-$(git rev-parse --short HEAD 2>/dev/null || echo nogit)}"
IMAGE_TAG="${VERSION}-${COMMIT}-${ARCH}"
IMAGE_NAME="${DOCKER_REGISTRY}/ai-metric-studio:${IMAGE_TAG}"

echo "=== AI Metric Studio build (${ARCH}) ==="
mvn -q clean package -pl core/core-backend -am -DskipTests

echo "=== Docker build ${IMAGE_NAME} ==="
docker build -t "${IMAGE_NAME}" .
docker tag "${IMAGE_NAME}" "${DOCKER_REGISTRY}/ai-metric-studio:latest"
docker tag "${IMAGE_NAME}" "ai-metric-studio:latest"

if [ "${PUSH_IMAGE:-true}" = "true" ]; then
  docker push "${IMAGE_NAME}"
  docker push "${DOCKER_REGISTRY}/ai-metric-studio:latest"
fi

echo "Done: ${IMAGE_NAME}"
