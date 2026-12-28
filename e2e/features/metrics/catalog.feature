@core @metric-catalog
Feature: 指标目录分栏与表格
  Scenario: 选取指标后切换表格并返回，窄屏按需打开预览
    Given I am signed in as "sam"
    When I open the "指标目录" tab
    Then I can preview a metric in the default split catalog
    And I can switch to the compact catalog without losing filters
    And I can inspect dimensions and preview a metric on a phone

  Scenario: 大目录先筛选再分页，切换视图保留选中项
    Given I am signed in as "sam"
    When I browse a simulated catalog of 144 metrics
    Then I can page through metrics and keep the selection across layouts
