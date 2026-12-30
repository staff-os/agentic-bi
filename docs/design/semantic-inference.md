# 整库建模的模型推断、证据复核与共同实体

## 1. 使用路径与交付边界

管理员配置[问数模型](model-management.md)，部署侧设置 `BI_MODELING_INFERENCE` 并重启服务。在「企业 → 数据集 → 更多数据集操作 → 整库建模」选择来源、业务域和表。原有只读目录分析、有限验键和发布确认保持分离。在候选建议里按别名搜索，在依据中查看“模型建议”标记，检查对应字段、单位与角色。选择候选生成草稿后仍可在编辑器删改，发布后普通问数才会使用这些词义。

| 开关 | 模型调用 | 对用户与草稿的影响 |
| --- | --- | --- |
| `OFF`，默认 | 不调用 | 保留规则结果。旧模型中已发布的词义继续有效 |
| `SHADOW` | 使用当前租户的问数路由，真实调用、计量和预算检查 | 只统计可通过的建议，候选、签名和草稿与关闭时相同 |
| `ACTIVE` | 同一模型分两次处理一批元数据 | 只将通过复核的词作为候选别名，保留原名和原口径 |

这是整库分析的可选能力。单表手工建模、文件源、目录截断、没有合格字段时不走模型。问数语言试点和本开关互相独立。切回 OFF 后，尚未落库且含模型建议的旧候选需要重新分析。已生成的草稿按原流程编辑，正式定义的回退按原有发布治理处理。

使用前应检查每个租户的默认问数路由是否允许接收短标签和物理字段的词素。观察模式同样会把这些信息发给模型。没有配置兼容端点、选择规则引擎、预算不足、请求失败或返回协议损坏时，模型不能添加词义。已通过规则校验的建议仍可保留。任务自身的取消、超时、权限或目录变更仍由任务引擎中止，不能借回退越过检查。

## 2. 调用链

1. [DatabasePlanner](../../backend/bi-domain/src/main/java/io/staffos/modeling/DatabasePlanner.java) 在权限和来源范围内建立快照。先由 PlanDraft 生成并验证原有候选。任务目标仅用于已有的关联度排序。只有可用的 READY 草稿可以进入模型阶段。
2. [SemanticSubject](../../backend/bi-domain/src/main/java/io/staffos/modeling/SemanticSubject.java) 把候选映射为当前草稿上的具体对象。维度要能定位到唯一来源字段，指标限定为无额外条件、直接 SUM 的可加基础度量。不批准任何模型生成的公式、表、维度键、关系或计量单位。
3. [SemanticInference](../../backend/bi-domain/src/main/java/io/staffos/modeling/SemanticInference.java) 合并同一来源和同一标签的重复请求。单轮最多 60 个不同对象，每批最多 12 个，最多 10 次模型调用。超限对象沿用规则结果。每批第一次提出别名，第二次只输入字段和重新排序后的候选词，要求独立选择唯一归属或弃权。
4. [InferredTerms](../../backend/bi-domain/src/main/java/io/staffos/modeling/InferredTerms.java) 在全批次排除已有名称、已占用成员及归属冲突。别名按归一化结果去重，每个对象已有及新增别名合计最多 6 个，已存在的名称不因达到上限被删除。执行原规格校验，有阻断问题的建议不进入候选。
5. [PlanLedger](../../backend/bi-app/src/main/java/io/staffos/app/intelligence/PlanLedger.java) 保存候选及整批审核摘要。确认请求只提供批次签名和选择的键。服务端重新生成基础草稿，重验词义适用的字段、可见性、单位与完整签名。确认、恢复、发布均无需再次向模型索要同一回答。
6. [ModelingService](../../backend/bi-domain/src/main/java/io/staffos/modeling/ModelingService.java) 发布时重新检查共同实体和行身份依据。若自动对齐引用依赖的实时粒度凭证已撤销，本次发布停止。单独的合法手工口径仍可按原规则撤销过期凭证。

## 3. 模型输入与结构化证据

[SemanticProtocol](../../backend/bi-domain/src/main/java/io/staffos/modeling/SemanticProtocol.java) 使用受限 JSON。第一轮每个对象只有批内序号、角色、短标签、标识符词素与单位。以下为示意数据。

```json
[{"id":1,"kind":"MEASURE","label":"装配费用","words":"assembly fee","unit":"元"}]
```

合法的生成结果可以是 `[[1,"MEASURE",["装配费","assembly charge"]]]`。再次匹配时先对词排序，反向排列字段并重新编号，输入为 `fields` 与 `labels`。返回按词顺序排列的整型序号数组。0 表示放弃。不同字段不能靠位置巧合互相借用别名。

| 核验项 | 拒绝情形 |
| --- | --- |
| 数据最小化 | 隐藏字段、敏感线索、主键、计算列、数据库原列与投影密级不一致、来源不唯一。原始注释、样本值、表名、问题、任务目标、人员信息和连接配置不作为提示内容 |
| 结构 | 返回值超过 8192 字符，根结构或元素不符合协议，越界、重复编号、类型变化、单字段超过 5 个候选、尾随内容、回查结果长度不符 |
| 业务角色 | 新词含指令或受限标记，暗含聚合、新条件、明显冲突的量纲或与维度角色冲突的度量词 |
| 唯一性 | 已有名称优先。不同来源都声称同一个词时，两边都不采用。反查字段与原字段不同即放弃。反查一致后，维度名称、物理词素与建议别名若指向不同属性，如类型与等级、状态与编码，整项建议仍被拒绝 |
| 发布 | 原始来源版本、原有草稿、权限、关系依据或签名发生变化，要求重新分析 |

属性词由 modeling 语言资源的 attribute 分组提供。仅把完整词界或紧凑文字的词尾作为属性线索，未识别属性不能证明等价。

两次判断由同一模型完成，会有相关误差。反查只能排除部分不一致，无法证明业务人员一定认可该称谓。即使只有一个字段，也保留弃权、确定性核验和发布审核。

## 4. 实体消歧

[EntityIdentity](../../backend/bi-domain/src/main/java/io/staffos/modeling/EntityIdentity.java) 将证据类型、来源、属性、字段类型、角色、完整键对和枚举取值分开保存。显示文案、候选别名和模型相似度不充当身份证据。匹配时分别检查已发布方是否唯一、新候选是否唯一、目标是否已被另一列使用。遇到冲突保留独立维度。

[RelationStamp](../../backend/bi-domain/src/main/java/io/staffos/modeling/RelationStamp.java) 保存目录与实时键的两段摘要。目录比较包含租户、来源、同步版本、两端表结构与有序键对。发布时还要核对两端的实时键和关联基数。

- 唯一声明外键使用 `fk:v2:`。角色证据充分时允许不同来源列名。具有方向或复合限定的角色继续保留区别。
- 经过核验的其他结构路径使用 `struct:v2:`。要求同一来源键与角色，不享受唯一声明外键的放宽。旧摘要仅用于复核旧关联，无法直接为新自动合并提供目录凭证。
- 复合键只有在确认每对的左右对应之后才能按目标列规范化比较。缺列、重复、交换一侧或有不同角色的键不能自动共享。完整码表允许不同声明顺序，编码和含义必须一致。
- 共享时沿用正式维度的词义，其他草稿的自动别名不会覆盖它。跨事实继续先按各自的权限和口径聚合，再对齐共同维度。

[ColumnEvidence](../../backend/bi-domain/src/main/java/io/staffos/modeling/ColumnEvidence.java) 对联络动作的发生日期与联络方式分开判断。仅限非主键原生 DATE、完整动作词、时间标记与独立的非敏感日期注释同时满足时，将新推断的动作日期保留为内部级别。文件列、普通文本列、明确联络字段与已有更高密级不按此路径降级。模型输入仍仅接受公开级字段。

## 5. 问数和运维

[LanguageInput](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/LanguageInput.java) 在拆分时间、条件之前隔离引号内的成员名。[LanguageMembers](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/LanguageMembers.java) 统一多语言问数和组合条件的取值核验。未点名维度最多比较 8 个授权候选，整组值必须唯一落入同一维度。原值与别名冲突时澄清。带逐行或汇总门槛的换期要求只允许替换时间范围，其他同时发生的修改需要重新核对。

[SpokenExpression](../../backend/bi-agent/src/main/java/io/staffos/agent/nlq/SpokenExpression.java) 分开处理临时命名、指代、两个操作数、运算方向和分母。不能仅凭一个业务名称的首字选择减数。

- 模型使用记录中的用途为 `MODELING`，运营页显示“建模语义推断”。租户路由、用量、预算和网络策略复用现有模型管理。每次尝试分别计量，分析期间租户模型版本变化则不继续调用。
- 计数器 `bi.modeling.inference` 按模式和结果统计，`bi.modeling.inference.terms` 区分通过本地词形检查、反向匹配、可接受的审核项。共享字段可能产生多个草稿审核项。观察模式的可接受项不写入草稿。不得将计数当作业务正确率。
- 运行 SemanticInferenceTest、SemanticModelingApiTest、EntityEvidenceTest、ColumnEvidenceTest、SharedDimensionsTest、BusinessTermsTest、MultilingualQueriesTest、ConditionalQueriesTest、BusinessMeasuresTest 和 QuestionEvaluationTest。用隔离回环服务测试路由、使用计数、模型失败与确认不重调。新业务评测分别记录基线、新版关闭、观察、生效。若使用原始响应回放，须标明其费用与时延不代表真实调用。
