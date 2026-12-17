@core
Feature: Self-service analysis
  Anyone can build a chart and table by picking metrics, dimensions, time and
  filters, without asking a question. Analyses can be saved, shared, opened from
  an answer and added to a dashboard; every viewer sees numbers under their own
  data permissions.

  Scenario: An analyst builds GMV by region and narrows it with a filter
    Given I am signed in as "alice"
    When I open the "分析" tab
    And I start a new analysis
    And I add the metric "GMV"
    And I add the row dimension "大区"
    And I set the analysis time range to "上周"
    And I run the analysis
    Then the chart picker should suggest "柱状图"
    And the analysis table should list in any order:
      | 华东 |
    When I remember the analysis value of "华东"
    And I add the analysis filter "渠道" with the value "直播"
    And I run the analysis
    Then the analysis value of "华东" should have changed

  Scenario: Dimensions a metric's dataset lacks are unavailable, with the reason
    Given I am signed in as "ada"
    When I open the "分析" tab
    And I start a new analysis
    And I add the metric "期末库存"
    Then the field "渠道" should be unavailable because "「期末库存」的数据集「库存日快照」没有「渠道」"
    And the field "大区" should be available

  Scenario: A steward switches between stacked bars, a pivot table and a weekly line
    Given I am signed in as "sam"
    When I open the "分析" tab
    And I start a new analysis
    And I add the metric "GMV"
    And I add the row dimension "大区"
    And I set the column dimension "渠道"
    And I set the analysis time range to "上周"
    And I run the analysis
    Then the chart picker should suggest "堆叠柱状图"
    When I choose the chart "交叉表"
    Then the pivot table should have the column "直播"
    When I remove "渠道" from the analysis
    And I set the analysis grain to "周"
    And I set the analysis time range to "近 8 周"
    And I run the analysis
    Then the chart picker should suggest "折线图"

  Scenario: Clicking a bar drills down to provinces, and undo goes back
    Given I am signed in as "sam"
    When I open the "分析" tab
    And I start a new analysis
    And I add the metric "GMV"
    And I add the row dimension "大区"
    And I set the analysis time range to "上周"
    And I run the analysis
    And I pick "华东" in the chart
    And I choose "下钻到 省份" from the value menu
    Then the analysis table should list in any order:
      | 上海 |
      | 江苏 |
      | 浙江 |
    When I undo the analysis change
    Then the analysis table should list in any order:
      | 华东 |
      | 华南 |
      | 华北 |

  Scenario: A shared analysis shows each viewer their own region and can only be copied
    Given I am signed in as "alice"
    When I open the "分析" tab
    And I start a new analysis
    And I add the metric "GMV"
    And I add the row dimension "大区"
    And I set the analysis time range to "上周"
    And I run the analysis
    And I save the analysis as "E2E 各大区GMV" shared with everyone
    Then I should be told "已保存「E2E 各大区GMV」"
    Given I am signed in as "bob"
    When I open the "分析" tab
    And I open the shared analysis "E2E 各大区GMV"
    Then the analysis table should list in any order:
      | 华南 |
    And I should only be able to save the analysis as a copy

  Scenario: An answer opens in analysis and goes onto a dashboard
    Given I am signed in as "bob"
    When I ask "上周各大区GMV"
    And I open the answer in analysis
    Then the analysis table should list in any order:
      | 华南 |
    When I add the analysis to the new dashboard "E2E 分析看板"
    Then I should be told "已加入「E2E 分析看板」的草稿"
