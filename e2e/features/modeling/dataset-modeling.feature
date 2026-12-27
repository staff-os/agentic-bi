@core
Feature: Modeling a dataset
  Data stewards turn a fact table and its lookup tables into a dataset with fields, dimensions
  and metrics. Joins are checked before publishing, and once published the metrics can be asked
  about in 问数.

  Scenario: A steward models a table, publishes it and asks about the new metric
    Given I am signed in as "sam"
    When I open the "数据集" tab
    And I create a dataset "流量明细" with key "e2e_traffic" from the table "fct_traffic_di"
    Then the field "visitor_phone" should have sensitivity "机密"
    And the field "region_code" should be hidden
    When I add the lookup table "dim_region"
    Then the join "dim_region" should pass its check
    When I add a metric "流量浏览量" with key "e2e_pv" that sums "浏览量"
    And I try the metric over the last 7 days
    Then the trial should show 7 days
    When I confirm the metric
    And I publish the dataset
    Then the dataset should be published
    When I ask the suggested question "近7天各渠道的流量浏览量"
    Then I should get an answer table with the column "流量浏览量"
    And the answer should state the caliber "e2e_pv@v1"

  Scenario: A lookup table with duplicate keys cannot be published
    Given I am signed in as "sam"
    When I open the "数据集" tab
    And I create a dataset "渠道分组流量" with key "e2e_dup" from the table "fct_traffic_di"
    And I add the lookup table "dim_channel_group"
    Then the join "dim_channel_group" should fail its check with "键不唯一"
    When I start publishing the dataset
    Then publishing should be blocked by "直播"

  Scenario: Previews hide what the steward may not read
    Given I am signed in as "sam"
    When I open the "数据集" tab
    And I create a dataset "流量预览" with key "e2e_preview" from the table "fct_traffic_di"
    And I open the editor tab "数据预览"
    And I preview the dataset
    Then the dataset column "visitor_phone" should be masked

  @datasource
  Scenario: A steward starts a dataset from a table in a data source
    Given I am signed in as "sam"
    When I open the "数据源" tab
    And I open the data source "演示数仓"
    And I open the table "fct_traffic_di"
    And I start a dataset from this table
    Then the new dataset form should have the table "fct_traffic_di" and key "traffic_di"

  Scenario: Datasets defined in code are read-only
    Given I am signed in as "sam"
    When I open the "数据集" tab
    And I open the dataset "交易渠道日汇总"
    Then I should be told the dataset is managed in code
    And I should not be offered to publish it

  Scenario: Analysts cannot model datasets
    Given I am signed in as "alice"
    When I open the "数据集" tab
    Then I should be refused access to datasets
