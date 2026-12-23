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

  Scenario: Calculated fields on a dashboard follow each viewer's permissions
    Given I am signed in as "sam"
    When I open the "分析" tab
    And I start a new analysis
    And I add the metric "GMV"
    And I add the row dimension "大区"
    And I add the row dimension "渠道"
    And I set the analysis time range to "上周"
    And I add the calculated field "大区内占比" as "组内占比" by "大区"
    And I add the calculated field "总排名" as "降序排名"
    And I run the analysis
    And I add the analysis to the new dashboard "E2E 计算字段" as the widget "渠道占比"
    And I open the dashboard from the answer
    Then the widget "渠道占比" only lets me change its presentation
    When I set the dashboard filters to time "上周" and the dimension "渠道"
    And I share the dashboard with everyone and publish it
    Then the dashboard should be published
    And the shares "大区内占比" in the widget "渠道占比" add up to 100% in each of "华东、华南、华北"
    When I export the dashboard to Excel
    Then a file named like "E2E 计算字段_*.xlsx" should be downloaded
    When I filter "渠道" to "直播"
    Then every "大区内占比" in the widget "渠道占比" should be "100.00%"
    When I reset the dashboard filters
    And I click "华东" in the widget "渠道占比"
    And I choose "下钻到 省份"
    Then the widget "渠道占比" should explain "下钻后不再按「大区」展示，计算字段「大区内占比」暂不显示，返回上一层后恢复"
    And the widget "渠道占比" should have the column "总排名" but not "大区内占比"
    When I go back to "大区：全部" in the widget "渠道占比"
    Then the shares "大区内占比" in the widget "渠道占比" add up to 100% in each of "华东、华南、华北"
    Given I am signed in as "alice"
    When I open the "看板" tab
    And I open the dashboard "E2E 计算字段"
    Then the shares "大区内占比" in the widget "渠道占比" add up to 100% in each of "华东"
    And I note the ranked rows of the widget "渠道占比"
    Given I am signed in as "bob"
    When I open the "看板" tab
    And I open the dashboard "E2E 计算字段"
    Then the shares "大区内占比" in the widget "渠道占比" add up to 100% in each of "华南"
    And the ranked rows of the widget "渠道占比" should differ from the noted ones

  Scenario: Running totals become a line and rankings become ordered bars
    Given I am signed in as "sam"
    When I open the "分析" tab
    And I start a new analysis
    And I add the metric "GMV"
    And I set the analysis time range to "上周"
    And I set the analysis grain to "日"
    And I add the calculated field "累计GMV" as "累计求和"
    And I run the analysis
    Then the analysis chart should draw "累计GMV"
    When I add the calculated chart to the new dashboard "E2E 累计" as the widget "累计走势"
    And I open the dashboard from the answer
    Then the widget "累计走势" should draw "累计GMV"
    When I open the "分析" tab
    And I start a new analysis
    And I add the metric "GMV"
    And I add the row dimension "渠道"
    And I set the analysis time range to "上周"
    And I add the calculated field "渠道排名" as "降序排名"
    And I run the analysis
    And I add the calculated chart to the new dashboard "E2E 排名" as the widget "渠道名次"
    And I open the dashboard from the answer
    Then the bars of the widget "渠道名次" should be numbered from the top
    And the page should have no "AA" accessibility violations

  Scenario: A crosstab on a dashboard recomputes its totals for each viewer
    Given I am signed in as "sam"
    When I open the "分析" tab
    And I start a new analysis
    And I add the metric "GMV"
    And I add the row dimension "大区"
    And I add the row dimension "省份"
    And I set the column dimension "渠道"
    And I set the analysis time range to "上周"
    And I ask the analysis for totals
    And I run the analysis
    And I choose the chart "交叉表"
    And I add the crosstab to the new dashboard "E2E 交叉表" as the widget "渠道交叉表"
    And I open the dashboard from the answer
    And I set the dashboard filters to time "上周" and the dimension "渠道"
    And I share the dashboard with everyone and publish it
    Then the dashboard should be published
    And the crosstab "渠道交叉表" should have the lines "华东 小计、华南 小计、华北 小计、合计"
    When I export the dashboard to Excel
    Then a file named like "E2E 交叉表_*.xlsx" should be downloaded
    And the CSV of the crosstab "渠道交叉表" matches what is shown
    When I filter "渠道" to "直播"
    Then the crosstab "渠道交叉表" should only have the columns "直播、合计"
    Given I am signed in as "alice"
    When I open the "看板" tab
    And I open the dashboard "E2E 交叉表"
    Then the crosstab "渠道交叉表" should have the lines "华东 小计、合计"
    And the subtotal and the total of the crosstab "渠道交叉表" are the same
    And the page should have no "AA" accessibility violations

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
