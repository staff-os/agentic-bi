@axe @wcag-aa
Feature: Automated WCAG AA scan of the main pages
  Scenario: Sign-in page
    Given I am not signed in
    Then I should see the demo users to sign in with
    And the page should have no "AA" accessibility violations

  Scenario: Accounts, a new account and changing the own password
    Given I am signed in as "ada"
    When I open the "账号管理" tab
    Then the page should have no "AA" accessibility violations
    When I create the account "e2e.axe" named "无障碍账号" with the role "分析师"
    And "e2e.axe" signs in with the temporary password
    Then I should have to set a new password
    And the page should have no "AA" accessibility violations

  Scenario: Conversation with an answer
    Given I am signed in as "alice"
    When I ask "上周各大区GMV"
    Then I should get an answer table with the column "GMV"
    And the page should have no "AA" accessibility violations

  Scenario: An alert from an answer with conditions left out, and a conversation search
    Given I am signed in as "alice"
    When I ask "12月1日到12月7日除华东外GMV超过1万的省份"
    Then I should get an answer table with the column "GMV"
    When I set an alert from the answer
    Then the page should have no "AA" accessibility violations
    When I name the alert "条件无法带入的告警"
    Then saving the alert should be blocked with "无法完整保留原查询"
    And the page should have no "AA" accessibility violations
    When I close the dialog
    And I ask "上周华东各省份GMV"
    Then I should get an answer table with the column "GMV"
    And the answer should be understood as "大区：华东"
    And the answer should be understood as "上周"
    When I set an alert from the answer
    Then the alert dialog should watch "GMV" every week
    And the alert dialog should be limited to "大区" "华东" and split by "省份"
    And the alert dialog should carry over everything
    When I name the alert "无障碍回答告警"
    And I save the alert
    Then the answer should say the alert "无障碍回答告警" was created
    When I search my conversations for "除华东外"
    Then the page should have no "AA" accessibility violations

  Scenario: New task, a limited conversation with the data picker open, and 我的数据
    Given I am signed in as "sam"
    Then the page should have no "AA" accessibility violations
    When I pick the data "库存日快照" with @
    And I ask "上周各大区期末库存"
    Then I should get an answer table with the column "期末库存"
    When I open the data picker
    Then the page should have no "AA" accessibility violations
    When I open the "我的数据" tab
    Then the page should have no "AA" accessibility violations

  Scenario: Metric catalog
    Given I am signed in as "alice"
    When I open the "指标目录" tab
    Then the page should have no "AA" accessibility violations
    When I switch the metric catalog to the compact table
    Then the page should have no "AA" accessibility violations

  @datasource
  Scenario: Data source list and detail
    Given I am signed in as "sam"
    When I open the "数据源" tab
    Then the page should have no "AA" accessibility violations
    When I switch to the compact source catalog
    Then the page should have no "AA" accessibility violations
    When I open the data source "演示数仓"
    Then the page should have no "AA" accessibility violations

  @datasource
  Scenario: Daily sync of a connected source
    Given I am signed in as "sam"
    And a data source "无障碍同步库" with key "e2e_axe_sync" connected to "warehouse"
    When I turn on the daily sync at "05:00"
    Then the page should have no "AA" accessibility violations

  Scenario: New data source form
    Given I am signed in as "sam"
    When I open the "数据源" tab
    And I start creating a data source of type "MySQL"
    Then the page should have no "AA" accessibility violations

  Scenario: Dataset list, create form and editor
    Given I am signed in as "sam"
    When I open the "数据集" tab
    And I preview the trade dataset from the split catalog
    Then the page should have no "AA" accessibility violations
    When I switch to the compact dataset catalog
    Then the page should have no "AA" accessibility violations
    When I create a dataset "无障碍检查" with key "e2e_axe" from the table "fct_traffic_di"
    Then the page should have no "AA" accessibility violations
    When I add the lookup table "dim_region"
    Then the page should have no "AA" accessibility violations
    When I open the editor tab "字段"
    Then the page should have no "AA" accessibility violations
    When I open the calculated field dialog
    Then the page should have no "AA" accessibility violations
    When I close the dialog
    And I open the group field dialog
    And I read the values of the source field
    Then the page should have no "AA" accessibility violations
    When I close the dialog
    And I open the editor tab "数据更新"
    Then the page should have no "AA" accessibility violations

  Scenario: Dashboard list, a shared dashboard and its editor
    Given "sam" has shared a dashboard "无障碍看板" filtered by "channel" with the widgets:
      | title    | question      |
      | 各大区GMV | 上周各大区的GMV |
      | 上周GMV   | 上周GMV        |
    And I am signed in as "sam"
    When I open the "看板" tab
    Then the page should have no "AA" accessibility violations
    When I open the dashboard "无障碍看板"
    Then the widget "上周GMV" should show a figure
    And the page should have no "AA" accessibility violations
    When I click "华东" in the widget "各大区GMV"
    Then the page should have no "AA" accessibility violations
    When I choose "下钻到 省份"
    Then the widget "各大区GMV" should show the drill path "大区：全部 › 华东"
    And the page should have no "AA" accessibility violations
    When I present the dashboard full screen
    Then the page should have no "AA" accessibility violations
    When I press "Escape"
    And I open the version history
    And I preview version 1
    Then the widget "上周GMV" should show a figure
    And the page should have no "AA" accessibility violations
    When I choose "← 返回看板"
    And I start editing the dashboard
    Then the page should have no "AA" accessibility violations
    When I open the widget dialog
    Then the page should have no "AA" accessibility violations

  @messages
  Scenario: Subscriptions and alerts, the alert dialog and the messages
    Given "sam" has shared a dashboard "无障碍订阅" filtered by "channel" with the widgets:
      | title  | question |
      | 上周GMV | 上周GMV   |
    And I am signed in as "sam"
    When I open the "看板" tab
    And I open the dashboard "无障碍订阅"
    And I subscribe to the dashboard as "无障碍订阅 · 每周一" for "alice"
    When I open the "订阅与告警" tab
    Then the page should have no "AA" accessibility violations
    When I start a new alert "无障碍告警" on "GMV" split by "大区" when it drops more than "5" percent
    And I add the anomaly condition "下降"
    And I require "任一满足" of the conditions
    And I try the alert
    Then the trial should fire for "华东"
    And the page should have no "AA" accessibility violations
    When I save the alert
    And I run "无障碍告警" now
    And I open the list "异常跟踪"
    Then the page should have no "AA" accessibility violations
    When I open the messages
    Then I should see the message "【告警】无障碍告警"
    And the page should have no "AA" accessibility violations

  @permissions
  Scenario: Data permissions, the rule and group dialogs and the preview
    Given I am signed in as "ada"
    When I open the "数据权限" tab
    Then the page should have no "AA" accessibility violations
    When I open the dataset permissions of "交易渠道日汇总"
    And I turn on the dataset row permissions
    Then the page should have no "AA" accessibility violations
    When I add the row rule "无障碍规则" for "bob" where "渠道" is "直播"
    And I mask the field "当日最大买家手机号（敏感）" keeping its ends
    Then the page should have no "AA" accessibility violations
    When I open the permission dialog "新建规则"
    Then the page should have no "AA" accessibility violations
    When I close the dialog
    And I save the dataset permissions
    And I preview the permissions of "bob" in "交易渠道日汇总"
    And I preview the rows as that user
    Then the page should have no "AA" accessibility violations
    When I open the permission tab "用户与用户组"
    Then the page should have no "AA" accessibility violations
    When I open the permission dialog "新建用户组"
    Then the page should have no "AA" accessibility violations

  Scenario: Follow-up answer with the feedback form open
    Given I am signed in as "sam"
    When I ask "上周各大区GMV"
    And I ask "那华南呢"
    Then the answer should be understood as "大区：华南"
    When I open the feedback form on the answer
    Then the page should have no "AA" accessibility violations

  @steward-a11y
  Scenario: Saved questions and the feedback list
    Given I am signed in as "bob"
    When I ask "上周华东GMV"
    And I save the answer's question
    And I rate the answer down because "数字不对" with "和报表对不上"
    And I start a new conversation
    Then I should see "上周华东的GMV" among my saved questions
    And the page should have no "AA" accessibility violations
    Given I am signed in as "sam"
    When I open the "口径治理" tab
    And I open the governance section "问数反馈"
    Then I should see feedback from "bob" on "上周华东的GMV" because "数字不对"
    And the page should have no "AA" accessibility violations
    When I correct the question "上周华东GMV" to "上周华东各省份的GMV"
    Then the trial should have 3 rows and be understood as "按省份拆分"
    And the page should have no "AA" accessibility violations

  @steward-a11y
  Scenario: Metric detail, the caliber editor, the review panel and the composite dialog
    Given I am signed in as "sam"
    When I open the "指标目录" tab
    And I open the metric "GMV"
    Then the page should have no "AA" accessibility violations
    When I open the metric tab "版本"
    Then the page should have no "AA" accessibility violations
    When I open the metric tab "走势"
    Then the page should have no "AA" accessibility violations
    When I start changing the caliber
    And I add the filter "成交渠道" "不等于" "直播"
    And I give the reason "无障碍检查"
    And I run the test comparison
    Then I should see the test comparison by week
    And the page should have no "AA" accessibility violations
    When I submit the change for review
    Given I am signed in as "ada"
    When I open the "口径治理" tab
    Then the page should have no "AA" accessibility violations
    When I review "GMV" v3
    Then the page should have no "AA" accessibility violations
    When I open the "指标目录" tab
    And I start creating a composite metric
    Then the page should have no "AA" accessibility violations

  Scenario: The analysis list, the workbench with a result, the value menu and the save dialog
    Given I am signed in as "sam"
    When I open the "分析" tab
    Then the page should have no "AA" accessibility violations
    When I start a new analysis
    And I add the metric "GMV"
    And I add the row dimension "大区"
    And I set the column dimension "渠道"
    And I add the analysis filter "渠道" with the value "直播"
    And I set the analysis time range to "上周"
    And I run the analysis
    Then the page should have no "AA" accessibility violations
    When I choose the chart "交叉表"
    Then the page should have no "AA" accessibility violations
    When I choose the chart "柱状图"
    And I pick "华东" in the chart
    Then the page should have no "AA" accessibility violations
    When I open the save analysis dialog
    Then the page should have no "AA" accessibility violations
    And I close the dialog
