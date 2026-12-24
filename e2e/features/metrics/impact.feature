@core @impact
Feature: 发布前影响核验
  Scenario Outline: 在数据集查看当前引用并筛选问句
    Given "sam" has shared a dashboard "<board>" filtered by "channel" with the widgets:
      | title | question |
      | 成交额 | 上周GMV   |
    And I am signed in as "sam"
    When I open the "数据集" tab
    And I open the dataset "交易渠道日汇总"
    Then I can filter dataset references in "<theme>" for "<board>"

    Examples:
      | theme | board    |
      | light | 交易趋势日报 |
      | dark  | 交易趋势周报 |

  Scenario: 从字段和指标追踪已发布血缘
    Given I am signed in as "sam"
    When I open the "数据集" tab
    And I open the dataset "交易渠道日汇总"
    And I open the editor tab "字段"
    Then I can inspect the impact of the payment field
    When I open the "指标目录" tab
    And I open the metric "GMV"
    And I open the metric tab "影响分析"
    Then I can trace GMV to its sources

  Scenario Outline: 评审人只试编译受影响的查询，不切换默认口径
    Given I am signed in as "ada"
    When I inspect a proposed conversion definition in "<theme>"
    Then the published conversion definition should be unchanged

    Examples:
      | theme |
      | light |
      | dark  |
