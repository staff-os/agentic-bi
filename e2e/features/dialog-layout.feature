@core @dialog-layout
Feature: Dialogs for creating and editing records
  Scenario Outline: A long form keeps its actions visible in <theme>
    Given the account "qa.report.<theme>" named "华东大区销售中心经营报表审核负责人" is in use
    And I am signed in as "alice"
    When I open the "订阅与告警" tab
    And I use the dialog appearance "<theme>"
    And I start a new alert "<name>" on "GMV" split by "大区" when it drops more than "5" percent
    Then the dialog "新建告警" keeps "保存" visible while scrolling
    When I save the alert
    And I edit the alert "<name>"
    Then the dialog "编辑告警" keeps "保存" visible while scrolling
    And cancelling the alert editor preserves "<name>"

    Examples:
      | theme | name           |
      | light | 销售额周环比预警 |
      | dark  | 大区销售额变动提醒 |

  Scenario: A short form can be submitted from the keyboard
    Given I am signed in as "alice"
    When I open the "看板" tab
    Then I can create a dashboard named "门店经营概览" using Enter
