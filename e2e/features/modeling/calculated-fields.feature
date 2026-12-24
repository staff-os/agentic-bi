@core
Feature: Calculated and group fields
  Data stewards add fields the warehouse does not have: an expression over other fields, or another
  field's values put into groups. Metrics can use them, and once published they can be asked about.

  @lineage-center
  Scenario: A steward adds a calculated field and a group field, publishes and asks about them
    Given I am signed in as "sam"
    When I open the "数据集" tab
    And I create a dataset "流量计算" with key "e2e_calc" from the table "fct_traffic_di"
    And I open the editor tab "字段"
    And I start a calculated field "有效访客数" with key "engaged" and the expression "[访客] - [跳出访客数]"
    And I check the expression
    Then the expression check should fail with "第 1 个字符：未知字段「访客」"
    When I change the expression to "[访客数] - [跳出访客数]"
    And I check the expression
    Then the expression check should pass with the type "数字"
    When I save the field
    Then the field "engaged" should be marked "计算" and computed as "[访客数] - [跳出访客数]"
    When I start a group field "渠道大类" with key "channel_cat" from "渠道"
    And I read the values of the source field
    And I put "直播" and "推荐" in the group "内容"
    And I add a group "搜索" with "搜索"
    And I preview the groups
    Then the group preview should list "内容"
    When I save the field
    Then the field "channel_cat" should be marked "分组" and computed as "分组：渠道 → 2 组"
    When I add a metric "有效访客总数" with key "e2e_engaged" that sums "有效访客数"
    And I confirm the metric
    And I open the editor tab "字段"
    And I try to delete the field "有效访客数"
    Then I should be told "有效访客数" is used by "指标「有效访客总数」"
    When I publish the dataset
    Then the dataset should be published
    When I close the publish dialog
    And I open the editor tab "影响分析"
    Then I can compare current references with the unchanged draft
    When I open the editor tab "字段"
    Then I can simulate the saved field change without publishing it
    And I open the "问数" tab
    And I ask "近7天各渠道大类的有效访客总数"
    Then I should get an answer table with the column "渠道大类"
    And the answer should state the caliber "e2e_engaged@v1"
