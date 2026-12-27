@core @delete-confirm
Feature: Confirm deletion of saved items
  Scenario: Delete a saved question without removing its conversation
    Given I am signed in as "sam"
    When I ask "上周华南GMV"
    And I save the answer's question
    Then I should be told it was saved as "上周华南的GMV"
    When I start a new conversation
    And I delete the saved question "上周华南的GMV"
    Then the history should list "上周华南GMV"

  Scenario: A shared analysis warns about other viewers
    Given I am signed in as "alice"
    When I open the "分析" tab
    And I start a new analysis
    And I add the metric "GMV"
    And I add the row dimension "大区"
    And I set the analysis time range to "上周"
    And I run the analysis
    And I save the analysis as "临时共享分析" shared with everyone
    Then I should be told "已保存「临时共享分析」"
    When I delete the shared analysis "临时共享分析"

  Scenario: Removing a dashboard warns about its history
    Given I am signed in as "alice"
    When I ask "上周各大区GMV"
    And I add the answer to a new dashboard "临时经营看板" as the widget "各大区GMV"
    And I open the dashboard from the answer
    Then I can delete the dashboard "临时经营看板" with its history

  Scenario: Delete a draft dataset
    Given I am signed in as "sam"
    When I open the "数据集" tab
    And I create a dataset "临时流量数据集" with key "e2e_delete_traffic" from the table "fct_traffic_di"
    Then I can delete the draft dataset "临时流量数据集"

  Scenario: Confirm the version of the caliber draft
    Given I am signed in as "sam"
    When I open the "指标目录" tab
    And I open the metric "GMV"
    And I start changing the caliber
    And I give the reason "核对草稿版本"
    Then I can save and delete the caliber draft of "GMV"

  @permissions
  Scenario: Deleting a group explains the loss of access
    Given I am signed in as "ada"
    When I open the "数据权限" tab
    And I open the permission tab "用户与用户组"
    And I create the user group "临时支援" with the member "alice" and the attribute "area" = "华南"
    Then I should be told "已保存用户组「临时支援」"
    And I can delete the group "临时支援" after checking the impact

  Scenario: Delete an alert after checking what happens to its messages
    Given I am signed in as "alice"
    When I open the "订阅与告警" tab
    And I start a new alert "临时波动告警" on "GMV" split by "大区" when it drops more than "5" percent
    And I save the alert
    Then I can delete the monitor "临时波动告警" from "告警"

  Scenario: Delete a subscription after checking what happens to its messages
    Given "sam" has shared a dashboard "临时销售报表" filtered by "channel" with the widgets:
      | title    | question       |
      | 各大区GMV | 上周各大区的GMV |
    And I am signed in as "alice"
    When I open the "看板" tab
    And I open the dashboard "临时销售报表"
    And I subscribe to the dashboard as "临时报表订阅" for "bob"
    Then I should be told "已订阅「临时报表订阅」"
    When I open the "订阅与告警" tab
    And I open the list "订阅"
    Then I can delete the monitor "临时报表订阅" from "订阅"
