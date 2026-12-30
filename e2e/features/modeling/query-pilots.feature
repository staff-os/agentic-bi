@core @query-pilots
Feature: 多语言问数与受控对象查询
  Scenario: 租户管理员启用试点，分析员用已发布别名跨语言查询
    Given I am signed in as "ada"
    When I open the "数据集" tab
    And I enable the governed question pilots
    Given I am signed in as "alice"
    When I ask "GMV by area last month"
    Then I should get an answer table with the column "GMV"

  Scenario: 从对象问句核对范围，用户确认后才出现结果
    Given I have a published object for the question pilot
    And I am signed in as "alice"
    When I preview and confirm an object question in a narrow workspace
    Then I should get an answer table with the column "GMV"

  @business-chat
  Scenario: 对话中补充归属口径，确认后按每笔回款当日的片区汇总
    Given I have a certified two-period receipt history in business chat
    And I am signed in as "alice"
    When I ask "2026-01-01 至 2026-02-28 按归属片区看验收回款金额"
    Then both historical assignments are offered without querying
    When I ask "按发生时"
    And I confirm the receipt preview on a narrow screen
    Then the receipt amounts follow the move across regions
    When I ask "2026-01-01 至 2026-02-28 按归属片区看验收回款金额"
    And I pick the observation date on the new assignment card
    Then the observation date combines both receipts in the new region
