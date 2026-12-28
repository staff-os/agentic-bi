@core @form-controls
Feature: Consistent controls in forms
  Scenario Outline: Use the same keyboard controls and field sizes in <theme>
    Given I am signed in as "ada"
    When I open the "账号管理" tab
    And I use the dialog appearance "<theme>"
    Then the account form shows validation and keyboard selection in "<theme>"
    When I open the "订阅与告警" tab
    And I start a new alert "大区销售额预警" on "GMV" split by "大区" when it drops more than "5" percent
    Then the alert form supports keyboard navigation and narrow screens in "<theme>"

    Examples:
      | theme     |
      | light     |
      | dark      |
      | blue-nssa |
