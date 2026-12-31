# 对话、澄清与会话

对话分流、澄清与编辑、会话并发、限流、上传文件问数、模型接入和跨入口复用。通用门禁和其他领域见[仓库协作指南](../../AGENTS.md)。

## 意图分流与会话事件

问数意图分流、目录卡片、会话事件顺序或上下文相关改动回归 DialogueTest、SessionStreamTest、QuestionParserTest、ModelApiTest、QuestionEvaluationTest、workspace.test.ts 与 @dialogue。普通对话和元数据咨询只产生 dialogue 回复，不得执行查询。混合请求只结束一次。回放与实时事件必须按连续序号合并。检查连续回车只发送一次、口径建议卡不重启上一轮、点击指标保留草稿。目录及推荐均在当前权限和限定数据范围内生成。详见 [问数对话分流](../design/dialogue-routing.md)。

## 对话改动通用核对

对话改动核对无模型兜底、访客权限、限定范围、上下文指代、纯列表和主题推荐。

## 口径卡片

调整口径卡片时核对 `DialogueReply.test.tsx` 和 `@dialogue`，保留完整计算条件，无法识别的消息显示原文。

## 数据集卡片

调整数据集卡片时回归 `@dialogue`，覆盖折叠项搜索、输入框与卡片双向同步、选择上限和草稿保留。搜索仅限本轮回复已提供的目录。

## 澄清、选项回放与编辑器

更改澄清、选项回放或编辑器时，补跑 ChoiceReplayTest、MultiChoiceReplayTest、ClarificationOptionsTest、MetricChoicesTest、AlternativesTest、EditRecoveryTest、HintRuntimeTest、LearningApiTest、QuestionEvaluationTest、DashboardApiTest 和 @clarification-edit。每个可提交按钮在独立会话内先出卡再点击，检查连续消歧不回到旧卡，归因、看板和单表限定也要覆盖。检查过期、伪造、条件删减、历史点选以及合法局部指标选择。完整指标改问须验证确认前不取数，点选一次后保留时间、分组和筛选。失效选项不得进入取数、缓存或分析。

## 条件保留与连续编辑

涉及条件保留、澄清修订、连续编辑或数量与价格的换算时，联跑 QueryRequirementsTest、CatalogRequestTest、MemberProbeTest、EditRecoveryTest、RowCostTest、AutoModelApiTest、QuestionEvaluationTest、queryReuse.test.ts、@clarification-edit、@query-reuse 和 @field-lineage。取消排名限制后仍要核对排序方向，按变化排名与普通排名分开验证。编辑原问题不得发送查询或覆盖草稿。未发布的价格分母、未经核实的去重键和失败的编辑不得参与自动取数。补充工程回归、封存首测与人工修订分开报告，见[第六轮](../design/generalization-round-six.md)。

## 派发与会话并发

修改问数派发和会话并发时，联跑 QuestionGateTest、AgentApiTest 和 @question-conflict。请求冲突需在接口确认接收前返回，派发失败要释放占位。重试时保留原草稿和数据范围。

## 请求限流

修改[问数请求限流](../design/question-limits.md)时，联跑 GovernanceTest、RateLimitInterceptorTest、RequestLimitApiTest、QuestionGateTest、AgentApiTest、SessionStreamTest、api.test.ts、useModelOptions.test.tsx 和 @question-conflict。核对同账号跨会话共享额度、不同租户隔离、读历史与提问互不占用、回执和事件流分别计数。429 后只允许事件流自动重连，不能自动重发写请求。修改文件口径展示时核对 lineage.test.ts、@chat-upload、@field-lineage，确认切回旧回答仍展示该轮的口径。

## 对话中的对象问数

修改[对话中的对象问数](../design/unified-business-questions.md)时，联跑 BusinessRoutingTest、BusinessTurnApiTest、QuestionGateTest、AgentApiTest、SessionStreamTest、QuestionPilotTest、OntologyApiTest、HistoricalPostgresTest、ApiContractTest、QuestionEvaluationTest、BusinessChoiceCard.test.tsx、workspace.test.ts、@business-chat、@query-pilots 和 @question-conflict。验证三种模式、旧客户端、范围切换、补充条件、重复确认和撤票。确认前不得执行结果查询，统计时间与观察时点分开核对。

## 问数框上传文件

修改[问数框上传文件](../design/question-files.md)时，联跑 QuestionFileApiTest、FileParserTest、ApiContractTest、QuestionGateTest、AgentApiTest、TimeResolverTest、CompilerSnapshotTest、questionFiles.test.ts、useQuestionFile.test.tsx、@chat-upload、@file-breakdown 和 @question-conflict。核对无日期表与旧数据整表统计、时间条件、跨用户隔离、过期与删除后的历史回放。临时文件只绑定本人问数，不进入企业目录，不能与其他数据混选或失败后扩大范围。

## 附件、字段面板与求和建议

变更上传附件、字段面板或自动求和建议时，同时回归 FieldInferenceTest、AutoModelApiTest、useFileAttachment.test.tsx 和 @models。检查单表直接问、多工作表与单价歧义先确认、旧口径回放、手机抽屉和研报恢复。调整临时文件不覆盖原配置，不得从已清空的列恢复数据。

## 跨入口口径与经营目标

修改跨入口口径时回归 DashboardReuseTest、DashboardRulesTest、DashboardCodecTest、queryReuse.test.ts、@query-reuse 和 @chat-actions。目标版本与进度接口回归 GoalImportTest、GoalTimelineTest、GoalPlansTest、GoalMigrationTest、GoalProgressTest、GoalActualsTest、GoalApiTest 和 ApiContractTest。授权实绩统一使用精确聚合，未证明水位时不得给出自动评价。问数旅程按 [W7.7](../design/w77-implementation.md) 在仓库外保留题目与运行证据。

## 投影追问与目标问数

修改预检与投影追问时回归 ReuseApiTest、ProjectionTurnTest、@query-reuse。修改目标问数、目标目录和版本对照时，另跑 GoalQuestionTest、@goal-versions、@goal-progress、@accounts 与 @phase-four。仅在隔离测试中启用目标试点。新增题集先冻结再首测，首测与回归分开，见 [W7.7 实测说明](../design/w77-stage-two.md)。

## 大模型管理与事件推送

大模型管理和问数切换回归 ModelApiTest、models.test.ts 及 @models。浏览器测试在回环地址启动临时兼容接口，禁止使用真实供应商密钥或外部模型服务。修改会话事件推送或订阅清理时同时回归 SessionStreamTest、OperationsTest 和 AgentApiTest，核对旧连接中途断开时新连接仍能收到连续事件，实时回答和历史回放一致。

## 模型接入与计划恢复

修改模型接入、计划恢复、周报复核和文件更新时，回归 CompatibleLlmClientTest、QuestionParserTest、FollowUpTest、AgentServiceTest、OperationsTest、GovernanceApiTest、DatasetApiTest 和 @operations。模型与邮件使用本地替身，定时刷新使用测试临时目录。

## 设为告警、报告下载与会话搜索

从回答设为告警、报告下载或会话搜索相关改动回归 ReportMarkdownTest、ReportDownloadApiTest、SessionSearchApiTest、alertFromAnswer.test.ts 和 @chat-actions。告警表达不了的条件必须列给用户，不得静默丢弃。报告文件由服务端按下载人当前权限生成，没有 SQL 查看权限时不得出现 SQL 和物理表名。会话搜索只返回本人、本租户的会话。

## 侧栏会话搜索

修改侧栏会话搜索时另跑 Sidebar.test.tsx。清空后保留焦点与当前会话，重输同一关键词或收到晚到的响应不能回显旧结果。手机导航中有搜索词时 Esc 先清空再关闭抽屉。
