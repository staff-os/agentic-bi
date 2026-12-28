# 平台指标采集与探针

管理接口与业务登录隔离。只有健康、存活和就绪三个 GET 探针匿名开放，均不显示组件详情。StaffOS 注册清单与两套 Compose 均以 `/actuator/health/readiness` 接流量，检查实例是否接收请求及元数据库状态。实例处于拒绝流量状态时，新业务请求返回 503。存活探针用 `/actuator/health/liveness`，不因模型不可用重启实例。不要用总健康掩盖就绪失败。

## 用已有采集器接入

默认禁用指标读取。为采集服务独立生成 32 字节随机数，编码成十六进制。令牌只支持 32 到 128 位字母、数字、下划线或短横线。不得复用登录密钥或用户令牌。

- API 从 `BI_METRICS_TOKEN_FILE` 读取文件，或通过 `BI_METRICS_TOKEN` 注入令牌，只选一种。凭据为空、冲突、无效或文件不可读时关闭指标读取。关闭或轮换凭据时重启 API，并同步更新采集器，核实新令牌生效、旧令牌失效。
- `BI_METRICS_SOURCE` 限定采集器的单个直连 IP，留空仅允许 IPv4 和 IPv6 回环地址。不要配置共享业务代理的 IP。指标服务不信任客户端自报的转发头。
- 仅采集器直接向内网 API 发出 `GET /actuator/prometheus`，使用 `Authorization: Bearer <令牌>`。匿名、普通用户、管理员、网关会话和错误令牌均不能读取。令牌不能调用业务 API。
- 可直接复用 [prometheus.yml](prometheus.yml) 的任务，按环境替换目标和凭据文件。多实例要逐个抓取。跨主机部署须通过隔离的加密通道。网关不应公开代理 `/actuator`。独立体验版 Nginx 和 Vite 不再转发此路径。

## 选用随附采集器

以下命令在仓库根目录执行，适用于已完成平台部署配置的 Linux 主机。先在仓库外通过密钥管理工具准备随机令牌文件，仅允许 API 和 Prometheus 运行账号读取，确认 Docker 挂载后两端均可读。Compose 中的服务共用这个文件，明文不会写进环境变量或镜像。

```sh
export BI_METRICS_SECRET_PATH=/etc/staffos-secrets/bi-metrics
docker compose --env-file deploy/.env -f deploy/docker-compose.yml -f deploy/observability/compose.yml config --quiet
docker compose --env-file deploy/.env -f deploy/docker-compose.yml -f deploy/observability/compose.yml up -d
```

采集器使用独立内部网络，默认子网 `172.29.193.0/29`、采集器地址 `172.29.193.3`。与现有网络冲突时同时修改 `BI_METRICS_SUBNET` 和 `BI_METRICS_SOURCE`。查询端口只绑定宿主机回环地址，默认 `9090`，可用 `BI_PROMETHEUS_PORT` 调整。确认 `up{job="bi-api"}` 为 1，再检查 `/alerts` 和采集新鲜度。采集器离线时仍需独立探测告警。此配置只计算告警，外部通知须接入部署方的 Alertmanager 并设置独立受控网络。

## 运营信号

P1 在原有规则上增加模型调用和看板异常告警。十分钟内已观测的模型阶段至少 20 次且超时或失败占比达到 20% 时告警。看板十分钟内至少 5 次失败、超时或部分失败时告警，取消与权限拒绝不计。以上是试运行阈值，按实际流量调整。检查 `promtool check rules alerts.yml` 和 `promtool test rules alerts.test.yml` 后再加载。版本估价、错查复核、资产与投递明细只在[租户运行诊断](../../docs/design/observability-p1.md)查看，不放进公开标签。

## 持续运营

[运行参数叠加文件](runtime.yml)可配合平台或独立体验 Compose 使用。默认不外发追踪。连接内部采集器和排查导出失败见[追踪说明](trace/README.md)。全局调度参数、预算的启停范围和制品回退注意事项见 [P2 运行说明](../../docs/design/observability-p2.md)。观测告警共九条，P2 新增追踪传输失败、查询排队压力两条。

## 升级与数据边界

先准备专用抓取网络和凭据，在隔离实例验证，再切换流量并撤销旧代理。检查已保存时序中旧的 `dataSource`、`datasets` 标签，按原数据保留策略清理或收紧访问。版本回退期间仍应在网络侧禁止外部读取指标。

本配置只抓取指标，不接入容器日志、浏览器错误原文或追踪。默认关闭 Nginx 访问日志。禁止直接转发 API 标准输出、Nginx 错误日志、业务审计表和请求体。首次启动应通过密钥管理工具提供 `BI_AUTH_BOOTSTRAP_PASSWORD`，避免自动生成的临时密码出现在本机启动日志。任何新增日志采集仅允许明确列出的安全字段，并在出口验证对账号、会话、SQL、地址、参数、模型输入和凭据的隔离。
