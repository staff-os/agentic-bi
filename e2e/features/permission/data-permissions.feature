@core @permissions
Feature: Data permissions
  Platform administrators decide who sees which rows and columns: user groups and personal
  grants widen a user's attributes, dataset rules narrow the rows, and sensitive columns are
  masked. A preview shows what any user sees before they ask.

  Scenario: Only administrators manage data permissions
    Given I am signed in as "sam"
    Then I should not see the tab "数据权限"
    Given I am signed in as "ada"
    Then I should see the tab "数据权限"

  @action-confirm
  Scenario: Only confirmed discards reset the permission editor
    Given I am signed in as "ada"
    When I open the "数据权限" tab
    And I open the dataset permissions of "交易渠道日汇总"
    And I turn on the dataset row permissions
    Then the permission editor should keep changes until I confirm discarding them

  Scenario: A user group widens what its members see
    Given I am signed in as "ada"
    When I open the "数据权限" tab
    And I open the permission tab "用户与用户组"
    And I create the user group "华南支援" with the member "alice" and the attribute "area" = "华南"
    Then I should be told "已保存用户组「华南支援」"
    And the user "alice" should have "area：华南" from "用户组"
    Given I am signed in as "alice"
    When I ask "上周各大区GMV"
    Then I should get an answer table with the column "GMV"
    And the answer should contain the rows in any order:
      | 华东 |
      | 华南 |

  Scenario: A dataset rule narrows the rows and a sensitive column is masked
    Given I am signed in as "ada"
    When I open the "数据权限" tab
    And I open the dataset permissions of "交易渠道日汇总"
    And I turn on the dataset row permissions
    And I add the row rule "只看直播" for "bob" where "渠道" is "直播"
    And I mask the field "当日最大买家手机号（敏感）" keeping its ends
    And I save the dataset permissions
    Then I should be told "已保存"
    When I preview the permissions of "bob" in "交易渠道日汇总"
    Then the explanation should say "命中规则「只看直播」（点名适用）：渠道 属于 直播"
    And the field "当日最大买家手机号（敏感）" should be "脱敏"
    When I preview the rows as that user
    Then every row should have "直播" in the column "channel"
    And every value in the column "top_buyer_phone" should be masked
    Given I am signed in as "bob"
    When I ask "上周各渠道GMV"
    Then I should get an answer table with the column "GMV"
    And the answer should only contain the rows:
      | 直播 |

  Scenario: A restricting rule takes a value away from everyone
    Given I am signed in as "ada"
    When I open the "数据权限" tab
    And I open the dataset permissions of "交易渠道日汇总"
    And I turn on the dataset row permissions
    And I show everyone all rows unless a rule applies
    And I add the restricting rule "不看直播" for "bob" where "渠道" is not "直播"
    And I save the dataset permissions
    Then I should be told "已保存"
    When I preview the permissions of "bob" in "交易渠道日汇总"
    Then the explanation should say "命中限制规则「不看直播」（点名适用）：渠道 不属于 直播"
    Given I am signed in as "bob"
    When I ask "上周各渠道GMV"
    Then I should get an answer table with the column "GMV"
    And the answer should contain the rows in any order:
      | 搜索 |
      | 推荐 |
      | 线下 |

  Scenario: Only chosen people take data out of the platform
    Given "sam" has shared a dashboard "E2E 导出权限" filtered by "area" with the widgets:
      | title     | question        |
      | 各大区GMV | 上周各大区的GMV |
    And I am signed in as "ada"
    When I open the "数据权限" tab
    And I open the permission tab "用户与用户组"
    And I limit exporting to "sam"
    Then I should be told "导出权限已保存"
    Given I am signed in as "alice"
    When I open the "看板" tab
    And I open the dashboard "E2E 导出权限"
    Then exporting the dashboard should be refused with "你没有导出权限"
    Given I am signed in as "sam"
    When I open the "看板" tab
    And I open the dashboard "E2E 导出权限"
    And I export the dashboard to Excel
    Then a file named like "E2E 导出权限_*.xlsx" should be downloaded
