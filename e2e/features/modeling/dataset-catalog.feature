@core @dataset-catalog
Feature: 数据集目录的查阅、筛选和建模入口
  Scenario: 默认分栏查阅，切换紧凑表格并从建模页返回
    Given I am signed in as "sam"
    When I open the "数据集" tab
    And I preview the trade dataset from the split catalog
    Then I can inspect fields and metrics without querying business rows
    When I switch to the compact dataset catalog
    Then I can return from the dataset editor with both filters intact
    And I can inspect the same dataset on a phone

  Scenario: 大目录先按来源和异常筛选，再分页
    Given I am signed in as "sam"
    When I browse a simulated catalog of 120 datasets
    Then I can move across dataset pages and retain my selected dataset
    And I can find late, failed and low-quality datasets beyond the first page
