# GHCR 镜像发布与部署

## 发布规则

`.github/workflows/publish-images.yml` 为 `staff-os/agentic-bi` 发布两份 `linux/amd64` 镜像：

| 镜像 | Dockerfile 目标 | 内容 |
| --- | --- | --- |
| `ghcr.io/staff-os/agentic-bi-api` | `api` | Java 21 运行时与应用 JAR |
| `ghcr.io/staff-os/agentic-bi-web` | `web-platform` | 编译后的前端与 StaffOS 平台 Nginx 配置 |

- `main` 的 `ci` 通过后：发布两份 `sha-<完整的 40 位提交号>` 镜像，都成功后再把两份 `main` 标签移到该提交。
- `ci` 失败、取消或尚未结束的提交不发布镜像。[门禁脚本](../../scripts/publish-gate.mjs)只认本仓库推送 `main` 触发的 `ci`，拉取请求和其他分支的通过记录无效。
- `main` 标签始终指向最新的、两份镜像齐全的已通过提交。较早的提交晚完成时不会覆盖新版本。
- 推送 `v*` 标签：核对该提交已在 `main` 上通过 `ci`，再发布同名标签，例如 Git 标签 `v1.0.0` 对应镜像标签 `v1.0.0`。
- 手动运行：在 Actions 的 **Publish container images → Run workflow** 选择 `main` 或 `v*` 标签。同样要求该提交已通过 `ci`，其他分支跳过发布。标签早于 `ci` 结束时任务会失败，通过后重跑即可。
- 每次发布都生成 `sha-` 标签，不生成 `latest`。
- 两份镜像分别缓存构建层，发布结果中的摘要与标签写入 Actions Summary。

发布使用内置 `GITHUB_TOKEN`，发布任务声明 `contents: read` 和 `packages: write`，无需增加个人访问令牌 Secret。组织必须允许仓库创建包；如果同名包已经存在，需要在包的 **Package settings → Manage Actions access** 中授予本仓库写权限。镜像通过 OCI source 标签关联源码仓库。

发布到服务器前需确认两份镜像发布任务全部成功。两个 `sha-` 或 `v*` 镜像的推送不是原子操作，失败时可重跑失败任务；不要在仅一份镜像完成时升级。移动两份 `main` 标签是先后两步，中途失败时重跑 `Move main tag`。生产应固定版本标签或提交标签，并保留上一个版本号，避免自动跟随可变的 `main`。

## StaffOS 平台部署

首次使用先复制 `deploy/.env.example` 为 `deploy/.env`，填写其中的数据库密码、JWT 密钥和数据源加密密钥等配置。`.env` 和本地集成目录不进入版本库或 Docker 构建上下文。

在 `deploy/.env` 设置前后端共用版本，例如已成功发布的：

```dotenv
BI_IMAGE_TAG=v1.0.0
```

部署机需要支持 Linux amd64 容器，并已启动 StaffOS 平台及其 `platform_net` 网络。如果镜像为私有包，先使用有包读取权限的账号登录；密码提示中输入具有 `read:packages` 权限的 classic PAT：

```bash
docker login ghcr.io -u staffos
```

从仓库根目录执行：

```bash
docker compose --env-file deploy/.env -f deploy/docker-compose.yml config --images
docker compose --env-file deploy/.env -f deploy/docker-compose.yml pull bi-api bi-web
docker compose --env-file deploy/.env -f deploy/docker-compose.yml up -d
docker compose --env-file deploy/.env -f deploy/docker-compose.yml ps
```

前后端的 JAR、静态文件及 Nginx 配置都由镜像提供，不再挂载本地 `bi-app.jar`、`dist` 和 `nginx.conf`。`deploy/integrations` 仍以只读方式挂载，用于自备数据库驱动和 `enterprise.yml`。数据库继续使用原有 `bi_meta` 卷。

从旧版编排升级时，移除自定义 Compose 覆盖文件中相同的 JAR、静态目录和 Nginx 挂载，避免覆盖镜像内容；旧 `JAVA_IMAGE`、`NGINX_IMAGE` 变量不再控制应用镜像。不要执行 `down -v`，它会删除数据库卷。

回退应用镜像时，将 `BI_IMAGE_TAG` 改回之前的版本，再执行上面的拉取、启动命令。应用启动可能执行数据库迁移，回退前应核实数据库版本兼容性并按备份方案处理，不能仅靠换镜像回退数据库。

前端平台镜像只提供静态资源，API 由 StaffOS 网关路由；健康检查使用 Alpine 内置的 `wget`。`docker-compose.quickstart.yml` 仍显式构建 `web` 目标，继续使用自带 `/api` 代理的独立体验配置。

## 测试环境部署与回滚

```bash
node scripts/deploy-test.mjs deploy             # 部署 origin/main 的最新提交，也可指定主线提交
node scripts/deploy-test.mjs status             # 当前版本、可回滚的版本、最近记录
node scripts/deploy-test.mjs evidence           # 只读检查当前实例与验收记录，输出 JSON
node scripts/deploy-test.mjs rollback           # 回到上一个版本
```

测试机取 Git 配置 `bi.testHost`，没有时用预检的 `bi.preprHost`。环境使用独立的 Compose 项目、数据库卷和 8092 端口，默认目录 `/opt/staffos-test/bi-accept`，可用环境变量 `BI_TEST_DIR` 改为其他绝对路径。首次部署时按完整路径生成 Compose 项目名，记录在 `env` 的 `BI_TEST_PROJECT`，不同目录互不影响，之后不要修改。同时运行多套时，首次部署用 `BI_TEST_PORT` 指定不同端口。测试机需要 Docker Compose、Python 3、OpenSSL 和 flock。

- 只部署 origin/main 上已发布 `sha-` 镜像的提交。镜像由执行命令的电脑下载，逐层校验摘要后经 SSH 载入，测试机不需要访问 GitHub。
- 镜像和 Compose 文件按目标版本选择。部署、查看和回滚使用操作者当前提交中的控制脚本，因此切回旧应用后仍能读取新格式的恢复点。操作前先更新本地交付工具。
- 切换前核对两份镜像的源码提交标签，启动后核对实际运行的镜像和首页摘要。业务验收覆盖匿名拒绝、管理员和专用分析师登录、分析师不能管理账号、管理员不能读取别人的临时文件，以及对合成 CSV 的问数。按 CSV 独立计算预期金额，核对实际结构化金额及数据范围，最后删除临时会话与文件。专用分析师账号留在隔离测试元库复用。验收不连接真实模型、邮件和外部系统。
- 升级前备份数据库。启动或验收失败时恢复原版本和这份备份，命令在旧版本通过业务验收后返回退出码 3。探针结果和运行镜像摘要保存在 `checks`，容器日志保存在 `failures`。中途断开或旧版复验仍失败时保留恢复点，下次部署或回滚从该状态恢复。
- 手动回滚先备份当前数据。迁移历史的版本、脚本或校验和变化时恢复升级前的备份，升级后写入的数据保存在回滚前的备份里。迁移历史相同时保留现有数据。旧版备份只记录迁移数时，从备份读取迁移历史核对，无法核对时保留当前版本和数据。上一个版本没有通过验收时恢复回滚前的版本和数据。只能回滚一次，之后需重新部署。
- 密钥和管理员密码首次部署时在测试机生成，保存在部署目录的 `env`，权限为仅所有者可读，不会输出。登录账号为 `admin`，密码见其中的 `BI_TEST_PASSWORD`。
- 监听地址首次部署时写入 `env`。测试机按 IP 配置时监听该 IP，使用 SSH 别名时只监听本机，需要从其他电脑访问时修改 `BI_TEST_LISTEN` 后重新部署。
- 自动清理本环境一小时前的旧镜像标签和版本，保留当前和上一个版本，以及最近 7 份备份。全局提交标签供同机其他环境使用，由服务器统一维护。

这套环境用于验收已发布的镜像，不用于生产，也不经过 StaffOS 网关。

部署、恢复或手动回滚通过业务探针后，在部署目录原子写入 `acceptance.json`，记录提交、镜像、三个实例的身份和启动时间、项目、端口、首页摘要、验收项目及通过时间。对应的 `checks` 日志附上回执摘要。凭据、上传内容和用户会话保留在隔离环境内。

`evidence` 使用本地提交内的探针通过 SSH 读取，持有共享锁时核对当前版本、最近日志、实例健康与首页。无需登录应用或创建会话。核对通过返回 `verified` 和退出码 0。正在变更或存在恢复点返回 `in_progress`，缺少回执为 `missing`，超过 24 小时或来自未来为 `stale`，记录不符、重启或首页改变为 `invalid`，站点不可达为 `unavailable`，未配置主机为 `not_checked`，以上情况均返回退出码 2。首次升级工具后需部署一次才能产生验收证据。[交付回执](codex-delivery.md#自动交付命令)会再检查合并提交和注册表镜像。

## 验证边界

修改发布流程、Dockerfile 或部署编排时，运行 `node --test scripts/publish-gate.test.mjs scripts/deploy-test.test.mjs`，检查 Actions 语法、Compose 变量展开与镜像名，以及两个前端目标使用的 Nginx 配置。具备 Docker 环境时分别构建 `api`、`web` 和 `web-platform`，并检查容器健康状态。真实 GHCR 权限及镜像推送以远端工作流结果为准。

参考：[GitHub 官方镜像发布说明](https://docs.github.com/en/actions/tutorials/publish-packages/publish-docker-images)、[GHCR 权限与认证](https://docs.github.com/en/packages/working-with-a-github-packages-registry/working-with-the-container-registry)。
