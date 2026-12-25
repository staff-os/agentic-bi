@core @lineage-center
Feature: 企业数据血缘
  Scenario: 从源列追踪到指标并在全局目录搜索
    Given I am signed in as "sam"
    When I open the "数据源" tab
    And I open the data source "演示数仓"
    And I open the table "fct_trade_di"
    Then I inspect lineage "列影响 · pay_amount" containing "GMV"
    When I open the "数据血缘" tab
    Then I can search lineage by asset and follow a field

  Scenario: 查看看板、图表、订阅和告警依赖
    Given "sam" has shared a dashboard "血缘测试看板" filtered by "channel" with the widgets:
      | title  | question |
      | 交易周报 | 上周GMV   |
    And I am signed in as "sam"
    When I open the "看板" tab
    And I open the dashboard "血缘测试看板"
    Then I inspect the dashboard lineage of "血缘测试看板" containing "GMV"
    And I inspect lineage "图表血缘 · 交易周报" containing "pay_amount"
    When I subscribe to the dashboard as "血缘测试订阅" for "bob"
    And I open the "订阅与告警" tab
    And I open the list "订阅"
    Then I inspect lineage "查看血缘 · 血缘测试订阅" containing "交易周报"
    When I open the list "告警"
    And I start a new alert "血缘测试告警" on "GMV" split by "大区" when it drops more than "5" percent
    And I save the alert
    Then I inspect lineage "查看血缘 · 血缘测试告警" containing "pay_amount"
    When I open the "数据集" tab
    And I open the dataset "交易渠道日汇总"
    And I open the editor tab "数据更新"
    And I look up what a delay affects
    Then the pending graph connects both enabled jobs
