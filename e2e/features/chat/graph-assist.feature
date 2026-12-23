@core @graph-assist
Feature: Suggest only metrics that support every stated condition
  Scenario: Values count as conditions and a suggested metric can be queried
    Given I am signed in as "sam"
    When I ask "上周华东直播怎么样"
    Then the clarification says "支持「大区」「渠道」"
    And the clarification offers "GMV" but not "期末库存"
    When I pick the suggested metric "GMV"
    Then I should get an answer table with the column "GMV"

  Scenario: Conditions that no metric shares are explained
    Given I am signed in as "sam"
    When I ask "按渠道和品类看一下"
    Then the clarification says "没有指标能同时支持"
    And the clarification says "「期末库存」支持「品类」"

  Scenario: A metric the user may not see is neither offered nor named
    Given I am signed in as "alice"
    When I ask "按渠道和品类看一下"
    Then the clarification never mentions "期末库存"
