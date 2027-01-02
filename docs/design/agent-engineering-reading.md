# 《How to be like @poteto》中文导读

> 这是自行撰写的导读，不是原文，也不是译文。原文 © ThoughtfulBits Consulting，页面没有给出转载或翻译授权，完整内容请看[原文页面](https://thoughtfulbits.ai/how-to-be-like-poteto)。阅读日期 2027-01-01。

本仓库的落地情况和改进建议见[Agent 工程实践对照](agent-engineering-practices.md)。

## 这篇文章是什么

第三方整理的观点索引，汇集 Lauren Tan（@poteto）在 2026 年 8 月至 10 月公开的短帖、长文、访谈和 pstack 插件。文中没有缺陷率、返工率和费用数据，PR 数量是当事人自述。要照着做，应以她的长文和 pstack 源码为准。

一句话概括：**先让 Agent 能低成本地证明自己做对了，再让同一种错误没有机会出现第二次。**

## 六个问题读懂主要观点

### 1. 为什么先做验证

Agent 不能自证时，每个结果都要人来看，开得越多积压越多。因此先为应用准备验证技能：怎么启动、怎么确认环境健康、怎么操作、留什么证据、怎么清理。再配一份功能地图，写明每个功能从哪里进入、看到什么才算正常。反复执行的操作做成小命令行工具，不让 Agent 每次临时写脚本。应用会变，所以地图要定期实测。

出处：[长文第一篇](https://x.com/poteto/status/2094457600259842065)、[指南 06](https://github.com/cursor/plugins/blob/main/pstack/docs/guide/06-verify-and-ship.md)、[样例仓库](https://github.com/poteto/verification-skill-example)

### 2. 发现 Agent 犯错后该改哪里

改仓库，不要只在对话里纠正。优先让错误写不出来（架构、类型），其次让它过不了检查（lint、测试），最后才写进文档。文档没人执行时不会报错。代码本身也是提示词，留着的旧写法会被继续模仿，所以要有人持续清理。

出处：[纠错顺序](https://x.com/poteto/status/2089067865098113024)、[园丁角色](https://x.com/poteto/status/2090546476464451907)、[correct 技能](https://github.com/cursor/plugins/blob/main/pstack/skills/correct/SKILL.md)

### 3. 任务怎么交代

说清目标、完成条件、想看到的证据、已知线索和真实限制，不规定做法，也先不说自己猜的原因。报障含糊时，让 Agent 先用自己的话复述问题，理解偏了当场就能发现。完成条件必须能判定通过或失败，「做四个小时」不算。

出处：[指南 02](https://github.com/cursor/plugins/blob/main/pstack/docs/guide/02-poteto-mode.md)、[复述提示](https://x.com/poteto/status/2104744961904394699)

### 4. 方案怎么定

用能运行的原型比较方案，不反复打磨抽象计划。没有代码可验证时，对抗式审查只会编出理论风险。重要设计让不同模型各出一份，再由另一个模型评判。同一种绕行办法反复出现，说明设计错了，应当重来。计划文档用完就删。

出处：[长文第二篇](https://x.com/poteto/status/2097732320606507506)、[指南 04](https://github.com/cursor/plugins/blob/main/pstack/docs/guide/04-design.md)

### 5. 什么时候可以放手

先亲手做过一遍，知道好结果的样子，并且每一步都能叫停，才适合无人值守。写代码的 Agent 不评判自己，CI 变绿也不等于可以合并。审查意见同样要核实，只处理能复现的问题。信任随验证记录增加，每次去掉一个人工环节。

出处：[指南 07](https://github.com/cursor/plugins/blob/main/pstack/docs/guide/07-overnight.md)、[完全自动流程](https://github.com/cursor/plugins/blob/main/pstack/skills/poteto-mode/playbooks/autopilot-full.md)

### 6. 技能和定时任务要多少

从零开始，看到具体失败再加，改动技能要做盲测对照。定时任务每小时或每天几次通常够用，长会话会让每次运行更贵。

出处：[从零开始](https://x.com/poteto/status/2093182292915298366)、[控制频率](https://x.com/poteto/status/2091368467060662497)、[评测流程](https://github.com/cursor/plugins/blob/main/pstack/skills/poteto-mode/playbooks/eval.md)

## 汇编没有展开、但值得读的内容

下面几项来自 pstack 源码，汇编没有提到或一笔带过。

| 主题 | 要点 | 出处 |
| --- | --- | --- |
| 测试是否有用 | 想象两种改动：弄坏行为时测试应失败，只改内部实现时应通过 | [原则](https://github.com/cursor/plugins/blob/main/pstack/skills/principle-test-behavior-not-implementation/SKILL.md) |
| 数字是否可信 | 报告性能或评测数字前，说明瓶颈、运行次数和波动，排除缓存、报错和漏跑 | [原则](https://github.com/cursor/plugins/blob/main/pstack/skills/principle-explain-the-number/SKILL.md) |
| 连续修不好 | 两次以上修复都失败时，写下它们共同的假设，先验证假设再修 | [原则](https://github.com/cursor/plugins/blob/main/pstack/skills/principle-attack-the-premise/SKILL.md) |
| 很少走到的路径 | 并发、重试、状态流转可用模型检查或生成输入来验证，并证明检查确实会失败 | [指南 06](https://github.com/cursor/plugins/blob/main/pstack/docs/guide/06-verify-and-ship.md) |
| 并行写同一对象 | 先拆开各写各的，确实必须共享时再加锁 | [原则](https://github.com/cursor/plugins/blob/main/pstack/skills/principle-separate-before-serializing-shared-state/SKILL.md) |

## 视频和访谈

本次没有观看，也没有取得字幕。需要时从原文给出的时间点进入：

- [Maven 工作坊](https://www.youtube.com/watch?v=Cmoh-yR-usA)：硬规则与软规则，约 47:45
- [Matt Pocock 访谈](https://www.youtube.com/watch?v=MN9dGgmLyso)：用框架约束代码约 30:00，内外两层循环约 35:15，自动合并约 39:40
- [Peter Yang 访谈](https://www.youtube.com/watch?v=xZ5TEaleUdg)：技能评测约 17:00，多个 Bot 的分工约 25:20
- [演讲](https://x.com/poteto/status/2102050467505430555)约 38 分钟，另有他人整理的[简短笔记](https://genegi.github.io/posts/lessons-from-potetos-2500-prs-talk/)
