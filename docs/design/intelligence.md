# 智能检索、时序分析与 MCP

## 从哪里开始

在仓库根目录执行 `docker compose -f docker-compose.quickstart.yml up --build`。使用演示环境的数据管理员登录，依次体验以下操作。

1. 进入「企业 → 指标目录」，点「语义检索」。输入“销售收入”“下单笔数”或“按渠道查看”，检查匹配原因。原有的域和指标类型筛选仍然生效。
2. 打开「订单数 → 关系图谱」，点击交易渠道日汇总，沿第二层关系查看同源指标。图谱展示指标依赖、来源数据集、可用维度及上级维度。每次最多返回 200 条边。
3. 进入「我的分析」，新建分析并添加 GMV。展开「时序预测与异常检测」，选择日粒度、56 个历史周期和 5 个预测周期。滑动时间轴或使用方向键核对各点数值。预测不会写回业绩数据。
4. 在指标目录底部可复制 MCP 地址。连接方式见下文。

## 选择向量模型

可在「企业 → 系统管理 → 大模型管理 → 向量模型（Embedding）」测试和启用兼容接口。页面配置优先于下表中的部署变量，停用后使用本地文本向量，清除配置后恢复部署默认。详见[向量模型设置](model-management.md)。

## 检索和权限

默认使用本地 512 维字符 n 元组向量、逆文档频率和内置业务词组，按余弦相似度排序，同时给准确名称、别名、定义和关系命中加权。这是一种轻量文本检索方式。需要学习型向量时可配置嵌入接口。缺少明确指标的问句可以使用检索结果补充澄清候选，仍由用户选择。明确选择规则模式时不调用外部嵌入模型。

服务器按当前租户、语义版本和实际可见目录构建索引命名空间。下线或无权查询的指标不进入候选。图数据只包含可见节点标识和关系，响应再与当前权限核对。嵌入模型接收可见的业务名称、同义词、描述、关系名称及搜索词。配置时确认接收方可处理这些数据。索引中不存业务结果行。外部检索服务异常时降级到本地，界面提示降级。旧命名空间不参与新检索，维护时可在停用检索写入后清理专用缓存表和专用图节点，首次访问会按需重建。

| 服务环境变量 | 配置说明 |
|---|---|
| BI_PGVECTOR_ENABLED | 默认 false。完成数据库初始化后设为 true |
| BI_EMBEDDING_URL | 可选，填完整的兼容 embeddings 接口地址，支持批量输入和按 index 返回向量 |
| BI_EMBEDDING_MODEL、BI_EMBEDDING_KEY | 嵌入模型名及服务端密钥，独立于聊天模型 |
| BI_NEO4J_URL | 可选，填完整的 Query API v2 地址，例如 http://neo4j:7474/db/neo4j/query/v2 |
| BI_NEO4J_USER、BI_NEO4J_PASSWORD | 专用账号，需允许读取、合并 BiTerm 节点与 BI_LINK 关系 |
| BI_MCP_ORIGINS | 接受携带 Origin 的客户端时填写精确来源，逗号分隔。默认仅允许不发送 Origin 的非浏览器客户端 |

### pgvector 和 Neo4j

指标目录的两层关系图与[发布前影响分析](impact.md)共用 Neo4j 连接配置。影响分析有独立的后台批次和租户开关。原有目录图对外契约保持兼容。

`deploy/docker-compose.yml` 中的 `bi-meta` 直接使用 [pgvector 项目发布的公开镜像](https://github.com/pgvector/pgvector#docker) `pgvector/pgvector:1.0.0-pg16`，对应 pgvector 1.0.0 和 PostgreSQL 16。升级时直接修改该服务的 `image` 标签，在部署目录运行 `docker compose config --images` 确认实际镜像。

**新库初始化**。镜像包含扩展文件，数据库仍需启用扩展。先按原流程启动 BI 并等待 Flyway 完成，再在 deploy 目录对元库运行以下命令。不要提前在空库中创建索引表，否则会影响首次迁移。

~~~bash
docker compose exec -T bi-meta sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -v ON_ERROR_STOP=1' < pgvector-init.sql
~~~

确认应用账号可读写 bi_metric_vectors，再将 BI_PGVECTOR_ENABLED 设为 true 并执行 `docker compose up -d --no-deps bi-api`。向量表按命名空间过滤后执行精确余弦检索。

**已有库升级**。先保存部署配置和逻辑备份，验证备份可恢复。从 Alpine 或自编译镜像切换到公开的 Debian 镜像时，用独立的新数据卷启动目标库，在空库恢复备份，核对扩展、迁移记录、业务数据和检索结果。切换前停止写入并同步最后的变动，保留旧卷和旧镜像以便回退。不要让两套数据库进程同时使用同一数据目录。

更换镜像不会自动升级已有库中安装的扩展。核对 `SELECT extversion FROM pg_extension WHERE extname='vector';`，确认支持升级路径后按需执行 `ALTER EXTENSION vector UPDATE;`，并复查向量维度和相似度。跨 PostgreSQL 主版本升级需另按 [PostgreSQL 升级说明](https://www.postgresql.org/docs/16/upgrading.html) 迁移。

Neo4j 使用参数化 Cypher 按需同步和查询两层关系。应用端只接受部署配置的服务地址，建议使用专用库和受保护的内部网络。已用 PostgreSQL 16 加 pgvector、Neo4j 5.26 Community 做隔离联调。接口参考 [pgvector](https://github.com/pgvector/pgvector) 和 [Neo4j Query API](https://neo4j.com/docs/query-api/current/query/)。

## Java 计算与统计口径

时序分析由 bi-domain 的 SeriesAnalytics 和 PermutationTest 在现有 BI 后端内完成。接口只接受固定的指标、过滤条件和周期参数。REST 和 MCP 使用同一条受权查询路径。单个后端进程最多允许 4 个并发时序请求，超出时返回 429。计算在 JVM 内共享 CPU 和内存，数据长度、回测窗口与抽样次数均有上限。没有任意脚本入口。

旧环境升级时，从 Compose 覆盖文件中移除 bi-compute 服务、对应依赖、BI_ANALYSIS_SOCKET 和 analysis_ipc 挂载，不再加载旧的 docker-compose.intelligence.yml。原有对话模型、向量模型、Neo4j 和认证设置继续保留。新版后端和 MCP 均通过验收后再停用旧计算容器。

- 输入只允许单个可查询指标。沿用分析的维度筛选，按所选最近 8 至 180 个完整日、周、月独立查询，忽略行列、排行和指标值条件。序列缺期、空值或数据不足会提示调整，不自动补零。
- 每次预测 1 至 12 期。在末值、线性趋势和季节重复之间用滚动单步回测选择平均绝对误差最低的方法。季节周期依次为 7 日、52 周、12 月，训练段不足两个完整周期时不参与季节模型选择。误差参考带来自回测绝对误差第 90 百分位，按预测期数的平方根放大，不能解释为校准过的概率区间。
- 异常点使用历史中位数、MAD 和 3.5 阈值。样本充足时比较季节残差与近期水平偏差，使用历史误差更小的基准。异常信号需要业务核实。指标告警的「异常波动」条件使用同一算法，见[订阅与告警](subscriptions-alerts.md)。
- 将序列分为前后两段，对均值差做双侧置换检验。组合不超过 5000 个时枚举，否则使用固定种子抽取 4095 次并做加一修正。检验假设样本可交换，趋势、节假日或自相关可能破坏这一假设。结果只用于探索，不能证明因果。

## 外部助手接入

使用 [MCP Streamable HTTP](https://modelcontextprotocol.io/specification/2025-06-18/basic/transports)，协议版本 2025-06-18。独立环境端点为 /api/v1/mcp，经过 StaffOS 网关时为 /api/bi/api/v1/mcp。采用无状态 JSON 响应，支持 initialize、ping、tools/list 和 tools/call。通知返回 202，未建立持久推送流。使用本人有效的 Bearer 令牌，网关还需允许该认证方式。禁止在客户端配置中写入管理员密码。远程访问使用 HTTPS。

| 工具 | 输入与结果 |
|---|---|
| metric_catalog | 可选 q，返回可查询指标或检索结果 |
| metric_graph | metric，返回最多两层关系 |
| semantic_resolve | terms 为 1 至 5 个业务词，逐个返回 resolved、ambiguous 或 not_found，附口径、可用维度和使用说明。查数前先用它确认含义 |
| semantic_query | query 为 sq/1 对象，metrics 使用 1 至 10 个目录标识，返回授权预览、列和行数 |
| series_insights | metric、grain、history、horizon，由内置 Java 引擎执行 |
| plan_attribution | question 为明确的异动归因问题，返回会话和待确认计划标识 |
| attribution_result | sessionId、planId。用户在原工作台确认后，可读取本人审查通过的结论。权限或语义版本变化需重新分析 |

~~~json
{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"semantic_query","arguments":{"query":{"version":"sq/1","metrics":["gmv"],"dimensions":["area"],"time":{"range":"last_week"}}}}}
~~~

## 回归

在 backend 执行 Maven verify，在 bi-web 执行 npm run check 和 npm run build。SeriesAnalyticsTest 覆盖趋势、季节性、极值、置换与边界，PhaseThreeApiTest 验证接口和授权。e2e 默认套件覆盖预测明细和键盘时间轴。验证真实检索服务时使用专用隔离环境，开启演示数据，设置 E2E_REUSE_SERVER=1、E2E_BASE_URL、E2E_BI_GRAPH=1 和 E2E_CUCUMBER_TAGS=@phase-three，执行 npm run e2e。
