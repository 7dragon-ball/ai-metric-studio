#!/bin/bash
set -euo pipefail

# 与 ai-platform / simple-etl 一致的 Jenkins 构建脚本
DOCKER_REGISTRY="${DOCKER_REGISTRY:-192.168.23.5:8083}"
PROJECT_NAME="ai-metric-studio"
ARCH=$(arch | grep -q x86_64 && echo "amd64" || echo "arm64")
GIT_COMMIT_SHORT=$(git rev-parse --short HEAD)

if [ -z "${BUILD_NUMBER:-}" ]; then
  VERSION="1.0.0"
else
  VERSION="1.0.${BUILD_NUMBER}"
fi

IMAGE_TAG="${VERSION}-${GIT_COMMIT_SHORT}-${ARCH}"
REGISTRY_IMAGE="${DOCKER_REGISTRY}/${PROJECT_NAME}:${IMAGE_TAG}"
ARCH_IMAGE="${DOCKER_REGISTRY}/${PROJECT_NAME}:${ARCH}"
LOCAL_IMAGE="${PROJECT_NAME}:latest"

cat <<EOF
=== 开始构建 ${REGISTRY_IMAGE} ===
构建信息:
  - 项目: ${PROJECT_NAME}
  - 架构: ${ARCH}
  - 版本: ${VERSION}
  - 提交: ${GIT_COMMIT_SHORT}
EOF

echo "=== Maven package (core-backend + fork) ==="
mvn -q clean package -pl core/core-backend -am -DskipTests

echo "=== Docker build ==="
docker build --platform "linux/${ARCH}" -t "${REGISTRY_IMAGE}" . || {
  echo "错误: Docker 镜像构建失败"
  exit 1
}

docker tag "${REGISTRY_IMAGE}" "${ARCH_IMAGE}"
docker tag "${REGISTRY_IMAGE}" "${LOCAL_IMAGE}"

if [ "${PUSH_IMAGE:-true}" != "true" ]; then
  echo "PUSH_IMAGE=false，跳过推送"
  exit 0
fi

echo "=== 推送镜像到 Registry ==="
docker push "${REGISTRY_IMAGE}" || { echo "错误: 推送镜像失败"; exit 1; }
docker push "${ARCH_IMAGE}" || { echo "错误: 推送架构标签失败"; exit 1; }

WORK_DIR="/tmp/build-${PROJECT_NAME}-${VERSION}"
mkdir -p "${WORK_DIR}"
trap 'rm -rf "${WORK_DIR}"' EXIT

echo "=== 保存镜像 tar 包 ==="
cd "${WORK_DIR}"
TAR_NAME="${PROJECT_NAME}.${IMAGE_TAG}.tgz"
docker save "${REGISTRY_IMAGE}" | gzip > "${TAR_NAME}"
md5sum "${TAR_NAME}" > "${TAR_NAME}.md5"

if [ -n "${BUILD_NUMBER:-}" ]; then
  echo "=== 上传到文件服务器 ==="
  identity=fileserver@192.168.3.35
  SAFE_BRANCH_NAME=$(echo "${BRANCH_NAME:-master}" | tr '/' '-')
  filedir="/home/fileserver/fileserver/${PROJECT_NAME}/${SAFE_BRANCH_NAME}/"

  ssh "${identity}" "mkdir -p ${filedir}/${BUILD_NUMBER}; rm -f ${filedir}/latest"
  scp "${TAR_NAME}" "${TAR_NAME}.md5" "${identity}:${filedir}/${BUILD_NUMBER}/"
  ssh "${identity}" "ln -sf ./${BUILD_NUMBER} ${filedir}/latest"

  echo "=== 清理本地镜像 ==="
  docker rmi "${REGISTRY_IMAGE}" 2>/dev/null || true
  docker rmi "${ARCH_IMAGE}" 2>/dev/null || true
  docker rmi "${LOCAL_IMAGE}" 2>/dev/null || true
fi

cat <<EOF
=== 构建完成 ===
  - 镜像: ${REGISTRY_IMAGE}
  - 架构标签: ${ARCH_IMAGE}（simple-etl deploy/build.sh 拉取此标签）
  - 文件: ${TAR_NAME}
EOF
