@core @phase-four
Feature: Enterprise integration and mobile use
  Scenario Outline: Read a report and jump to dashboard data on a phone in <theme>
    Given "sam" has shared a dashboard "移动总览 <theme>" filtered by "channel" with the widgets:
      | title    | question        |
      | 各大区GMV | 上周各大区的GMV |
      | 上周GMV   | 上周GMV        |
    And I am signed in as "sam"
    When I use the phone layout in "<theme>"
    And I ask "上周各大区GMV"
    Then I can switch between the mobile report and the conversation in "<theme>"
    When I use the phone navigation to view dashboards
    And I open the dashboard "移动总览 <theme>"
    Then the widget "上周GMV" should show a figure
    And I can jump to a dashboard widget in "<theme>"

    Examples:
      | theme |
      | light |
      | dark  |

  @permissions
  Scenario: A different administrator approves a user's department membership
    Given I am signed in as "ada"
    When I open the "数据权限" tab
    And I open the permission tab "用户与用户组"
    And I create the user group "第四阶段运营" with the member "sam" and the attribute "area" = "华南"
    Then I should be told "已保存用户组「第四阶段运营」"
    Given I am signed in as "alice"
    When I request membership of "第四阶段运营"
    Given I am signed in as "ada"
    When I open the "数据权限" tab
    And I open the permission tab "用户与用户组"
    And I approve the application for "第四阶段运营"
    Then the user "alice" should have "area：华南" from "用户组"
