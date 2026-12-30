@core @modeling-plans
Feature: 整库分析与独立建模
  Scenario: 分析多张表，离开后继续审核，只创建确认的草稿
    Given I am signed in as "sam"
    When I open the "数据集" tab
    And I start a catalog-only modeling plan for traffic, inventory and region tables
    Then I can reopen the modeling plan and inspect its suggestions in both themes
    And I can create the two selected drafts and open the new editor
