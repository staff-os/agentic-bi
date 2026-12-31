# 智析 BI 功能地图

每行是一个调查入口。末列相对 e2e/features，省略 .feature。用 map.mjs 加编号可查看场景、账号与标签。演示身份与真实门户账号不能互用。测试入口为独立 e2e 服务的 /，真实门户从 /apps/bi/ 进入。

在 e2e 目录按地图标签运行专项，例如 `npm run e2e -- --tags "@dialogue"`。按报告核对实际场景，不能把 `check:scenarios` 的试运行当成浏览器实测。

| 编号 | 反馈关键词 | 身份与导航 | 必验结果与反例 | 场景 |
| --- | --- | --- | --- | --- |
| choice | 澄清 选过 选择了 选了 又要选 反复确认 再次澄清 重复 还问 又问 期末库存 验收压仓量 多轮 | sam 我的→新建任务→上周各品类验收压仓量→点期末库存 | 一次出表并保留上周与品类，GMV 下降缺比较期仍需询问。另查过期、越权、确认前取数 | chat/multi-turn |
| roles | 运行诊断 管理员 诊断入口 StaffOS 门户 找不到入口 诊断编号 | ada 和 alice 企业→运行诊断，先确认主导航和身份 | 管理员见提交趋势和处理与交付，分析师无入口且概览接口 403。区分模拟和真实登录 | chat/diagnostics |
| session | 登录 单点 退出 账号管理 账户 刷新掉线 登录不上 | alice 登录并刷新，ada 企业→账号管理 | 保持身份，普通用户不能管理账号 | smoke/sign-in account/accounts |
| workspace | 消息 会话 侧栏 搜索 草稿 新建任务 置顶 发送 | alice 我的→新建任务→问数→切换会话 | 问题、状态、来源可见，切换不串草稿，删除前可取消 | chat/conversation-workspace chat/conversation-actions delete-confirm |
| data | 数据集选择 数据范围 数据卡片 限定数据 固定数据集 | sam 我的→我的数据→限定数据再提问，ada 查口径治理 | 显示选中来源，同名指标不得误查其他数据集 | chat/dialogue chat/dataset-choice |
| time | 时间 日期 周期 默认时间 假日 节假日 趋势 | alice 新建任务→问趋势，ada 维护日历 | 核对实际起止和完整周，显式时间优先，检查未配置年份 | chat/default-time chat/holidays |
| upload | 上传 Excel 表格 文件 拆分 文本 | alice 或 sam 新建任务→上传→改字段→追问 | 多表先核对识别响应和未选状态，再选明细；取消替换保留原文件。核对草稿、字段定位和来源，同名字段不能串表 | chat/chat-upload chat/file-breakdown |
| answer | 问数结果 数字不对 数据不准 查错 GMV 数据不对 | alice 新建任务→按大区查询→比对演示数据 | 逐行核对数值及可见范围，禁止越权地区 | query/fast-answer |
| hint | 提示 推荐 同义词 召回 学习 建议词 | sam 新建任务→确认改问，ada 口径治理→评审 | 保留原分组，未批准知识不能静默生效 | chat/graph-assist chat/hints chat/hint-governance chat/learning |
| vector | 向量 稠密 外部模型 | sam 新建任务→核对向量推荐 | 另需外部模型授权与配置，未执行不得算命中 | chat/vector-hints |
| models | 模型切换 大模型 模型配置 | sam 与 ada 切换可用模型 | 非管理员仅能看到可用项，不能修改管理配置 | chat/models |
| analysis | 归因 分析计划 取消分析 波动 原因 周报 | alice 或 sam 我的→分析→计划→确认→重跑 | 复核分子分母和解释，取消不串计划，周报不重复 | analysis/anomaly-attribution analysis/graph-attribution analysis/weekly-confirm chat/plan-isolation |
| dashboard | 看板 仪表盘 保存 分享 图表 版本历史 恢复 | alice 问数→生成看板→保存→我的看板→重开 | 检查筛选、分母、日期和行数，分享不扩大权限，放弃编辑可取消 | dashboard/dashboards dashboard/query-reuse dashboard/version-history dashboard/viewer-tools |
| source | 数据源 连接 数据库 同步 | sam 企业→数据源→连接→预览→同步 | 预览列与来源一致，连接失败保留原因，未授权不能维护 | datasource/catalog datasource/connection datasource/upkeep |
| quality | 新鲜度 过期数据 质量 覆盖率 | sam 企业→数据集→数据更新 | 核对实际更新时间及覆盖范围，缺失不当作健康 | freshness/data-freshness freshness/quality-coverage |
| planning | 整库建模 批量建模 候选草稿 | sam 企业→数据集→整库建模 | 核对建议审批、恢复及草稿范围 | modeling/modeling-plans |
| pilots | 多语言问数 对象查询 问数试点 | ada 配置试点，alice 提问 | 核对已发布别名和确认前禁止取数 | modeling/query-pilots |
| modeling | 建模 语义工作台 逻辑视图 语义包 业务对象 计算字段 口径切换 SQL 数据集目录 发布指标 关联复验 | sam 企业→数据集→字段与指标→发布→询问，ada 发布检查→全量核验→复验已发布关联 | 校验血缘、关联、时间口径，未发布项不可用，未确认不得全量扫描 | modeling/auto-model modeling/business-object modeling/calculated-fields modeling/dataset-catalog modeling/dataset-modeling modeling/date-switch modeling/semantic-workbench modeling/sql-rules |
| metrics | 指标目录 数据血缘 影响分析 指标管理 口径治理 审批 | sam 企业→指标目录或数据血缘，alice 提报 | 追踪上下游、确认人和版本，驳回不能生效，展示评审意见 | metrics/catalog metrics/impact metrics/lineage-center metrics/metric-management governance/caliber-settlement workbench/field-lineage |
| goals | 经营目标 目标进度 目标版本 | alice 或 ada 企业→经营目标→版本和进度 | 核对实际值、口径和已发布版本，草稿不影响现有进度 | goals/progress goals/versions |
| access | 数据权限 租户权限 越权 行权限 列权限 脱敏 | ada 企业→数据权限，guest 我的数据→问数 | guest 能查订单不能查 GMV，比较授权行与掩码，拒绝信息不泄露字段 | permission/data-permissions chat/metric-access |
| inbox | 告警 消息中心 已读 未读 订阅 定时 | alice 我的→订阅与告警→消息中心 | 检查收件人独立数据、未读筛选与迟到响应，展开不自动标已读 | monitor/subscriptions-alerts monitor/operations |
| desk | 预算 用量 成本 运行总览 复核 费用 | ada 企业→运行诊断→诊断范围 | 复核、投递、价格与预算分开，模拟计费不能当作账单 | chat/operation-desk chat/observability-p2 |
| workbench | 自助分析 工作台 钻取 探索 | alice 或 sam 我的→分析→调整筛选→查看结果 | 校验筛选后的聚合与布局，切换维度后不保留错误条件 | workbench/phase-two workbench/phase-three workbench/self-service-analysis |
| ui | 手机 表单 弹窗 横屏 无障碍 键盘 深色 | alice 或 ada 在窄屏打开长表单和报表 | 操作区可达、焦点可见、无横向遮挡，axe 另跑 | dialog-layout form-controls phase-four accessibility/main-pages |

## 两条优先排查路径

- choice 先用“问题”文本框和“发送”按钮，限定最新一轮的“需要澄清”和“查询结果”。复核 @clarification-edit、ChoiceReplayTest、MultiChoiceReplayTest 与[对话回归规则](../../../../docs/regression/dialogue.md)的澄清门禁。页面出现表格只能证明展示，取数时机看后端测试或查询记录。
- roles 在 /api/bi/api/v1 前缀下先确认 /auth/me，检查企业导航，再看 /diagnostics/overview。@portal-diagnostics 使用模拟网关。前端排查 App.tsx 的角色恢复，后端排查 OperationDeskController。真实门户缺少角色时按身份列为未测。
