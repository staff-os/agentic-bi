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
      - tenant: "t1"
        key: shop_inventory
        name: 门店库存
        type: API
        url: https://inventory.example.com/bi/stocks
        password: "${INVENTORY_TOKEN}"
      - tenant: "t1"
        key: hive_orders
        name: Hive 订单
        type: HIVE
        url: jdbc:hive2://hive.example.com:10000/default
        username: bi_reader
        password: "${HIVE_PASSWORD}"
        query: SELECT day_id, amount FROM orders LIMIT 1000
    routes:
      - tenant: "t1"
        recipient: sam
        channel: WECOM
        url: "${WECOM_HOOK}"
        include-details: false
~~~

按需保留条目。上例的占位符由 Spring 读取，使用部署环境的密钥管理或 Compose 覆盖文件将对应变量传入 bi-api 容器。不要把驱动、访问令牌或机器人地址提交到仓库。

| type | 连接方式 | integrations/drivers 下的目录 |
|---|---|---|
| CLICKHOUSE | HTTPS POST，使用 X-ClickHouse-User 和 X-ClickHouse-Key，查询由服务追加 FORMAT JSON | 无需驱动 |
| API | HTTPS GET，可选 password 作为 Bearer 令牌，返回对象数组或含 data 数组的对象 | 无需驱动 |
| HIVE | jdbc:hive2://，HiveServer2 | hive/ |
| MAXCOMPUTE | jdbc:odps:，项目和端点按驱动要求写入 URL | maxcompute/ |
| SQLSERVER | jdbc:sqlserver:// | sqlserver/ |
| ORACLE | jdbc:oracle:thin: | oracle/ |

JDBC 驱动和依赖由管理员按授权自行提供，放在各自目录第一层。每个目录使用独立类加载器，避免厂商包互相覆盖。可参考 [HiveServer2](https://hive.apache.org/docs/latest/user/hiveserver2-clients/)、[MaxCompute JDBC](https://www.alibabacloud.com/help/en/maxcompute/usage-notes-2) 和 [SQL Server JDBC](https://learn.microsoft.com/en-us/sql/connect/jdbc/building-the-connection-url)。配置驱动连接与读取超时。查询仅接受部署配置中以 SELECT 开头且不含分号的一条语句，必须使用数据库端限定权限的只读账号。HTTP 禁止跳转，仅回环 127.0.0.1 可以使用明文测试。

1. 在「企业 → 数据源 → 新建数据源」选择已配置的类型，点击条目导入。未绑定的来源不可点击。浏览器只获取当前租户的标识与名称，不接收连接地址、密钥或 SQL。
2. 在详情页预览 uploaded_data 并建模。外部快照复用文件快照存储、字段敏感度识别和数据权限，connector 标明实际来源。取数使用最近一次成功导入的数据，不在每次问数时访问外部服务。
3. 通过「刷新外部快照」手动覆盖。快照标识在实例内唯一，设定后保持稳定。版本过期、类型或列结构变化、读取失败时保留原快照。外部快照不接受普通文件覆盖或本地目录定时刷新。
4. 一次导入上限为 1 万行、100 列、含表头 25 万个单元格，单值最多 4096 个字符。HTTP 响应和 JDBC 数据值总量分别限制为 5 MiB，最多两个并发拉取。空结果和嵌套对象会被拒绝。首版只取一次响应，不自动翻页或增量合并。

## 企业消息

订阅看板和指标告警均可选择 WECOM（企业微信）、DINGTALK（钉钉）、FEISHU（飞书）、WEBHOOK。每个租户、用户标识及渠道绑定一条地址。仅当所有收件人均绑定了渠道时可勾选。变更收件人后应取消不再适用的渠道。服务器会重新校验绑定。

默认只发通用提醒，建议同时选择消息中心。仅当接收端所有成员都有权查看该收件人的数据时，才能开启 include-details，此时按收件人权限生成摘要，机器人长消息会截断。地址由服务端读取，不允许用户在表单内填写。群机器人的成员管理由外部平台负责，未实现签名型机器人协议。通用 Webhook 接收 JSON，包含 id、title、body，开启详情后另含 recipient。

消息进入 report_outbox，独立于 SMTP 启用。机器人需返回 HTTP 成功状态和业务成功码，通用 Webhook 以 HTTP 2xx 为成功，消费端可按 id 去重。失败后按 1、2、4 分钟退避，累计 4 次失败后可以在运行记录手动重试。外部系统可能已处理超时请求，投递不保证严格一次。经营周报沿用原邮件流程。

## 部门与审批

- 管理员进入「企业 → 数据权限 → 用户与用户组」，建组时选择上级部门。支持批量粘贴用户标识、复制其他部门的直接属性和密级。复制不包含成员，也不会跟随原组变更。
- 本地组构成部门树。子组成员继承祖先组的属性、最高密级、规则目标与豁免范围。移动部门前核对影响，不能把部门放在其下级或直接删除有下级的部门。用户组名称和标识用于租户内申请目录，避免在名称中填写保密内容。
- 用户从「消息 → 申请部门权限」选择部门和理由。管理员在「用户与用户组 → 部门权限审批」通过或驳回。本人不能自审。待审申请不能重复提交。审批前目标组版本发生变化时需驳回后重新申请。审批通过后写入成员关系，权限预览与后续查询同步生效。管理员仍可直接授权，未接入外部组织通讯录。
- 对数据集行规则使用「复用」时只保留条件。重新填写规则名并指定授权对象、保存后生效。

## 手机端

宽度不超过 760 像素时，用左上角打开工作区导航。小屏点击「研报视图」查看分析摘要、明细和口径，通过「返回对话」继续提问。看板阅读页按单列排列，横向滑动组件目录并点击标题定位。复杂拖拽排版建议使用桌面端。

## 验证

后端执行 Maven verify，关注 PhaseFourApiTest、EnterpriseTest、PermissionApiTest、OperationsTest。前端执行 npm run check 和 npm run build。浏览器回归选择 @phase-four，使用本地隔离元库，在浅色与深色下检查对话、研报、组件定位和跨用户审批。企业推送只使用本地测试接收器，不向真实群发消息。
