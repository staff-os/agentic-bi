@sql-rules
Feature: Adopt business rules from production SQL
  A steward pastes a production SELECT. Joins, metrics and their conditions go
  into the draft only when they can be expressed without changing the numbers.

  @core
  Scenario: Joins and metrics with their conditions are adopted and published
    Given I am signed in as "sam"
    When I open the "数据集" tab
    And I create a dataset "SQL规则测试" with key "sql_rules" from the table "fct_traffic_di"
    And I extract the rules of this SQL:
      """
      SELECT SUM(f.page_view) AS sql_east_views, COUNT(*) AS sql_rows
      FROM fct_traffic_di f
      LEFT JOIN dim_region r ON f.region_code = r.region_code
      WHERE f.dt >= '2026-01-01' AND r.area = '华东'
      """
    And I leave the join out and adopt the rest
    Then the rules should be refused because "表 dim_region 不在当前数据集中，请先关联"
    When I adopt the join as well
    Then the draft should have the metric "sql_east_views" with the condition "华东"
    When I publish the dataset
    Then the dataset should be published

  @query-diff
  Scenario: A repeated edit is followed up and reappears when it happens again
    Given I am signed in as "sam"
    When I ask "上周各大区GMV"
    And I open the answer in analysis
    And I add the analysis filter "渠道" with the value "直播"
    And I run the analysis
    Then the edit on "GMV" should be listed for follow-up with the advice "修改口径"
    When I mark the edit on "GMV" as handled
    Then the edit should be in the handled list and can be restored
    And I can open the metric "GMV" from the edit
