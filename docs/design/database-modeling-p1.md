# 整库建模 P1 · 从已同步目录到多份数据集草稿

对应[整体设计](nlq-architecture-and-generalization.md)第 5、8、10 节。P0 从一张指定主表开始分析，P1 先在同一数据源内划分多张表的职责，再批量建立相互独立的数据集。原单表向导不变。没有新增自动发布、跨源连接、自由执行 SQL 或修改已有口径的入口。

[P3 增量](nlq-p3-delivery.md)在草稿中增加可复核的业务别名。创建阶段仍分开命名，首次发布时按已发布维度的来源、实体角色和完整键证据决定能否引用。下文保留 P1 行为。

## 1. 操作路径

1. 数据管理员或平台管理员在「企业 → 数据集 → 更多数据集操作 → 整库建模」打开任务页。选择已通过连接测试、已同步的来源和可见业务域。若目录很大或已截断，先圈选完整的一组相关表，保留需要参与判断的维表。
2. 默认「只读目录」，只使用已同步的结构、注释和可见语义资料。这个阶段不发起连接测试、刷新、行预览或关联查询。若要复核真实键顺序和关联，明确选择「有限验键」。它可能扫描维表以发现重复，主表的匹配统计为采样，不能证明样本外无孤儿。
3. 可选填业务目标和同源同域的已发布指标。各限 8 项，目标每行最多 80 个字符。名称、同义词和单位只为候选排序及对照提供线索。不要填客户原始问句、成员值或敏感内容。口径引用不会直接导入原公式、权限或业务过滤。
4. 查看每张表的角色、可采用状态、粒度、主时间、指标、维度、关联证据和待确认项。可以搜索、切换角色或状态，批量选择当前筛选中的可创建项。初始没有预选。确认框列明本次创建与不创建的项目。
5. 点击确认后按份重验，成功项保存为草稿。打开草稿核对指标、单位和行权限，再按原流程检查、评估影响和发布。退出页面不取消任务，可从本人最近十项任务恢复。刷新页面、重复提交和重试失败项均不会覆盖原草稿。
6. 在创建结果中可主动查看本批已记录的财务对账，或转到[财务对账](w7-answer-trust.md)。只匹配已发布数据集标识和当前有效的冻结修订，取该修订最近一次结果。没有控制表、未发布或不支持该来源时保留未核实。对账需要独立的控制数和审核，目录浏览不会执行对账。

## 2. 拆分和候选生成

| 环节 | 处理方式 | 明确约束 |
| --- | --- | --- |
| 范围 | [PlanCatalog](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/PlanCatalog.java) 读取授权来源，按模式与表名固定有序目录。摘要包含租户、权限、来源修订、同步批次、语义版本和表结构 | 空表集表示本源全部已同步表。截断时禁止空表集请求。明确选定子集不会引入范围外的关联 |
| 分类 | [PlanTable](../../backend/bi-domain/src/main/java/io/staffos/modeling/PlanTable.java) 结合时间、度量、标识、键、表角色与注释，识别事实、快照、资料、历史、桥接和未知 | 同名路径无法唯一绑定、历史关系、桥接或不支持的物理表禁止批量建立。多日期或缺乏可解释度量的匿名结构保留复核 |
| 拆分 | [DatabasePlanner](../../backend/bi-domain/src/main/java/io/staffos/modeling/DatabasePlanner.java) 以一张主表为一份候选，稳定键由租户、来源、域和完整路径确定。同表同名的维度默认使用独立标识 | 两张事实表永不直接平铺。已有标识不自动覆盖，版本表、分区和截断目录不自动补关联。跨表共享语义须由管理员确认 |
| 生成 | [PlanDraft](../../backend/bi-domain/src/main/java/io/staffos/modeling/PlanDraft.java) 复用字段推断、计量和快照检查、指标建议及现有验证器。输入目标只按可解释的业务词排序 | 无可确认指标时待复核。库存等存量仅取半可加口径，不允许跨日直接求和。只读目录不会把未经实测的键升级为已验证身份 |
| 关系 | 显式探测只考虑已选表集中的可用维表。目标完整键唯一、匹配样本合格、无角色冲突且有声明外键时才建议采用左关联 | 不将同名列、部分复合键、空样本、重复目标、跨模式歧义或未完成探测当作可靠关系。未通过的关系不带入草稿 |
| 审核 | 逐项显示已发布口径对照、指标单位、关联键与核验范围、可答示例和反例。候选绑定服务端签名 | 提交仅接受本次返回的可用标识和方案签名，服务端重新构造草稿并比对，客户端不能直接提交替代公式或连接 |
| 治理 | 草稿保留[行身份依据](nlq-p0-delivery.md)。[PlanRowPolicies](../../backend/bi-domain/src/main/java/io/staffos/modeling/PlanRowPolicies.java) 在发布检查时核对既有行权限绑定 | 新维度名称不能代替原权限维度。缺少可核对的物理列或原关联路径时阻止发布，不会因编辑保存丢失批量来源标记 |

`READY` 代表可以让管理员选择建立草稿，`REFERENCE` 是资料表，`REVIEW` 需要补充或核实信息，`BLOCKED` 表示结构或安全条件不允许自动建立。即便生成成功，也没有证明该业务口径已获批准。

## 3. 接口、预算与中断恢复

接口由 [ModelingPlanController](../../backend/bi-app/src/main/java/io/staffos/app/web/ModelingPlanController.java) 提供，前缀 `/api/v1/modeling`。字段以 [OpenAPI](../api/openapi.json) 为准。

| 接口 | 作用 |
| --- | --- |
| `GET /catalog?dataSource=...` | 获取完整表名、修订摘要、截断标志、域、参考指标和模式上限 |
| `POST /plans` | 传 `requestId`、`dataSource`、`domain`、`revision`、`tables`、`probe`，可传 `goals`、`references`、`budgetSeconds`。返回 202 |
| `GET /plans` 与 `GET /plans/{id}` | 查询本人任务和进度，按当前权限和目录重新核对 |
| `POST /plans/{id}/apply` | 传 `signature` 和 `keys`，按选择异步创建，逐项返回 `CREATED` 或 `FAILED` |
| `POST /plans/{id}/cancel`、`POST /plans/{id}/resume` | 请求停止或恢复中断。分析中断从固定目录重新分析，创建中断只接续未成功项 |

- 单次最多 256 张目录表或 32 张验键表，合计最多 24,000 列。默认运行预算 60 秒，允许 5–120 秒。分析和确认创建各自计时。到达预算后在检查点停止，不强制切断正在返回的 JDBC 调用。
- [PlanLedger](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/PlanLedger.java) 在共享元库短事务中领取名额。全局最多 8 个并行任务，同一租户最多 2 个，同物理源最多 1 个。请求号按租户、用户隔离，相同内容返回原任务，不同内容返回冲突。
- [PlanWorker](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/PlanWorker.java) 在后台复核操作者、授权与修订，逐项独立提交。草稿、批量来源和成功记录在同一事务中写入。失败项显示安全原因，其他成功草稿保留。重复点击已成功标识不会新建副本。
- 取消采用协作式停止。任务运行期间每 15 秒续租，租约 90 秒。实例退出且租约过期后，任务转为 `INTERRUPTED`，旧线程不能覆盖新运行。取消、超时、执行失败和中断可以恢复，目录或口径已变更则必须重新分析。主动修改权限后，原任务可能不再可见。
- Flyway [V69](../../backend/bi-app/src/main/resources/db/migration/V69__database_modeling_plans.sql) 增加任务表、领取名额的互斥行及 `dataset_model.from_plan`。结束任务保留 30 天，清理任务不会删除已建草稿。停用时先停止新建任务并等待在途调用返回，按原入口处理草稿。回退应用前要复核旧版本能否继续执行批量草稿的行权限检查。

## 4. 回归与独立验收

在仓库根目录运行 `node backend/verify.mjs`，重点查看 `DatabasePlannerTest`、`ModelingPlanApiTest`、`AutoModelerTest`、`AutoModelApiTest`、`ApiContractTest`、`ModelingServiceTest` 和权限、关系、口径、对账测试。在 frontend 下运行 `npm run check` 和 `npm run build`。在 e2e 下运行 `npm run e2e -- --tags "@modeling-plans or @auto-model or @business-object or @dataset-catalog or @metric-access or @field-lineage"`。另跑 `features/modeling/dataset-modeling.feature` 和数据集无障碍场景。

[多表领域测试](../../backend/bi-domain/src/test/java/io/staffos/modeling/DatabasePlannerTest.java) 在 H2 演练复合键、支付、明细、退款、时点库存与历史表。[接口测试](../../backend/bi-app/src/test/java/io/staffos/app/ModelingPlanApiTest.java) 核对真实异步状态、越权、只读目录零业务连接、失效、取消和逐项恢复。独立 PostgreSQL 测试需在本机回环的空白 `p1_model_eval` 库按顺序运行 [复合键脚本](../../scripts/p2-modeling-postgres.sql) 和 [多表脚本](../../scripts/p1-modeling-postgres.sql)，使用专用 `p2_eval` 账号，以进程环境变量 `BI_P1_PG_PORT`、`BI_P1_PG_PASSWORD` 启用。不得对生产库建表。

新行业按整库留出，预先锁定结构字典、应建与不应建表、核心指标、可用关联、参考 SQL、问答顺序以及角色。分别比较事先指定正确主表的 P0、逐表尝试的 P0、仅目录 P1 和有限验键 P1。记录创建、审核、直接发布、人工修订后发布与逐轮问数。统计动作时使用相同计数方式，不能把脚本执行时间或动作降幅当成真实审核工时。盲测材料、原始记录、构建摘要与逐题成绩按[独立验证约定](generalization-validation.md)保存在仓库外。
