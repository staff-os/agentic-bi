# 第四阶段使用说明

## 接入外部快照

在部署目录新建 integrations/enterprise.yml，使用只读账号或专用令牌。Compose 将 integrations 只读挂到 /app/integrations，配置和驱动均由部署人员维护。直接启动 JAR 时可设置 SPRING_CONFIG_IMPORT 指向配置文件，BI_ENTERPRISE_DRIVERS 指向驱动根目录。修改后重启后端。所有条目都要填实际租户标识，不能用演示租户替代正式租户。未配置时原有功能照常可用。

~~~yaml
bi:
  enterprise:
    sources:
      - tenant: "t1"
        key: region_sales
        name: 各区销售
        type: CLICKHOUSE
        url: https://warehouse.example.com:8443/
        username: bi_reader
        password: "${WAREHOUSE_PASSWORD}"
        query: SELECT city, amount FROM bi.region_orders LIMIT 1000
        refresh: PT1H
      - tenant: "t1"
        key: shop_inventory
        name: 门店库存
        type: API
        url: https://inventory.example.com/bi/stocks
        password: "${INVENTORY_TOKEN}"
        paging:
          mode: PAGE
          size-param: size
          size: 1000
      - tenant: "t1"
        key: hive_orders
        name: Hive 订单
        type: HIVE
        url: jdbc:hive2://hive.example.com:10000/default
        username: bi_reader
        password: "${HIVE_PASSWORD}"
        query: SELECT day_id, amount FROM orders LIMIT 1000
    public-url: https://bi.example.com/
    routes:
      - tenant: "t1"
        recipient: sam
        channel: WECOM
        url: "${WECOM_HOOK}"
        include-details: false
~~~

ClickHouse 和 SQL Server 也可以在界面上[直接连接](direct-sources.md)，实时查询且不受快照行数限制。只有平台不能直接访问数据库，或只想开放一条固定查询的结果时，才需要在这里配置快照。

按需保留条目。上例的占位符由 Spring 读取，使用部署环境的密钥管理或 Compose 覆盖文件将对应变量传入 bi-api 容器。不要把驱动、访问令牌或机器人地址提交到仓库。

| type | 连接方式 | integrations/drivers 下的目录 |
|---|---|---|
| CLICKHOUSE | HTTPS POST，使用 X-ClickHouse-User 和 X-ClickHouse-Key，查询由服务追加 FORMAT JSON | 无需驱动 |
| API | HTTPS GET，可选 password 作为 Bearer 令牌，返回对象数组或含 data 数组的对象 | 无需驱动 |
| HIVE | jdbc:hive2://，HiveServer2 | hive/ |
| MAXCOMPUTE | jdbc:odps:，项目和端点按驱动要求写入 URL | maxcompute/ |
| SQLSERVER | jdbc:sqlserver:// | sqlserver/ |
| ORACLE | jdbc:oracle:thin: | oracle/ |

JDBC 驱动和依赖由管理员按授权自行提供，放在各自目录第一层。每个目录使用独立类加载器，避免厂商包互相覆盖。`oracle/` 中的驱动同时用于 [Oracle 直连](direct-sources.md#安装-oracle-驱动)。可参考 [HiveServer2](https://hive.apache.org/docs/latest/user/hiveserver2-clients/)、[MaxCompute JDBC](https://www.alibabacloud.com/help/en/maxcompute/usage-notes-2) 和 [SQL Server JDBC](https://learn.microsoft.com/en-us/sql/connect/jdbc/building-the-connection-url)。配置驱动连接与读取超时。查询仅接受部署配置中以 SELECT 开头且不含分号的一条语句，必须使用数据库端限定权限的只读账号。HTTP 禁止跳转，仅回环 127.0.0.1 可以使用明文测试。

1. 在「企业 → 数据源 → 新建数据源」选择已配置的类型，点击条目导入。ClickHouse、SQL Server 和已安装驱动的 Oracle 先打开连接表单，配置过快照时点「改为导入快照」。其他未绑定的来源不可点击。浏览器只获取当前租户的标识与名称，不接收连接地址、密钥或 SQL。
2. 在详情页预览 uploaded_data 并建模。外部快照复用文件快照存储、字段敏感度识别和数据权限，connector 标明实际来源。取数使用最近一次成功导入的数据，不在每次问数时访问外部服务。
3. 通过「刷新外部快照」手动覆盖。快照标识在实例内唯一，设定后保持稳定。版本过期、类型或列结构变化、读取失败时保留原快照。外部快照不接受普通文件覆盖或本地目录定时刷新。需要自动更新时设置 refresh，见下文。
4. 整体替换的快照一次导入上限为 1 万行、100 列、含表头 25 万个单元格，单值最多 4096 个字符。HTTP 响应和 JDBC 数据值总量分别限制为 5 MiB，最多两个并发拉取。空结果和嵌套对象会被拒绝。

### 接口分页

API 类型默认只取一次响应。接口分页返回数据时为来源设置 paging：

| 设置 | 说明 |
|---|---|
| mode | PAGE 按页码，CURSOR 按游标 |
| param | 页码或游标的参数名，默认 page 和 cursor |
| start | 第一页的页码，默认 1。只用于 PAGE |
| size-param、size | 每页条数的参数名和数值，需同时设置。不设置时使用接口的默认条数 |
| next | 下一页游标在响应中的位置，例如 paging.next。CURSOR 必填，值为空或不存在时表示读完 |
| total | 总条数在响应中的位置，例如 paging.total。设置后取够即停，取得的数据较少时报错 |

- 按页码读取且没有设置 total 时，读到空页才停止。不满一页不算读完，因为接口可能限制了每页条数。
- 各页合计仍受上面的行数、单元格和 5 MiB 限制，另外最多 200 页、2 分钟。超出时整次刷新失败，不会保存部分数据。
- 任何一页失败，或相邻两页内容相同、游标没有变化，原快照都保持不变。
- 游标只作为参数值发送，不会访问响应中给出的地址。
- 读取期间来源仍在增删数据时可能重复或遗漏，请让接口按稳定的字段排序。

### 增量合并

数据较多或变化较少时，为来源设置 merge，刷新时只取变化的行并按主键合并。

~~~yaml
      - tenant: "t1"
        key: warehouse_orders
        name: 仓库订单
        type: SQLSERVER
        url: jdbc:sqlserver://warehouse.example.com:1433;databaseName=bi
        username: bi_reader
        password: "${WAREHOUSE_PASSWORD}"
        query: SELECT order_id, amount, updated_at FROM orders
        refresh: PT30M
        merge:
          key: order_id
          updated: updated_at
          query: SELECT order_id, amount, updated_at FROM orders WHERE updated_at >= '{since}'
~~~

| 设置 | 说明 |
|---|---|
| key | 主键列，多列用逗号分隔。合起来必须唯一且不为空 |
| updated | 更新时间列，需识别为日期或时间 |
| query | 数据库类来源只取变化数据的 SELECT，起始时间写作 {since}，格式为 2026-12-14 08:00:00 |
| param | API 接收起始时间的参数名，值的格式为 2026-12-14T08:00:00 |
| overlap | 多取的回看时长，默认 PT1H。来源有延迟提交时请加长 |
| full | 全量核对的周期，默认 P7D |

- **起点**：已有数据中最新的更新时间减去 overlap，沿用来源自己的时区。晚于当前时间一天以上的值视为占位，不作为起点。
- **合并**：主键相同则更新，更新时间更早的旧版本不覆盖已有数据，新主键追加。没有变化时不产生新版本。
- **全量核对**：增量看不到来源中删除的行，也看不到没有更新时间的修改。首次导入、超过 full 周期或点击「全量核对」时，用普通查询取全部数据替换，并在详情中显示修正了多少行。经常出现修正时，请缩短 full 或检查更新时间列。
- **上限**：合并后的数据最多 10 万行、100 列、含表头 250 万个单元格，单次读取总量 50 MiB。API 每次响应仍限 5 MiB，全量数据较多时需设置分页。超出时刷新失败，不会丢弃旧数据。
- **失败**：主键为空或重复、列结构变化时整次失败，保留原快照。
- **存储**：数据行按 2000 行分块保存在 file_source_part，只重写有变化的块。每个节点最多在内存中保留 8 份、合计 500 万个单元格的文件表。

已导入的快照加上 merge 后，下一次刷新会先取全量。去掉 merge 后，下一次刷新恢复为整体替换，并重新受 1 万行限制。旧版本不识别分块保存的数据，回退版本前请先去掉 merge 并成功刷新一次，否则该快照会显示为空表。

### 定时刷新

为来源设置 refresh 即可开启，值为 ISO-8601 时长，例如 PT30M、PT6H 或 P1D。留空或为 0 时只能手动刷新，升级后现有配置的行为不变，负值会阻止服务启动。后台默认每分钟检查一次到期的来源，间隔由 BI_SNAPSHOT_REFRESH_TICK 指定，周期短于该间隔时按检查间隔执行。请按来源的更新频率和承载能力设置周期。

- **范围**：只刷新该租户已经导入的快照，不会自动创建数据源。周期从最近一次刷新算起，手动刷新也会重新计时。升级前导入的快照从最后更新时间算起。
- **多实例**：任务锁保证同一时刻只有一个实例执行，来源逐个拉取，并与手动刷新共用每个实例两个并发的上限。并发已满或快照刚被他人更新时，本轮跳过，下一轮重新判断。
- **身份**：以来源配置中的租户和固定的系统身份 snapshot-refresh 执行。该身份没有角色和数据权限，写入前仍会校验租户与版本。每次执行都会记入数据源的操作记录。
- **成功**：内容有变化时推进查询缓存版本，并立即重新探测依赖它的已发布数据集的最新日期。内容相同时只更新刷新时间，已有缓存继续有效。
- **失败**：原快照和版本不变，下一次到期时再试。数据源详情显示最近一次刷新的时间、方式、结果和连续失败次数。
- **通知**：定时刷新失败时，向该租户的数据管理员发送消息中心通知。租户没有数据管理员时改为通知平台管理员。连续失败只通知一次，恢复后再次失败会重新通知。手动刷新失败直接提示操作人，不发通知。

详情、通知和刷新任务的日志只包含固定的原因分类，不包含地址、密钥、SQL、列名或外部服务返回的内容：

| 原因 | 处理方式 |
|---|---|
| 部署配置缺失、重复、无效，或来源类型与原快照不同 | 核对 enterprise.yml。更换来源类型需使用新的标识重新导入 |
| 无法读取外部数据 | 检查网络、驱动、账号授权和来源服务状态。HTTP 响应超过 5 MiB 也归为此类 |
| 返回的数据为空、格式不符或超过快照上限 | 检查接口返回内容或缩小查询范围 |
| 列名、顺序或数据类型与原快照不一致 | 恢复原有列结构，或使用新的标识导入并重新建模 |
| 平台保存快照时出错 | 查看服务日志中的错误类型和元数据库状态 |

## 企业消息

订阅看板、指标告警和经营周报均可选择 WECOM（企业微信）、DINGTALK（钉钉）、FEISHU（飞书）、WEBHOOK。每个租户、用户标识及渠道绑定一条地址。仅当所有收件人均绑定了渠道时可勾选。变更收件人后应取消不再适用的渠道。服务器会重新校验绑定。

默认只发通用提醒，建议同时选择消息中心。仅当接收端所有成员都有权查看该收件人的数据时，才能开启 include-details，此时按收件人权限生成摘要，机器人长消息会截断。地址由服务端读取，不允许用户在表单内填写。群机器人的成员管理由外部平台负责，未实现签名型机器人协议。通用 Webhook 接收 JSON，包含 id、title、body，开启详情后另含 recipient，经营周报另含 link。

经营周报需要先设置 public-url，即用户在浏览器中打开智析 BI 的完整地址，平台部署时包含挂载路径，例如 https://portal.example.com/apps/bi/。地址须为 http 或 https，不含账号、参数和锚点，格式错误会阻止服务启动。未设置时周报只能发邮件，看板订阅和告警不受影响。周报默认按每位接收人自己的权限生成，也可以按创建者的权限生成同一份。开启 include-details 后，机器人所在群的成员都能看到结论摘要。平台只能识别绑定了多个用户的机器人，并在按收件人生成时只发提醒，无法得知群里还有哪些人。规则见[周报投递渠道](report-operations.md#投递渠道)。

消息进入 report_outbox，独立于 SMTP 启用。机器人需返回 HTTP 成功状态和业务成功码，通用 Webhook 以 HTTP 2xx 为成功，消费端可按 id 去重。失败后按 1、2、4 分钟退避，累计 4 次失败后可以在运行记录手动重试。外部系统可能已处理超时请求，投递不保证严格一次。

## 部门与审批

- 管理员进入「企业 → 数据权限 → 用户与用户组」，建组时选择上级部门。支持批量粘贴用户标识、复制其他部门的直接属性和密级。复制不包含成员，也不会跟随原组变更。
- 本地组构成部门树。子组成员继承祖先组的属性、最高密级、规则目标与豁免范围。移动部门前核对影响，不能把部门放在其下级或直接删除有下级的部门。用户组名称和标识用于租户内申请目录，避免在名称中填写保密内容。
- 用户从「消息 → 申请部门权限」选择部门和理由。管理员在「用户与用户组 → 部门权限审批」通过或驳回。本人不能自审。待审申请不能重复提交。审批前目标组版本发生变化时需驳回后重新申请。审批通过后写入成员关系，权限预览与后续查询同步生效。管理员仍可直接授权，未接入外部组织通讯录。
- 对数据集行规则使用「复用」时只保留条件。重新填写规则名并指定授权对象、保存后生效。

## 手机端

宽度不超过 760 像素时，用左上角打开工作区导航，消息和账户在导航底部。小屏点击「研报视图」查看分析摘要、明细和口径，通过「返回对话」继续提问。看板阅读页按单列排列，横向滑动组件目录并点击标题定位。复杂拖拽排版建议使用桌面端。

## 验证

后端执行 Maven verify，关注 PhaseFourApiTest、SnapshotRefreshApiTest、EnterpriseTest、ReportPushApiTest、PermissionApiTest、OperationsTest。前端执行 npm run check 和 npm run build。浏览器回归选择 @phase-four，使用本地隔离元库，在浅色与深色下检查对话、研报、组件定位和跨用户审批。外部快照场景 @snapshot-refresh 在回环地址启动替身，端口默认 18089，可用 E2E_SNAPSHOT_PORT 修改。周报推送场景 @report-push 的机器人替身默认使用 18090 端口，可用 E2E_PUSH_PORT 修改。企业推送只使用本地测试接收器，不向真实群发消息。
