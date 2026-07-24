#!/bin/bash
set -e

SCRIPT_DIR=$(cd "$(dirname "$0")" && pwd)
cd "${SCRIPT_DIR}"

# Jenkins 并行构建时 Console 常无 "Running on ..."，此处显式打印节点信息
cat <<EOF
=== 构建节点 ===
  - NODE_NAME: ${NODE_NAME:-unknown}
  - NODE_LABELS: ${NODE_LABELS:-unknown}
  - HOSTNAME: $(hostname 2>/dev/null || echo unknown)
  - WORKSPACE: ${WORKSPACE:-$(pwd)}
  - JOB_NAME: ${JOB_NAME:-local}
  - BUILD_NUMBER: ${BUILD_NUMBER:-local}
  - 根分区: $(df -h / 2>/dev/null | tail -1 || echo '不可用')
EOF

# 统一构建参数（与 simple-etl jenkins.sh 同结构）
export MS_DOCKER_REGISTRY="${MS_DOCKER_REGISTRY:-192.168.23.5:8083}"
export MS_PROJECT_NAME="${MS_PROJECT_NAME:-ai-metric-studio}"
export MS_ARCH=$(arch | grep -q x86_64 && echo "amd64" || echo "arm64")

if [ -z "${BUILD_NUMBER:-}" ]; then
  export MS_VERSION="1.0.0"
else
  export MS_VERSION="1.0.${BUILD_NUMBER}"
fi

GIT_COMMIT_SHORT=$(git rev-parse --short HEAD)
IMAGE_TAG="${MS_VERSION}-${GIT_COMMIT_SHORT}-${MS_ARCH}"
REGISTRY_IMAGE="${MS_DOCKER_REGISTRY}/${MS_PROJECT_NAME}:${IMAGE_TAG}"
ARCH_IMAGE="${MS_DOCKER_REGISTRY}/${MS_PROJECT_NAME}:${MS_ARCH}"
LOCAL_IMAGE="${MS_PROJECT_NAME}:latest"

cat <<EOF
=== 开始构建 ${REGISTRY_IMAGE} ===
构建信息:
  - 项目: ${MS_PROJECT_NAME}
  - 架构: ${MS_ARCH}
  - 版本: ${MS_VERSION}
  - 提交: ${GIT_COMMIT_SHORT}
EOF

# ARM 节点 daocloud 常超时，默认回退 Docker Hub（可通过 MAVEN_IMAGE / JRE_IMAGE 覆盖）
if [ "${MS_ARCH}" = "arm64" ]; then
  MAVEN_IMAGE="${MAVEN_IMAGE:-maven:3.9-eclipse-temurin-21}"
  JRE_IMAGE="${JRE_IMAGE:-eclipse-temurin:21-jre-jammy}"
else
  MAVEN_IMAGE="${MAVEN_IMAGE:-docker.m.daocloud.io/library/maven:3.9-eclipse-temurin-21}"
  JRE_IMAGE="${JRE_IMAGE:-docker.m.daocloud.io/library/eclipse-temurin:21-jre-jammy}"
fi

# 构建镜像（编译在 Dockerfile 内完成，无需宿主机 mvn）
echo "=== 构建 Metric Studio 镜像 ==="
echo "  - Maven 基础镜像: ${MAVEN_IMAGE}"
echo "  - JRE 基础镜像: ${JRE_IMAGE}"
docker build --platform "linux/${MS_ARCH}" \
  --build-arg MAVEN_IMAGE="${MAVEN_IMAGE}" \
  --build-arg JRE_IMAGE="${JRE_IMAGE}" \
  --build-arg MS_BUILD_VERSION="${MS_VERSION}" \
  -t "${REGISTRY_IMAGE}" . || {
  echo "错误: Docker 镜像构建失败"
  exit 1
}

docker tag "${REGISTRY_IMAGE}" "${LOCAL_IMAGE}"

# 浮动架构标签仅 test 分支覆盖，供 simple-etl deploy 默认拉取；
# 非 test 联调请用版本号标签，或 ETL 打包时设置 METRIC_BACKEND_IMAGE
SAFE_BRANCH=$(echo "${BRANCH_NAME:-}" | tr '/' '-')
UPDATE_ARCH_TAG=false
if [ "${SAFE_BRANCH}" = "test" ]; then
  UPDATE_ARCH_TAG=true
  docker tag "${REGISTRY_IMAGE}" "${ARCH_IMAGE}"
fi

if [ "${PUSH_IMAGE:-true}" != "true" ]; then
  echo "PUSH_IMAGE=false，跳过推送"
  exit 0
fi

echo "=== 推送镜像到 Registry ==="
docker push "${REGISTRY_IMAGE}" || { echo "错误: 推送镜像失败"; exit 1; }
if [ "${UPDATE_ARCH_TAG}" = "true" ]; then
  echo "分支为 test，更新浮动架构标签: ${ARCH_IMAGE}"
  docker push "${ARCH_IMAGE}" || { echo "错误: 推送架构标签失败"; exit 1; }
else
  echo "分支为 '${BRANCH_NAME:-unknown}'（非 test），跳过浮动架构标签 ${ARCH_IMAGE}（simple-etl 默认仍拉 test 产物）"
fi

WORK_DIR="/tmp/build-${MS_PROJECT_NAME}-${MS_VERSION}"
mkdir -p "${WORK_DIR}"
trap 'rm -rf "${WORK_DIR}"' EXIT

echo "=== 保存镜像 tar 包 ==="
cd "${WORK_DIR}"
TAR_NAME="${MS_PROJECT_NAME}.${IMAGE_TAG}.tgz"
docker save "${REGISTRY_IMAGE}" | gzip > "${TAR_NAME}"
md5sum "${TAR_NAME}" > "${TAR_NAME}.md5"

if [ -n "${BUILD_NUMBER:-}" ]; then
  echo "=== 上传到文件服务器 ==="
  identity=fileserver@192.168.3.35
  SAFE_BRANCH_NAME=$(echo "${BRANCH_NAME:-master}" | tr '/' '-')
  filedir="/home/fileserver/fileserver/${MS_PROJECT_NAME}/${SAFE_BRANCH_NAME}/"

  ssh "${identity}" "mkdir -p ${filedir}/${BUILD_NUMBER}; rm -f ${filedir}/latest"
  scp "${TAR_NAME}" "${TAR_NAME}.md5" "${identity}:${filedir}/${BUILD_NUMBER}/"
  ssh "${identity}" "ln -sf ./${BUILD_NUMBER} ${filedir}/latest"

  echo "=== 清理本地镜像 ==="
  docker rmi "${REGISTRY_IMAGE}" 2>/dev/null || true
  if [ "${UPDATE_ARCH_TAG}" = "true" ]; then
    docker rmi "${ARCH_IMAGE}" 2>/dev/null || true
  fi
  docker rmi "${LOCAL_IMAGE}" 2>/dev/null || true
fi

cat <<EOF
=== 构建完成 ===
  - 镜像: ${REGISTRY_IMAGE}
  - 架构标签: $([ "${UPDATE_ARCH_TAG}" = "true" ] && echo "${ARCH_IMAGE}（已更新，simple-etl deploy 默认拉取）" || echo "未更新（非 test；联调请用上方版本号标签或 METRIC_BACKEND_IMAGE）")
  - 文件: ${TAR_NAME}
EOF
