@core @chat-actions
Feature: What to do with an answer
  An answer about one metric becomes an alert in one step, saying which of its conditions an alert
  cannot hold. An attribution report can be saved as a file that shows no more than its reader may
  see. Earlier conversations are found by title or by what was asked, by their owner only.

  Scenario: Set an alert from an answer
    Given I am signed in as "alice"
    When I ask "上周华东各省份GMV"
    Then I should get an answer table with the column "GMV"
    When I set an alert from the answer
    Then the alert dialog should watch "GMV" every week
    And the alert dialog should be limited to "大区" "华东" and split by "省份"
    And the alert dialog should carry over everything
    When I name the alert "E2E 回答告警"
    And I save the alert
    Then the answer should say the alert "E2E 回答告警" was created
    When I follow the answer's new alert
    Then the alert "E2E 回答告警" should read "周环比"

  Scenario: Conditions an alert cannot hold are listed, not silently lost
    Given I am signed in as "alice"
    When I ask "12月1日到12月7日除华东外GMV超过1万的省份"
    Then I should get an answer table with the column "GMV"
    When I set an alert from the answer
    Then the alert dialog should say it leaves out:
      | 大区不含华东 |
      | 数值条件     |
      | 时间「       |

  Scenario: Answers about two metrics offer no alert
    Given I am signed in as "alice"
    When I ask "上周各大区GMV和订单数"
    Then I should get an answer table with the column "订单数"
    And the answer should not offer an alert

  Scenario: Viewers are not offered an alert
    Given I am signed in as "guest"
    When I ask "上周各大区订单数"
    Then I should get an answer table with the column "订单数"
    And the answer should not offer an alert

  Scenario Outline: Save an attribution report as a file
    Given I am signed in as "<user>"
    When I ask "为什么上周华东GMV下滑了"
    Then I should see an analysis plan running automatically
    Then I should see a report whose conclusion mentions "直播推流平台故障"
    And the report should be reviewed with credibility shown
    When I download the report
    Then a file named like "*.md" should be downloaded
    And the file should contain:
      | 直播推流平台故障           |
      | ## 时间范围                |
      | 2026-12-07 至 2026-12-13 |
      | ## 指标口径                |
      | ## 数据来源                |
      | 交易渠道日汇总             |
    And the file should <sql> SQL

    Examples:
      | user  | sql         |
      | alice | not contain |
      | sam   | contain     |

  Scenario: Find a conversation by its title or a question, but never someone else's
    Given I am signed in as "alice"
    When I ask "上周华南GMV"
    Then I should get an answer table with the column "GMV"
    When I ask "上周华北各渠道的订单数"
    Then I should get an answer table with the column "订单数"
    When I rename the open conversation to "搜索验收 100% 甲"
    And I start a new conversation
    And I search my conversations for "100% 甲"
    Then the history should list "搜索验收 100% 甲"
    When I search my conversations for "华北各渠道的"
    Then the history should list "搜索验收 100% 甲"
    And the history should list "上周华北各渠道的订单数"
    When I open the conversation "搜索验收 100% 甲" from the results
    Then the conversation should be open with the question "上周华北各渠道的订单数"
    When I search my conversations for "验收_100"
    Then no conversation should be found
    Given I am signed in as "bob"
    When I search my conversations for "搜索验收"
    Then no conversation should be found
    When I clear the conversation search
    Then the conversation search should say nothing

  Scenario: Clearing a search keeps the current conversation and only the next Escape closes the drawer
    Given I am signed in as "alice"
    When I ask "上周华南GMV"
    Then I should get an answer table with the column "GMV"
    When I rename the open conversation to "清空后保留当前会话"
    And I search my conversations for "找不到的搜索清空验收"
    Then no conversation should be found
    When I click the clear conversation search button
    Then the empty search should have focus with "清空后保留当前会话" still selected
    When I use the phone layout in "light"
    And I open the phone navigation drawer
    And I search my conversations for "找不到的搜索清空验收"
    Then no conversation should be found
    When I press "Escape"
    Then the empty search should have focus with "清空后保留当前会话" still selected
    When I press "Escape"
    Then the phone navigation drawer should be closed
    And the conversation should be open with the question "上周华南GMV"

  Scenario: Clear a search and reach messages in a short landscape drawer
    Given I am signed in as "alice"
    When I ask "上周华南GMV"
    Then I should get an answer table with the column "GMV"
    When I rename the open conversation to "横屏清空后保留当前会话"
    And I use the landscape phone layout
    And I open the phone navigation drawer
    And I search my conversations for "找不到的搜索清空验收"
    Then no conversation should be found
    When I click the clear conversation search button
    Then the empty search should have focus with "横屏清空后保留当前会话" still selected
    When I scroll to the messages button in the drawer
    And I open the messages
    Then the phone navigation drawer should be closed
