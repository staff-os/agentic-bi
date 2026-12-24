# SQL Server、ClickHouse 与 Oracle 直连

数据管理员在「企业 → 数据源 → 新建数据源」选择 SQL Server、ClickHouse 或 Oracle，填写连接信息，测试通过后保存。同步、预览、建模、问数、看板和 SQL 查询与 MySQL、PostgreSQL 相同，每次都查询原库。SQL Server 和 ClickHouse 的驱动随后端发布，不需要修改部署配置或重启。Oracle 的驱动须由部署方安装，见下文。

Hive、MaxCompute 和 REST API 仍以[外部快照](phase-four.md)导入。

## 连接要求

| 项目 | SQL Server | ClickHouse | Oracle |
|---|---|---|---|
| 版本 | 2016 及以上 | 23.8 及以上 | 12.2 及以上 |
| 默认端口 | 1433 | 8123（HTTP），启用 SSL 时通常为 8443 | 1521 |
| 数据库 | 数据库名 | 数据库名 | 服务名，不支持 SID |
| Schema | 默认 `dbo` | 无，直接使用数据库 | 默认与账号同名 |
| SSL 默认值 | 必须使用 | 不使用 | 优先使用 |
| 只读方式 | 只读账号，平台只发出查询 | 只读账号，并在每次请求附加 `readonly=2` | 只读账号，平台只发出查询 |

「必须使用 SSL」只加密传输，不校验服务器证书，与 MySQL、PostgreSQL 的同名选项含义一致。

创建账号的语句见连接表单右侧的示例。两点容易出错：

- **SQL Server 的默认 Schema**：编译出的 SQL 不带 Schema，由账号的默认 Schema 决定读哪张表。两者不一致时可能读到同名的另一张表，所以测试连接会直接报错，并给出 `ALTER USER … WITH DEFAULT_SCHEMA` 语句。连接池新建连接时也会检查。
- **ClickHouse 的 `readonly=1`**：这种配置不允许客户端修改任何设置，而平台依赖下列设置，因此无法连接。改用 `readonly=2`，或只授予 `SELECT` 权限。

Oracle 的「SSL 模式」对应 Oracle 自带的网络加密（Native Network Encryption），不需要证书，也不使用 TCPS 端口。「优先使用」在服务端支持时加密，「必须使用」在服务端拒绝加密时连接失败。

## 安装 Oracle 驱动

Oracle 驱动有单独的许可条款，平台不附带，由部署方确认条款后自行安装：

1. 从 Oracle 官网或 Maven 中央仓库获取与数据库版本相配、支持 Java 21 的 `ojdbc11.jar`。
2. 放入部署目录的 `integrations/drivers/oracle/`。目录可用 `BI_ENTERPRISE_DRIVERS` 修改，与[外部快照](phase-four.md)使用同一个驱动。
3. 刷新「新建数据源」页面。首次安装不需要重启，更换已经用过的驱动需要重启后端。

没有安装驱动时，类型列表显示「待管理员安装驱动」，不能新建 Oracle 直连。已有 Oracle 外部快照不受影响。驱动在独立的类加载器中运行，不会覆盖平台自身的依赖。多个后端实例须安装相同的驱动。

## Oracle 与其他数据库的差别

- **Schema**：编译出的 SQL 不带 Schema。每个连接建立时执行 `ALTER SESSION SET CURRENT_SCHEMA`，因此账号可以读取其他用户的表，不需要同义词。
- **日期**：Oracle 的 `DATE` 含有时分秒。按时间范围筛选时使用「大于等于开始日、小于结束日的次日」，按天分组时先截去时分秒，最后一天的数据不会漏掉。`DATE` 字段也可以使用按小时的更新时效。
- **空文本**：Oracle 把空文本当作空值，条件 `= ''` 不会匹配任何行，请改用「为空」。
- **列表长度**：`IN` 超过 1000 个值时自动拆成多段。

## ClickHouse 固定设置

以下设置写在连接地址中，用户不能通过连接参数修改。

| 设置 | 原因 |
|---|---|
| `join_use_nulls=1` | 左连接未匹配的行返回空值，而不是 0 或空字符串 |
| `aggregate_functions_null_for_empty=1` | 没有数据时求和为空，与其他数据库一致 |
| `prefer_column_name_to_alias=1` | 别名与列名相同时按列名解析，避免聚合嵌套 |
| `distributed_product_mode=global` | 允许在分布式表上使用子查询，例如期末库存 |
| `readonly=2` | 禁止写入和修改结构 |

## 已知限制

- SQL Server 中与 T-SQL 保留字同名的表和列不能建模，可以先建视图改名。
- ClickHouse 的表名和列名必须是小写。数组、Map 等复合类型会按普通维度推断，不适合分组，建议在建模时移除。
- ClickHouse 没有唯一约束，主键只是排序键，不作为主键展示。关联前仍会检查重复值。
- SQL Server 的自定义 SQL 主表会被放进子查询，因此不能使用 `WITH`，最外层也不能只有 `ORDER BY`。
- Oracle 的表名和列名必须是大写（建表时没有加双引号），且不能是保留字，否则可以先建视图改名。`CLOB` 字段只显示前 4000 个字符，不能用于分组。
- Oracle 的自定义 SQL 不能调用程序包（例如 `DBMS_XMLGEN`、`UTL_HTTP`）和读取外部地址的函数，别名不要加双引号。
- Oracle 的 SQL 查询须使用 Oracle 支持的函数，例如 `EXTRACT`。平台不会把 `DATE_TRUNC`、`YEAR` 等函数改写成 Oracle 的写法。
- 在 SQL Server 和 Oracle 上，字段、维度和指标的标识不能是该数据库的保留字，发布前会提示修改。
- 三种数据库的自定义 SQL 都不能使用表函数，例如 `url()`、`remote()`、`OPENROWSET`，避免绕过已同步表的范围。
- SQL Server 的 SQL 查询使用 `LIMIT` 时须带 `ORDER BY`。
- 不支持 Oracle 的 SID、TNS 别名、钱包和 TCPS。
- 不支持 Windows 集成认证、Entra ID 认证和 SQL Server 命名实例，请填写实例的实际端口。

## 实现

[方言适配](dialect-refactoring.md)统一解析模型中的方言名。查询、计算字段和 SQL 网关分别选择实现。

| 位置 | 职责 |
|---|---|
| [JdbcAdapter](../../backend/bi-engine/src/main/java/io/staffos/datasource/jdbc/JdbcAdapter.java) | 按连接协议组合地址、会话和元数据策略 |
| [DriverCatalog](../../backend/bi-engine/src/main/java/io/staffos/datasource/jdbc/DriverCatalog.java) | 按 catalog 或 schema 同步标准 JDBC 元数据，复核当前连接的表结构与键 |
| [VendorDrivers](../../backend/bi-engine/src/main/java/io/staffos/datasource/jdbc/VendorDrivers.java) | 从部署目录加载厂商驱动，直连和外部快照共用 |
| [JdbcUrls](../../backend/bi-engine/src/main/java/io/staffos/datasource/jdbc/JdbcUrls.java) | 连接地址和连接参数白名单 |
| [SessionCheck](../../backend/bi-engine/src/main/java/io/staffos/datasource/jdbc/SessionCheck.java) | 核对或指定默认 Schema，验证账号可以查询 |
| [SystemCatalog](../../backend/bi-engine/src/main/java/io/staffos/datasource/jdbc/SystemCatalog.java) | 从系统表读取表、字段和注释，复核关联键并统一结果列类型 |
| [DataSourceType](../../backend/bi-engine/src/main/java/io/staffos/datasource/DataSourceType.java) | 建模时选择 SQL 方言，保留独立的连接协议 |
| [DialectId](../../backend/bi-engine/src/main/java/io/staffos/dialect/DialectId.java) | 方言的存储名称与别名 |
| [Dialect](../../backend/bi-engine/src/main/java/io/staffos/query/compile/Dialect.java) | 语义查询的方言差异。SQL Server 的整数求和先转为 `DECIMAL(38, 10)`，避免溢出 |
| [CalcRenderer](../../backend/bi-domain/src/main/java/io/staffos/modeling/CalcRenderer.java) | 计算字段的方言差异 |
| [GatewayDialects](../../backend/bi-engine/src/main/java/io/staffos/query/gateway/GatewayDialects.java) | 用户 SQL 校验后的写出方式，按目标库转义文本 |

## 验证

- `JdbcAdapterTest` 覆盖 MySQL 兼容协议、文件源、默认 Schema、截断、同名表、复合键、跨 Schema 外键和结构变化。
- `RealDatabaseTest` 用 MySQL 和 PostgreSQL 核对元数据同步、预览及实时主键。
- 单元测试覆盖三种方言的编译快照、计算字段、连接地址和网关写法。
- `ClickHouseDriverTest` 用真实驱动连接本地替身，核对设置、参数转义、行数上限和报错分类。替身不执行 SQL。
- `DirectSourcesTest` 使用真实的 SQL Server 2022 和 ClickHouse 24.8 容器，需要 Docker，由 CI 的 `verify -Pci` 运行。
- `VendorDriversTest` 在测试中编译一个替身驱动并打成 jar，核对安装前后的可用状态、连接地址、加密选项、Schema 设置和报错分类。替身不执行 SQL。
- **Oracle 尚未在真实数据库上验证。** 编译出的 SQL、系统表查询和报错代码按 Oracle 文档编写，仓库不能附带驱动，CI 也不运行。上线前请准备一个空的测试账号，设置 `BI_ORACLE_TEST_DRIVERS`、`BI_ORACLE_TEST_HOST`、`BI_ORACLE_TEST_PORT`、`BI_ORACLE_TEST_SERVICE`、`BI_ORACLE_TEST_USER` 和 `BI_ORACLE_TEST_PASSWORD`，运行 `mvn test -pl bi-engine -am -Dtest=OracleLiveTest -Dsurefire.failIfNoSpecifiedTests=false`。测试会删除并重建该账号下的 `BI_CHECK_ORDERS` 表。
