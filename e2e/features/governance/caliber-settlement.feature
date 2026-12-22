@core
Feature: Settling knowledge from conversations
  Definitions stated in conversation become proposals; only a data steward makes them live.

  @semantic-proposal
  Scenario: An analyst's alias goes live after a steward checks and confirms it
    Given I am signed in as "bob"
    When I ask "华东一区就是华东"
    Then I should be told the proposal awaits a data steward
    Given I am signed in as "sam"
    When I open the "口径治理" tab
    And I check the card "大区「华东」新增别名「华东一区」"
    Then the page should have no "AA" accessibility violations
    When I confirm the card "大区「华东」新增别名「华东一区」" because "业务方确认的叫法"
    Then the card "大区「华东」新增别名「华东一区」" should be "已生效"

  @semantic-proposal
  Scenario: A word that already means something else cannot become an alias
    Given I am signed in as "alice"
    When I ask "渠道就是直播"
    Then I should be told the proposal awaits a data steward
    Given I am signed in as "sam"
    When I open the "口径治理" tab
    And I check the card "新增别名「渠道」"
    Then the card "新增别名「渠道」" should be blocked because "已经用于"
    And the page should have no "AA" accessibility violations
    When I reject the card "新增别名「渠道」"
    Then the card "新增别名「渠道」" should be "已驳回"

  @semantic-proposal
  Scenario: A caliber change from a conversation goes through metric review
    Given I am signed in as "alice"
    When I ask "以后支付转化率都不含线下渠道"
    Then I should be told the proposal awaits a data steward
    Given I am signed in as "sam"
    When I open the "口径治理" tab
    And I send the card "支付转化率 口径剔除" to metric review
    Then the card "支付转化率 口径剔除" should be "指标评审中"
    And the card "支付转化率 口径剔除" should open the caliber "pay_cvr@v3" of "支付转化率"
    When I delete the caliber draft v3
    And I open the "口径治理" tab
    Then the card "支付转化率 口径剔除" should be "已驳回"

  Scenario: Analysts cannot open the steward queue
    Given I am signed in as "alice"
    When I open the "口径治理" tab
    Then I should be refused access to the steward queue

  Scenario: The catalog hides domains the user cannot see
    Given I am signed in as "alice"
    When I open the "指标目录" tab
    Then I should see the metric "GMV" in the catalog
    And I should not see the metric "库存" in the catalog

  @semantic-words
  Scenario: A word users keep explaining becomes a card, works once confirmed and can be taken back
    Given I am signed in as "alice"
    When I ask "昨天流水额是多少"
    Then I should be asked which metric I mean
    When I explain it by picking "GMV"
    And I start a new conversation
    And I ask "昨天流水额是多少"
    Then I should be asked which metric I mean
    When I explain it by picking "GMV"
    Given I am signed in as "bob"
    When I ask "昨天流水额是多少"
    Then I should be asked which metric I mean
    When I explain it by picking "GMV"
    Given I am signed in as "sam"
    When the card "指标「GMV」新增同义词「流水额」" has been suggested
    And I check the card "指标「GMV」新增同义词「流水额」"
    And I confirm the word card "指标「GMV」新增同义词「流水额」"
    Then the word "流水额" should be in use for "指标「GMV」"
    And the page should have no "AA" accessibility violations
    Given I am signed in as "bob"
    When I start a new conversation
    And I ask "昨天流水额是多少"
    Then I should get an answer table with the column "GMV"
    Given I am signed in as "sam"
    When I open the "口径治理" tab
    And I take back the word "流水额"
    Then the card "指标「GMV」新增同义词「流水额」" should be "已撤销"
    Given I am signed in as "bob"
    When I start a new conversation
    And I ask "昨天流水额是多少"
    Then I should be asked which metric I mean

  @usage-rules
  Scenario: A steward's warning goes with the figures and a block explains itself
    Given I am signed in as "sam"
    When I open the "口径治理" tab
    And I add the usage rule "退款金额按退款完成日统计，近三天不完整" at level "提醒" for the metric "退款金额"
    Then the page should have no "AA" accessibility violations
    Given I am signed in as "bob"
    When I ask "上周退款金额"
    Then the answer should warn "退款金额按退款完成日统计，近三天不完整"
    Given I am signed in as "sam"
    When I open the "口径治理" tab
    And I change the usage rule "退款金额按退款完成日统计，近三天不完整" to level "拦截"
    Given I am signed in as "bob"
    When I start a new conversation
    And I ask "上周退款金额"
    Then I should be told "退款金额按退款完成日统计，近三天不完整" instead of a figure
    Given I am signed in as "sam"
    When I open the "口径治理" tab
    And I delete the usage rule "退款金额按退款完成日统计，近三天不完整"
    Given I am signed in as "bob"
    When I start a new conversation
    And I ask "上周退款金额"
    Then I should get an answer table with the column "退款金额"
