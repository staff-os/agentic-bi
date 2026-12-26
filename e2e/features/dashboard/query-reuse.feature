@core @query-reuse
Feature: Preserve calculations when reusing a query

  Scenario: Renaming a table keeps its subset denominator and exact dates
    Given "alice" has a draft dashboard "E2E 保留原始计算" with a fixed-period share table
    And I am signed in as "alice"
    When I open the "看板" tab
    And I open the dashboard "E2E 保留原始计算"
    And I rename the protected share table to "渠道金额占比"
    Then "alice" should see the original calculation under "渠道金额占比" on "E2E 保留原始计算"

  Scenario: A changed metric cannot be saved under an answer's definition
    Given I am signed in as "alice"
    When I ask "上周GMV"
    Then I should get an answer table with the column "GMV"
    When I set an alert from the answer
    And I name the alert "E2E 阻止改写口径"
    Then switching to an unrelated metric should require a new alert
