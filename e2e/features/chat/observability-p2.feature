@core @observability-p2
Feature: Review runtime controls without changing admission
  Scenario: Inspect usage, verify a release locally and save a budget
    Given I am signed in as "ada"
    And I record "live" delivery for diagnostics
    When I ask "上周各大区GMV"
    Then I should get an answer table with the column "GMV"
    And the last operation records one "live" rendering
    When I open the "运行诊断" tab
    Then I can inspect resource use and check release evidence locally
    And I can enable and disable the isolated tenant budget
    And the runtime controls fit a narrow dark workspace
