# 多数据库方言适配

P0～P4 覆盖 SQL 生成和 JDBC 连接、会话、元数据读取。现有直连行为见[直连说明](direct-sources.md)。外部快照驱动、平台元数据库和前端类型选择器保持独立。

## 兼容性

- 已有规范名和显式 H2 结构校验保持不变。三条 SQL 路径均接受大小写不同的名称、postgresql 和 doris。未知名称会在生成 SQL 前被拒绝，升级前应只读核对部署环境中的历史方言配置。
- Dialect 保留枚举入口，内部委托 QueryDialect。CalcRenderer 替换原包内 CalcDialect。GatewayDialects 在 Calcite 写出前应用 GatewayWriter 的额外校验。计算字段和网关共用 SqlText 的反斜杠与 Unicode 转义。
- SqlDatasetInspector 只解析一次，先核对已同步表，再把同一棵语法树交给 DatasetSqlRules。结果列复用目录策略的类型转换，参数白名单和权限检查保持不变。
- CompilerSnapshotTest 覆盖七种方言。重构时补充的 MySQL 快照由重构前的编译器生成，其余方言保留原始基线。Oracle 在重构后按同一结构加入。

## 先区分三个问题

数据源类型说明用户选了什么，协议决定如何连接，SQL 方言决定如何生成语句。下表的映射由 DataSourceType.dialectId 定义，SpecCompiler.dialect 只取存储名称，DialectContractTest 覆盖全部可直连来源和文件源。

| 数据源类型 | 连接协议 | 已发布模型中的方言名 |
| --- | --- | --- |
| MYSQL | MYSQL | mysql |
| STARROCKS、DORIS | MYSQL | starrocks |
| POSTGRESQL | POSTGRESQL | postgres |
| SQLSERVER | SQLSERVER | sqlserver |
| ORACLE | ORACLE | oracle |
| CLICKHOUSE | CLICKHOUSE | clickhouse |
| H2 | H2 | h2 |
| FILE | NONE | h2 |

例如 Doris 可以复用 MySQL 的连接方式，但计算字段除法要用 StarRocks 的 DOUBLE，不能套用 MySQL 5.7 的 DECIMAL。文件源可以用 H2 编译，但不能因此开放 H2 直连。未开放直连的类型不能因为协议同为 NONE 而获得文件源的能力。

## 实现入口

| 位置 | 职责 |
| --- | --- |
| [DialectId](../../backend/bi-engine/src/main/java/io/staffos/dialect/DialectId.java) | 唯一的方言名解析入口，维护稳定存储名与别名 |
| [QueryDialect](../../backend/bi-engine/src/main/java/io/staffos/query/compile/dialect/QueryDialect.java) | 查询编译方言抽象基类，定义分桶、日期参数、聚合扩宽、排序和分页的默认实现；各数据库方言（`H2QueryDialect`、`PostgresQueryDialect`、`StarRocksQueryDialect`、`MySqlQueryDialect`、`SqlServerQueryDialect`、`OracleQueryDialect`、`ClickHouseQueryDialect`）在同包下以独立类继承扩展 |
| [CalcRenderer](../../backend/bi-domain/src/main/java/io/staffos/modeling/CalcRenderer.java) | 类型转换、计算函数、拼接参数和预览上限。MySQL 与 StarRocks 共用函数实现，除法类型分别配置 |
| [SqlText](../../backend/bi-engine/src/main/java/io/staffos/dialect/SqlText.java) | 必须写入 SQL 的文本常量。保留查询参数绑定，保留 H2 和 PostgreSQL 原生 Calcite 文本写出 |
| [GatewayDialects](../../backend/bi-engine/src/main/java/io/staffos/query/gateway/GatewayDialects.java) | 仅写出已经过网关权限检查的语法树。SQL Server 在写出时额外检查排序 |
| [SqlDatasetInspector](../../backend/bi-engine/src/main/java/io/staffos/datasource/jdbc/SqlDatasetInspector.java) | 自定义 SQL 只解析一次，SQL Server、Oracle 和 ClickHouse 共用表函数和文件读取限制。Oracle 还限制程序包和 URI 函数，SQL Server 另限制 WITH 及子查询排序 |

模块依赖保持 bi-domain → bi-engine。DataSourceType 引用 DialectId，方言标识不依赖数据源模块。每个工厂通过无 default 的枚举 switch 选择无状态实现，新增方言时由编译器指出未处理的分支。

例如 CalcSql 解析参数和检查类型后，调用 `dialect.concatArgument(x.sql(), x.type())`。PostgreSQL 直接传入原值，通用实现把非文本参数转成文本，SQL Server 的布尔条件转换同时保留 NULL。

## 分页按使用场景区分

| SQL Server 使用场景 | 必须保留的行为 |
| --- | --- |
| 平台生成的语义查询 | 无排序时补 ORDER BY (SELECT NULL)，再写 OFFSET / FETCH |
| 用户提交给网关的 SQL | LIMIT 或 FETCH 缺少 ORDER BY 时拒绝，不能自动补排序 |
| 计算字段采样预览 | 不拼 LIMIT，保留执行端行数限制 |

这三处分别由 QueryDialect、GatewayWriter 和预览逻辑负责。避免提供一个需要多个布尔参数的通用 limit 方法。

## JDBC 适配

`JdbcAdapter.of(type)` 按 `DataSourceType.Protocol` 选择无状态的地址生成器、连接选项、会话检查和目录读取策略。连接测试和建池使用同一组规则。驱动参数白名单、SSL 选项和默认 Schema 仍由 DataSourceType 定义，JdbcUrls 统一校验输入。密码不进入 URL。

| 协议 | 建连与会话 | 目录同步与实时键 |
| --- | --- | --- |
| MySQL（含 StarRocks、Doris） | 使用各自端口，保留禁用本地文件、多语句和反序列化的配置 | DriverCatalog 按 catalog 过滤，读取 TABLE_CAT 与 PKTABLE_CAT |
| PostgreSQL | 通过 currentSchema 选择模式，保持只读 | DriverCatalog 按 schema 过滤，读取 TABLE_SCHEM 与 PKTABLE_SCHEM |
| SQL Server | 测试时核对账号默认 Schema，连接池在每个新连接运行初始化检查 | SystemCatalog 核对系统表与注释，再从驱动读取键的顺序 |
| Oracle | 使用部署方驱动，服务名与 Schema 分开校验。测试与建池均设置 CURRENT_SCHEMA | SystemCatalog 按所属模式读取注释与字段，驱动复核主外键 |
| ClickHouse | 保留固定只读设置，测试时查询 currentDatabase() | SystemCatalog 按数据库过滤，展开存储类型包装，不将排序键当作唯一键 |
| H2 和文件源 | H2 只打开已存在的内存库。文件源从平台已有连接池取连接，拒绝直接构造 JDBC 地址 | 共用按 schema 读取的 DriverCatalog |

MetadataReader 负责批量同步入口。标准 JDBC 目录按配置截断表列表，超过 300 张表时不逐表查询主键。KeyMetadata 复核当前连接指向的数据库或模式及字段快照。跨模式外键保留来源列，避免错误关联到当前模式的同名表。结构有变化时返回未知，不能据此自动建模。

新增驱动时，只需在 JdbcAdapter 中组合所需策略。数据源访问仍走 DataSourceService.pool，旧池由 PoolRetirer 延迟关闭。更改连接目标后不复用原密码。

### MySQL 5.7 的表注释

在 MySQL 5.7.41 和 Connector/J 26.10.0 的对照中，默认 JDBC 元数据返回的表注释为空，字段注释正常。直接查询系统表可以读到表注释。基线和 P4 在相同设置下结果一致。P4 保留原有驱动默认值和连接参数白名单。

## 迁移范围

- P0 在旧实现上补齐 MySQL 快照和类型映射测试，未修改原有快照。
- P1 统一名称解析和数据源类型映射，保留 Dialect 枚举入口和模型存储名。
- P2 统一别名，移除计算字段和网关的隐式 H2 回退。没有修改数据库结构或重写已发布模型。
- P3 将不同数据库的 SQL 生成、文本转义及自定义 SQL 检查分开维护。
- P4 按连接协议组合 JDBC 行为，统一同步、键复核及自定义 SQL 结果类型的目录选择。

## 回归清单

- 查询和计算字段运行 DialectContractTest、DialectTest、CompilerSnapshotTest、TimestampFieldTest、CalcSqlTest。覆盖周一分桶、日期边界、SQL Server COUNT_BIG 和整数扩宽、ClickHouse 空值和小数计算、PostgreSQL 非文本拼接。
- 网关和自定义 SQL 运行 GatewayDialectsTest、SqlGatewayTest、SqlDatasetInspectorTest。覆盖中文、引号、末尾反斜杠、缺排序分页、WITH、表函数、文件函数及越权表列。通用权限检查必须先于写出，适配器不得跳过。
- 直连运行 JdbcAdapterTest、JdbcUrlsTest、VendorDriversTest、ConnectionTesterTest、ClickHouseDriverTest、SystemCatalogTest、DataSourceServiceTest、ConnectionPoolsTest、PreviewMasksTest、DataSourceApiTest 和数据源 E2E。保留 SQL Server 默认 Schema 校验及 ClickHouse 固定只读设置，不改变 DataSourceService.pool 和 PoolRetirer 的职责。
- 涉及语义发布时补 DatasetApiTest、OperationsTest 和 @operations。CI 使用 Docker 执行 verify -Pci 中的 RealDatabaseTest、DirectSourcesTest、PostgresIntegrationTest 和 PostgresLearningTest。若 Docker 不可用，测试会跳过，需单独核对跳过项。

新增数据库时，先判断能否复用现有协议和方言。兼容库只增加类型映射与契约测试；语法有差异时才增加对应实现。验收重点是新增数据库无需修改 SemanticCompiler、CalcSql、SqlGateway 的通用流程。
