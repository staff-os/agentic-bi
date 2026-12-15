@core
Feature: Settling knowledge from conversations
  Definitions stated in conversation become proposals; only a data steward makes them live.

  Scenario: An analyst's alias goes live after a steward confirms it
    Given I am signed in as "bob"
    When I ask "华东一区就是华东"
    Then I should be told the proposal awaits a data steward
    Given I am signed in as "sam"
    When I open the "口径治理" tab
    And I confirm the card "大区「华东」新增别名「华东一区」"
    Then the card "大区「华东」新增别名「华东一区」" should be "已生效"

  Scenario: Analysts cannot open the steward queue
    Given I am signed in as "alice"
    When I open the "口径治理" tab
    Then I should be refused access to the steward queue

  Scenario: The catalog hides domains the user cannot see
    Given I am signed in as "alice"
    When I open the "指标目录" tab
    Then I should see the metric "GMV" in the catalog
    And I should not see the metric "库存" in the catalog
