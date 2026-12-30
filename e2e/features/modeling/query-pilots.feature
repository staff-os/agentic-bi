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
