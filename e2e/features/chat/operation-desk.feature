@core @operation-desk
Feature: Tenant operations, human verification and delivery
  Scenario: Review a real result and handle its signal once
    Given I am signed in as "ada"
    And I record "live" delivery for diagnostics
    When I ask "上周各大区GMV"
    Then I should get an answer table with the column "GMV"
    And the last operation records one "live" rendering
    When I open the "运行诊断" tab
    Then I can review a delivered answer and close an assigned incident
    And I can check data health, downstream impact and scheduled delivery
    And the desk fits the narrow screen in dark mode

  Scenario: Price only future calls for one model version
    Given I am signed in as "ada"
    Then I can set a model price and inspect a metered browser question

  Scenario: Analysts keep personal diagnostics but cannot enter the enterprise desk
    Given I am signed in as "alice"
    Then the operations desk is unavailable to this analyst
