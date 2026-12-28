@core @source-catalog
Feature: 数据源分栏查阅与紧凑表格
  Scenario: 预览已同步结构，显式维护当前来源，切换视图并返回
    Given I am signed in as "sam"
    And a data source "目录验收副本" with key "e2e_source_catalog" connected to "warehouse"
    When I inspect the warehouse metadata in the split source catalog
    Then I can test and sync only the selected source
    When I switch to the compact source catalog
    Then I can return to the same source and filters from its full details
    And I can read the source catalog on a phone
    When I open the data source "目录验收副本"
    And I delete the data source
    Then the data source list should not show "目录验收副本"

  Scenario: 先筛选来源再分页，合并异常时不把未测试计入故障
    Given I am signed in as "sam"
    When I browse a simulated catalog of 120 data sources
    Then the source catalog retains selection across pages and layouts
    And I can filter connection, sync and refresh failures without double counting
