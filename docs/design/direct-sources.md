# SQL Server 与 ClickHouse 直连

数据管理员在「企业 → 数据源 → 新建数据源」选择 SQL Server 或 ClickHouse，填写连接信息，测试通过后保存。同步、预览、建模、问数、看板和 SQL 查询与 MySQL、PostgreSQL 相同，每次都查询原库。驱动随后端发布，不需要修改部署配置或重启。

Oracle、Hive、MaxCompute 和 REST API 仍以[外部快照](phase-four.md)导入。

## 连接要求

| 项目 | SQL Server | ClickHouse |
|---|---|---|
| 版本 | 2016 及以上 | 23.8 及以上 |
| 默认端口 | 1433 | 8123（HTTP），启用 SSL 时通常为 8443 |
| Schema | 默认 `dbo` | 无，直接使用数据库 |
| SSL 默认值 | 必须使用 | 不使用 |
| 只读方式 | 只读账号，平台只发出查询 | 只读账号，并在每次请求附加 `readonly=2` |

「必须使用 SSL」只加密传输，不校验服务器证书，与 MySQL、PostgreSQL 的同名选项含义一致。

创建账号的语句见连接表单右侧的示例。两点容易出错：

- **SQL Server 的默认 Schema**：编译出的 SQL 不带 Schema，由账号的默认 Schema 决定读哪张表。两者不一致时可能读到同名的另一张表，所以测试连接会直接报错，并给出 `ALTER USER … WITH DEFAULT_SCHEMA` 语句。连接池新建连接时也会检查。
- **ClickHouse 的 `readonly=1`**：这种配置不允许客户端修改任何设置，而平台依赖下列设置，因此无法连接。改用 `readonly=2`，或只授予 `SELECT` 权限。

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
- 两种数据库的自定义 SQL 都不能使用表函数，例如 `url()`、`remote()`、`OPENROWSET`，避免绕过已同步表的范围。
- SQL Server 的 SQL 查询使用 `LIMIT` 时须带 `ORDER BY`。
- 不支持 Windows 集成认证、Entra ID 认证和 SQL Server 命名实例，请填写实例的实际端口。

## 实现

[方言适配](dialect-refactoring.md)统一解析模型中的方言名。查询、计算字段和 SQL 网关分别选择实现。

| 位置 | 职责 |
|---|---|
| [JdbcAdapter](../../backend/bi-engine/src/main/java/io/staffos/datasource/jdbc/JdbcAdapter.java) | 按连接协议组合地址、会话和元数据策略 |
| [DriverCatalog](../../backend/bi-engine/src/main/java/io/staffos/datasource/jdbc/DriverCatalog.java) | 按 catalog 或 schema 同步标准 JDBC 元数据，复核当前连接的表结构与键 |
| [JdbcUrls](../../backend/bi-engine/src/main/java/io/staffos/datasource/jdbc/JdbcUrls.java) | 连接地址和连接参数白名单 |
| [SessionCheck](../../backend/bi-engine/src/main/java/io/staffos/datasource/jdbc/SessionCheck.java) | 核对默认 Schema，验证账号可以查询 |
| [SystemCatalog](../../backend/bi-engine/src/main/java/io/staffos/datasource/jdbc/SystemCatalog.java) | 读取 SQL Server 和 ClickHouse 系统表、字段和注释，复核关联键，统一结果列类型 |
| [DataSourceType](../../backend/bi-engine/src/main/java/io/staffos/datasource/DataSourceType.java) | 建模时选择 SQL 方言，保留独立的连接协议 |
| [DialectId](../../backend/bi-engine/src/main/java/io/staffos/dialect/DialectId.java) | 方言的存储名称与别名 |
| [Dialect](../../backend/bi-engine/src/main/java/io/staffos/query/compile/Dialect.java) | 语义查询的方言差异。SQL Server 的整数求和先转为 `DECIMAL(38, 10)`，避免溢出 |
| [CalcRenderer](../../backend/bi-domain/src/main/java/io/staffos/modeling/CalcRenderer.java) | 计算字段的方言差异 |
| [GatewayDialects](../../backend/bi-engine/src/main/java/io/staffos/query/gateway/GatewayDialects.java) | 用户 SQL 校验后的写出方式，按目标库转义文本 |

## 验证

- `JdbcAdapterTest` 覆盖 MySQL 兼容协议、文件源、默认 Schema、截断、同名表、复合键、跨 Schema 外键和结构变化。
- `RealDatabaseTest` 用 MySQL 和 PostgreSQL 核对元数据同步、预览及实时主键。
- 单元测试覆盖两种方言的编译快照、计算字段、连接地址和网关写法。
- `ClickHouseDriverTest` 用真实驱动连接本地替身，核对设置、参数转义、行数上限和报错分类。替身不执行 SQL。
- `DirectSourcesTest` 使用真实的 SQL Server 2022 和 ClickHouse 24.8 容器，需要 Docker，由 CI 的 `verify -Pci` 运行。
