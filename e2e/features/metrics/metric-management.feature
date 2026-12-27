@core @steward
Feature: Metric management and caliber changes
  Stewards change how a metric is calculated through a reviewed draft; a second
  steward or an admin approves it, and everyone affected is told.

  Scenario: Anyone can read a metric's definition and history
    Given I am signed in as "alice"
    When I open the "指标目录" tab
    And I open the metric "GMV"
    Then the metric definition should read "只统计 是否测试账号 等于 0"
    When I open the metric tab "版本"
    Then the version "v2" should be "当前"
    And the version "v1" should be "已停用"
    And I should not be offered to change the caliber

  @action-confirm
  Scenario: A steward's change goes live after an admin approves it, and can be rolled back
    Given I am signed in as "sam"
    When I open the "指标目录" tab
    And I open the metric "退款金额"
    And I start changing the caliber
    And I add the filter "成交渠道" "不等于" "直播"
    And I give the reason "直播退款单独核算"
    And I run the test comparison
    Then I should see the test comparison by week
    When I submit the change for review
    Then I should be told "已提交 v2 评审"
    Given I am signed in as "ada"
    When I open the "口径治理" tab
    And I inspect the governance overview
    And I review "退款金额" v2
    Then I can compare the two calibers in the queue
    And I approve the change
    Then I should be told "已批准 refund_amount@v2"
    When I open the metric details after review
    And the metric definition should read "成交渠道 不等于 直播"
    Given I am signed in as "sam"
    When I open the messages
    Then I should see the message "【指标】「退款金额」的口径已更新为 refund_amount@v2"
    When I follow "查看指标" in the message "【指标】「退款金额」的口径已更新为"
    Then the metric definition should read "成交渠道 不等于 直播"
    When I roll the metric back with the reason "试运行结束"
    Then I should be told "已回滚到 v1"
    And the metric definition should not read "直播"

  @messages
  Scenario: A rejected change goes back to its proposer, who cannot approve it themself
    Given I am signed in as "sam"
    When I open the "指标目录" tab
    And I open the metric "订单数"
    And I start changing the caliber
    And I add the filter "是否测试账号" "等于" "0"
    And I give the reason "剔除测试账号"
    And I submit the change for review
    Then I should not be offered to approve the change
    Given I am signed in as "ada"
    When I open the "口径治理" tab
    And I review "订单数" v2
    And I reject the change with the comment "先和财务对齐"
    Given I am signed in as "sam"
    When I open the messages
    Then the message "【指标】「订单数」的口径修改" should show "先和财务对齐" but not "批准"

  Scenario: A composite metric can be asked about once approved
    Given I am signed in as "sam"
    When I open the "指标目录" tab
    And I create the composite metric "客单价" with key "aov" as "gmv / order_cnt" because "周报需要客单价"
    Then the metric "客单价" should await review as a new metric
    Given I am signed in as "ada"
    When I open the "口径治理" tab
    And I review "客单价" v1
    And I approve the change
    Given I am signed in as "alice"
    When I ask "上周各大区客单价"
    Then I should get an answer table with the column "客单价"
    And the answer should be computed from "aov@v1"
