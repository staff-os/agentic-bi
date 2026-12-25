@core @settlement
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

  Scenario: A caliber stated in conversation needs a second steward
    Given I am signed in as "bob"
    When I ask "以后支付转化率都不含线下渠道"
    Then I should be told the proposal awaits a data steward
    Given I am signed in as "sam"
    When I open the "口径治理" tab
    And I confirm the card "支付转化率 口径剔除"
    Then the card "支付转化率 口径剔除" should be "评审中"
    And I should not be offered to approve the card "支付转化率 口径剔除"
    Given I am signed in as "ada"
    When I open the "口径治理" tab
    And I approve the card "支付转化率 口径剔除"
    Then the card "支付转化率 口径剔除" should be "已生效"
    When I roll back the card "支付转化率 口径剔除"
    Then the card "支付转化率 口径剔除" should be "已回滚"

  Scenario: A caliber that no verified question covers says nothing was compared
    Given I am signed in as "sam"
    When I ask "以后期末库存都不含华东"
    Then I should be told the proposal awaits a data steward
    When I open the "口径治理" tab
    And I confirm the card "期末库存 口径剔除"
    Then the card "期末库存 口径剔除" should be "评审中"
    And the card "期末库存 口径剔除" should say that nothing was compared
    Given I am signed in as "ada"
    When I open the "口径治理" tab
    And I approve the card "期末库存 口径剔除"
    Then the card "期末库存 口径剔除" should be "已生效"
    When I roll back the card "期末库存 口径剔除"
    Then the card "期末库存 口径剔除" should be "已回滚"

  Scenario: Analysts cannot open the steward queue
    Given I am signed in as "alice"
    When I open the "口径治理" tab
    Then I should be refused access to the steward queue

  Scenario: The catalog hides domains the user cannot see
    Given I am signed in as "alice"
    When I open the "指标目录" tab
    Then I should see the metric "GMV" in the catalog
    And I should not see the metric "库存" in the catalog
