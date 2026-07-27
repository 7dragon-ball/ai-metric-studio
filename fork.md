# AI Metric Studio（指标开发微服务）二次改造版

## 开源溯源与协议说明

本项目为基于开源项目的二次定制改造版本，严格遵循对应开源协议合规要求：

- 原项目开源地址：https://github.com/dataease/dataease （镜像：https://gitee.com/fit2cloud-feizhiyun/DataEase ）
- 原项目开源协议：GPLv3
- Fork / 改造基准版本：DataEase **v2.10.25**（commit `3ca4445`）；本仓库开源公示 Tag：`open-source-v2.10.25-metric.1`；包版本属性 `dataease.version=2.10.25`
- 改造主体：四川华鲲振宇信息技术有限责任公司
- 改造用途：私有化部署、商用定制（作为平台「数据增强 - 指标开发」后端微服务）

## 自定义改动记录（完整改造说明）

本次基于原版开源项目，**仅对本微服务**进行以下定制修改；平台前端 SPA、平台后端、ETL 等均为**独立仓库/独立进程**，不在本仓库内：

1. **功能新增**
   - 新增独立模块 `fork/`（包名 `io.dataease.fork.*`），经 Spring 扩展/替换对接上游，避免大面积改写上游业务包结构。
   - 平台对接：平台 Token 鉴权、Inner Secret、数据源绑定与 Calcite/JDBC 桥接（`Platform*`），数据集预览走平台数据源能力。
   - 主题库发布/物化：数据集发布、撤回；DuckDB 物化经平台 Inner API（begin / append / promote / abort / upsert），避免本服务直写共享 DuckDB 文件锁冲突。
   - 数据同步：同步配置、立即同步、Cron 调度、全量替换 / UPSERT 及同步日志。
   - 权限：对接平台操作权限与主题库数据集数据权限（含权限列表接口）。
   - 许可：对接平台/本机授权代理（`LicenseFilter` / `LicenseAgentClient`），排除/兼容上游内置 License 组件。
   - 健康检查与 Inner 数据集接口，供平台编排与探活。
   - 已发布数据集结构保护：发布后禁止改表结构（须先撤回），后端 Aspect 拦截非重命名保存。

2. **功能优化**
   - 默认**不构建、不部署**上游 Vue 前端（`core-frontend`）；前端由平台独立应用承载。
   - 关闭/旁路本服务内 Flyway，库表迁移交由平台数据增强迁移体系统一管理。
   - DuckDB 路径与环境校验、物化分页与超时等参数可配置（`ForkProperties` 等）。
   - 多数据源（含金仓/达梦等）场景下 schema 别名、预览 SQL、方言兼容等桥接适配，降低跨源预览失败率。

3. **Bug 修复**
   - 修复直连共享 DuckDB 导致的写锁争用（改为平台侧 HTTP 物化）。
   - 修复已发布后仍可改结构导致元数据与物化表不一致（编辑锁定）。
   - 修复跨源查询 schema 别名、联合查询同名列冲突、DuckDB 标识符/挂载路径、数据集 ID 精度丢失、数据权限 SQL 表达式、管理员权限数字类型转换等平台嵌入场景问题。

4. **配置适配**
   - 容器化：多阶段 `Dockerfile`（JDK 21 Maven 编译 + JRE 运行），入口 `docker-entrypoint.sh`，健康检查 `/api/ai-metric-studio/health`。
   - CI：`jenkins.sh` 构建并推送镜像（registry 可由环境变量覆盖）。
   - 关键环境变量：`MS_DB_*`、`MS_PLATFORM_URL`、`MS_LICENSE_AGENT_URL`、`MS_DUCKDB_PATH`、`MS_SERVER_PORT`（默认 8090）、`SPRING_PROFILES_ACTIVE=standalone`。

## 合规声明

1. 本仓库仅包含【DataEase 开源源码 + 本仓库 `fork/` 等自定义改造内容】，**不包含**平台自研业务后端、平台前端、流程编排服务及其他微服务源码；
2. 所有对本开源基线的改造内容随本仓库开源公示，遵循 **GPLv3** 要求；
3. 本公司自研的业务系统、前端服务、其他微服务均为**独立进程、独立仓库**，与本开源改造项目进程隔离；其闭源商用部分不在本仓库分发范围内，与本开源改造项目完全隔离，保持闭源商用，不受开源协议传染。

## 编译部署说明

**环境要求**：JDK 21、Maven 3.9+（本地编译）；或仅需 Docker（推荐，编译在镜像内完成）。

### 本地编译（开发）

```bash
git clone <本开源仓库地址>
cd ai-metric-studio
git checkout open-source-v2.10.25-metric.1

# 仅打包后端可执行 Jar（跳过前端）
mvn clean package -pl core/core-backend -am -DskipTests
# 产物：core/core-backend/target/ai-metric-studio.jar
```

### Docker 一键构建

```bash
docker build \
  --build-arg MS_BUILD_VERSION=open-source-v2.10.25-metric.1 \
  -t ai-metric-studio:open-source-v2.10.25-metric.1 .

docker run -d --name ai-metric-studio \
  -p 8090:8090 \
  -e MS_SERVER_PORT=8090 \
  -e SPRING_PROFILES_ACTIVE=standalone \
  -e SPRING_FLYWAY_ENABLED=false \
  -e MS_PLATFORM_URL=http://<平台后端地址> \
  -e MS_LICENSE_AGENT_URL=http://<授权服务地址> \
  -e MS_DUCKDB_PATH=/data/storage.duckdb \
  -e MS_DB_HOST=<mysql主机> \
  -e MS_DB_PORT=3306 \
  -e MS_DB_NAME=<库名> \
  -e MS_DB_USER=<用户> \
  -e MS_DB_PASSWORD=<密码> \
  -v /data/metric-duckdb:/data \
  ai-metric-studio:open-source-v2.10.25-metric.1

curl -sf http://127.0.0.1:8090/api/ai-metric-studio/health
```


> 完整私有化套件中的库表迁移、前端页面、主题库 DuckDB 管理由**平台侧独立工程**提供；开源本仓仅保证 **Metric Studio 后端微服务**可独立编译与容器运行。
