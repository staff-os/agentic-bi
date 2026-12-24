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

  @snapshot-refresh
  Scenario: A scheduled snapshot refresh updates the data and reports a failure once
    Given I am signed in as "sam"
    And a local service provides the external snapshot "门店库存快照" with the amount "17"
    When I import the external snapshot "门店库存快照" of type "REST API"
    Then the snapshot preview should show "17"
    When the external service provides the amount "38"
    Then "门店库存快照" should be refreshed automatically
    And the snapshot preview should show "38"
    When the external service stops working
    Then "门店库存快照" should report repeated refresh failures
    And the snapshot preview should show "38"
    And I should have one message about "门店库存快照" that opens the data source

  @snapshot-refresh
  Scenario: A merged snapshot takes only the changes and can be checked in full
    Given I am signed in as "sam"
    And a local service provides the external snapshot "仓库订单快照" with the amount "17"
    When I import the external snapshot "仓库订单快照" of type "REST API"
    Then the snapshot progress should say "共 2 行"
    When the external service provides the amount "38"
    And I press "刷新外部快照" for the snapshot
    Then the snapshot progress should say "最近一次变化 1 行"
    And the snapshot preview should show "38"
    When I press "全量核对" for the snapshot
    Then the snapshot progress should say "没有遗漏"
    And the page should have no "AA" accessibility violations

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
    And "alice" should have temporary access to "第四阶段运营"
    When I take back the temporary access of "alice" to "第四阶段运营"
    Then "alice" should have no temporary access to "第四阶段运营"
