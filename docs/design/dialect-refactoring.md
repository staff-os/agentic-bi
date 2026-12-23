# 多数据库方言适配

P0～P3 已实现，P4 的 JDBC 连接与元数据策略留待后续。现有直连行为见[直连说明](direct-sources.md)。范围覆盖建模、语义查询、SQL 网关与 JDBC 直连。外部快照驱动、平台元数据库和前端类型选择器保持独立。

## 兼容性

- 已有规范名和显式 H2 结构校验保持不变。三条 SQL 路径均接受大小写不同的名称、postgresql 和 doris。未知名称会在生成 SQL 前被拒绝，升级前应只读核对部署环境中的历史方言配置。
- Dialect 保留枚举入口，内部委托 QueryDialect。CalcRenderer 替换原包内 CalcDialect。GatewayDialects 在 Calcite 写出前应用 GatewayWriter 的额外校验。计算字段和网关共用 SqlText 的反斜杠与 Unicode 转义。
- SqlDatasetInspector 只解析一次，先核对已同步表，再把同一棵语法树交给 DatasetSqlRules。连接、驱动白名单、元数据和权限策略保持原有实现。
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
| [QueryDialect](../../backend/bi-engine/src/main/java/io/staffos/query/compile/QueryDialect.java) | 分桶、日期参数、聚合扩宽、排序和分页。PostgreSQL 和 StarRocks 共用默认实现，数值类型分别配置 |
| [CalcRenderer](../../backend/bi-domain/src/main/java/io/staffos/modeling/CalcRenderer.java) | 类型转换、计算函数、拼接参数和预览上限。MySQL 与 StarRocks 共用函数实现，除法类型分别配置 |
| [SqlText](../../backend/bi-engine/src/main/java/io/staffos/dialect/SqlText.java) | 必须写入 SQL 的文本常量。保留查询参数绑定，保留 H2 和 PostgreSQL 原生 Calcite 文本写出 |
| [GatewayDialects](../../backend/bi-engine/src/main/java/io/staffos/query/gateway/GatewayDialects.java) | 仅写出已经过网关权限检查的语法树。SQL Server 在写出时额外检查排序 |
| [SqlDatasetInspector](../../backend/bi-engine/src/main/java/io/staffos/datasource/jdbc/SqlDatasetInspector.java) | 自定义 SQL 只解析一次，SQL Server 和 ClickHouse 共用表函数和文件读取限制，SQL Server 另限制 WITH 及子查询排序 |

模块依赖保持 bi-domain → bi-engine。DataSourceType 引用 DialectId，方言标识不依赖数据源模块。每个工厂通过无 default 的枚举 switch 选择无状态实现，新增方言时由编译器指出未处理的分支。

例如 CalcSql 解析参数和检查类型后，调用 `dialect.concatArgument(x.sql(), x.type())`。PostgreSQL 直接传入原值，通用实现把非文本参数转成文本，SQL Server 的布尔条件转换同时保留 NULL。

## 分页按使用场景区分

| SQL Server 使用场景 | 必须保留的行为 |
| --- | --- |
| 平台生成的语义查询 | 无排序时补 ORDER BY (SELECT NULL)，再写 OFFSET / FETCH |
| 用户提交给网关的 SQL | LIMIT 或 FETCH 缺少 ORDER BY 时拒绝，不能自动补排序 |
| 计算字段采样预览 | 不拼 LIMIT，保留执行端行数限制 |

这三处分别由 QueryDialect、GatewayWriter 和预览逻辑负责。避免提供一个需要多个布尔参数的通用 limit 方法。

## 迁移与后续范围

- P0 在旧实现上补齐 MySQL 快照和类型映射测试，未修改原有快照。
- P1 统一名称解析和数据源类型映射，保留 Dialect 枚举入口和模型存储名。
- P2 统一别名，移除计算字段和网关的隐式 H2 回退。没有修改数据库结构或重写已发布模型。
- P3 将不同数据库的 SQL 生成、文本转义及自定义 SQL 检查分开维护。
- 后续 P4 再处理 JdbcUrls、SessionCheck、MetadataReader、KeyMetadata 和 SystemCatalog 的连接协议及元数据策略，保留只读设置、参数白名单、Schema 和连接池生命周期。

## 回归清单

- 查询和计算字段运行 DialectContractTest、DialectTest、CompilerSnapshotTest、TimestampFieldTest、CalcSqlTest。覆盖周一分桶、日期边界、SQL Server COUNT_BIG 和整数扩宽、ClickHouse 空值和小数计算、PostgreSQL 非文本拼接。
- 网关和自定义 SQL 运行 GatewayDialectsTest、SqlGatewayTest、SqlDatasetInspectorTest。覆盖中文、引号、末尾反斜杠、缺排序分页、WITH、表函数、文件函数及越权表列。通用权限检查必须先于写出，适配器不得跳过。
- 直连运行 ClickHouseDriverTest、SystemCatalogTest、DataSourceServiceTest、ConnectionPoolsTest、PreviewMasksTest、DataSourceApiTest 和数据源 E2E。保留 SQL Server 默认 Schema 校验及 ClickHouse 固定只读设置，不改变 DataSourceService.pool 和 PoolRetirer 的职责。
- 涉及语义发布时补 DatasetApiTest、OperationsTest 和 @operations。CI 使用 Docker 执行 verify -Pci 中的 RealDatabaseTest、DirectSourcesTest、PostgresIntegrationTest 和 PostgresLearningTest。若 Docker 不可用，测试会跳过，需单独核对跳过项。

新增数据库时，先判断能否复用现有协议和方言。兼容库只增加类型映射与契约测试；语法有差异时才增加对应实现。验收重点是新增数据库无需修改 SemanticCompiler、CalcSql、SqlGateway 的通用流程。
