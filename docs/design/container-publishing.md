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

## 验证边界

修改发布流程、Dockerfile 或部署编排时，运行 `node --test scripts/publish-gate.test.mjs`，检查 Actions 语法、Compose 变量展开与镜像名，以及两个前端目标使用的 Nginx 配置。具备 Docker 环境时分别构建 `api`、`web` 和 `web-platform`，并检查容器健康状态。真实 GHCR 权限及镜像推送以远端工作流结果为准。

参考：[GitHub 官方镜像发布说明](https://docs.github.com/en/actions/tutorials/publish-packages/publish-docker-images)、[GHCR 权限与认证](https://docs.github.com/en/packages/working-with-a-github-packages-registry/working-with-the-container-registry)。
