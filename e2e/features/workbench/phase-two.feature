@core @phase-two
Feature: Flexible dashboards, pivot totals and metric governance
  Scenario Outline: Publish a positioned dashboard in <theme>
    Given "sam" has shared a dashboard "布局 <theme>" filtered by "channel" with the widgets:
      | title | question |
      | 销售额 | 上周GMV |
      | 订单量 | 上周订单数 |
    And I am signed in as "sam"
    When I set the phase two theme to "<theme>"
    And I open the "看板" tab
    And I open the dashboard "布局 <theme>"
    And I start editing the dashboard
    And I move and resize a widget and create another tab
    And I share the dashboard with everyone and publish it
    Then the dashboard should be published
    And my canvas positions and tabs are restored in "<theme>"

    Examples:
      | theme |
      | light |
      | dark  |

  Scenario Outline: Recalculate and transpose groups in <theme>
    Given I am signed in as "sam"
    When I set the phase two theme to "<theme>"
    And I open the "分析" tab
    And I start a new analysis
    And I add the metric "GMV"
    And I add the row dimension "大区"
    And I add the row dimension "省份"
    And I set the column dimension "渠道"
    And I set the analysis time range to "上周"
    And I configure a fixed calculation with totals
    And I run the analysis
    And I choose the chart "交叉表"
    Then I can transpose subtotals in "<theme>"

    Examples:
      | theme |
      | light |
      | dark  |

  Scenario Outline: Manage a metric in <theme>
    Given I am signed in as "sam"
    When I set the phase two theme to "<theme>"
    And I open the "指标目录" tab
    And I open the metric "GMV"
    Then I can compare definitions and configure reviews in "<theme>"

    Examples:
      | theme |
      | light |
      | dark  |
