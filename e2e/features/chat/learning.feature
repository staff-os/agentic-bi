@learning @core
Feature: Learning from explicit corrections without silently publishing
  Scenario: Two sessions lead to a proposal, independent approval and a new wording
    Given I am signed in as "sam"
    When I ask "上周仓底数"
    And I correct the business phrase "仓底数" to stock with consent
    And I start a new conversation
    And I ask "昨天仓底数"
    Then I should see a clarification without the learned hint
    When I open the "口径治理" tab
    And I open the governance section "业务概念"
    And I accept the generated suggestion for "仓底数"
    Then my concept replay is ready for another steward
    Given I am signed in as "ada"
    When I open the "口径治理" tab
    And I open the governance section "业务概念"
    And I approve the learned stock term "仓底数"
    Given I am signed in as "sam"
    When I open the "问数" tab
    And I ask "上月各大区仓底数"
    Then I confirm the learned stock term
    And I should get an answer table with the column "期末库存"
    And I should get an answer table with the column "大区"
    When I start a new conversation
    And I ask "上月仓底数金额"
    Then I should not see stock units for the amount

  Scenario: An answer correction can be withdrawn before it becomes a shared definition
    Given I am signed in as "sam"
    When I ask "上周销售额"
    Then I should get an answer table with the column "GMV"
    When I rate the answer down because "指标不对" with "仅用于测试纠正撤回"
    Then I should be thanked for the feedback
    When I submit and withdraw a metric correction for the answer
    Then the original result remains unchanged
