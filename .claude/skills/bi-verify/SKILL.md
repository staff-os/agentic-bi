---
name: bi-verify
description: 智析 BI 功能验收、截图报障、缺陷复现、修复前后对照和 StaffOS 门户验证。按用户说法定位功能、身份与现有回归，采集可复核证据。仅做验收时不触发开发、发布或远端写入。
---

# 智析 BI 验收

需要判断是否修复、查同类及跟进处理时，使用 [bi-triage](../bi-triage/SKILL.md)。从仓库根目录执行。先读适用的 AGENTS.md 和 e2e/AGENTS.md，再读路由表命中的 docs/regression 领域文档。按用户授权确定调查、修复或验收范围。源码和报告按版本分开，构建和打包放到测试环境的独立目录。

1. 用 `node e2e/verify/map.mjs "用户描述"` 找入口和反例。未命中先读[功能地图](references/map.md)并核对源码，不猜路径。复现前记录预期、身份、数据范围、问题版本、基线和实际部署版本。若主线已修，显式报告版本差异。
2. 根据[执行手册](../../../docs/design/bi-verify.md)选择路径。先用通用命令复现，不写临时脚本：

   ```sh
   node e2e/verify/drive.ts doctor                       # 产物、版本、浏览器和端口
   node e2e/verify/drive.ts open choice --as sam         # 启动独立环境、登录并进入页面
   node e2e/verify/drive.ts ask "上周各品类验收压仓量"     # 返回 status、澄清选项或结果表
   node e2e/verify/drive.ts choose "期末库存"             # 点最近一轮的选项
   node e2e/verify/drive.ts shot                         # 截图，snapshot 输出可访问性树
   node e2e/verify/drive.ts cleanup                      # 停止本轮进程，保留证据
   ```

   复现旧版时给 open 加 `--root 已构建的副本 --rev 完整提交号`。失败时按输出的 next 处理。`entryVisible` 为 false 表示该身份看不到入口，对照预期判断。这些命令只返回观察结果，不判定 PASS 或 FAIL。两个历史缺陷的成对结论用 choice、roles，真实 StaffOS 另用 portal。命令不支持的操作，读取地图列出的场景，在隔离环境用仓库的 run-cucumber.ts 运行，核对逐步结果。不要让含写操作的演示用例指向共享站点。
3. 固定角色、初始数据、步骤与预期。先复现再按授权修改，换新目录重测相同路径，补相邻反例。追问区分同一歧义与独立歧义。权限同时核对界面与接口。必要时用业务基准核对结果集，不能从“页面有表”推出“数字正确”。
4. 按[报告模板](references/report.md)逐层交付。缺账号、环境错误、空跑、错版本、缺对照均不得计通过。没有旧版复现证据时只报告当前观察。证据保存在仓库外，不带令牌、账号、原始业务数据或未脱敏 DOM。
5. 新增入口或复现路径时同步地图、场景及反例，运行 `node --test e2e/verify/*.test.mjs`。PR 与部署由原任务授权和已有交付流程负责。
