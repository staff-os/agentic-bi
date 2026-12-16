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
