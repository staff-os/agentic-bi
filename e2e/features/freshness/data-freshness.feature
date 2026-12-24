@core @freshness
Feature: Data freshness
  Every published dataset is checked for the latest day its data reaches, against the update time
  it declares. Answers and widgets say how current their numbers are, pipelines report loads so
  cached results are dropped at once, and data sources can sync their structure every day.

  Scenario: A steward sees how current a dataset is and marks it updated
    Given I am signed in as "sam"
    When I open the "数据集" tab
    Then the dataset "交易渠道日汇总" should have data up to "12-14"
    When I open the dataset "交易渠道日汇总"
    And I open the editor tab "数据更新"
    Then the dataset freshness should be "正常" with data up to "2026-12-14"
    And the update rule should read "每天 06:00 后应包含昨天的数据"
    And the notification call for "ds_trade" should be shown
    When I mark the dataset as updated
    Then I should be told cached results were dropped

  Scenario: Answers say how current their data is
    Given I am signed in as "alice"
    When I ask "上周各大区GMV"
    Then I should get an answer table with the column "GMV"
    And the answer should say the data is up to "12-14"

  Scenario: A steward schedules a daily sync for a connected source
    Given I am signed in as "sam"
    And a data source "同步测试库" with key "e2e_sync" connected to "warehouse"
    When I turn on the daily sync at "04:30"
    Then the daily sync should be on at "04:30"

  Scenario: New alerts wait for their data by default
    Given I am signed in as "alice"
    When I open the "订阅与告警" tab
    And I open the new alert dialog
    Then the alert should wait up to "4 小时" for its data

  Scenario: A steward declares an hourly update by partition column
    Given I am signed in as "sam"
    When I open the "数据集" tab
    And I create a dataset "小时流量" with key "e2e_hour" from the table "fct_traffic_di"
    And I open the editor tab "数据更新"
    And I declare an update every hour within "08:00" and "22:00"
    Then the update rule should read "每天 08:00-22:00 产生数据，应包含 1 小时前的数据"
    When I check freshness by the partition column "dt"
    Then the update rule should read "（按分区列 dt 检查）"
    And the page should have no "AA" accessibility violations

  Scenario: A steward sees what a late dataset would affect
    Given I am signed in as "sam"
    When I open the "数据集" tab
    And I open the dataset "交易渠道日汇总"
    And I open the editor tab "数据更新"
    And I look up what a delay affects
    Then the affected metrics should include "GMV"
    And the page should have no "AA" accessibility violations

  Scenario: A steward checks the quality of a dataset
    Given I am signed in as "sam"
    When I open the "数据集" tab
    And I open the dataset "交易渠道日汇总"
    And I open the editor tab "数据更新"
    And I check "支付金额（元）" for missing values and "成交渠道" as the key
    Then the quality check "主键（成交渠道）" should be "未通过"
    And the quality check "支付金额（元）的空值率" should be "通过"
    And the page should have no "AA" accessibility violations
    Then I inspect lineage "查看成交渠道影响 · channel" containing "交易渠道日汇总"
    When I turn the quality checks off
    Then I should be told the quality checks were saved
