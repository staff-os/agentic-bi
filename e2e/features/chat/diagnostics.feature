@core @diagnostics
Feature: Diagnose a question without disclosing the conversation
  Scenario Outline: A submitted question can be located after <delivery> delivery
    Given I am signed in as "alice"
    And I use the "<theme>" theme for analysis
    And I record "<delivery>" delivery for diagnostics
    When I ask "上周各大区GMV"
    Then I should get an answer table with the column "GMV"
    And the last operation records one "<delivery>" rendering
    And I can inspect the last question's processing time in "<theme>"
    Given I am signed in as "ada"
    When I open the "运行诊断" tab
    Then I can diagnose that operation without reading the question

    Examples:
      | theme | delivery |
      | light | live     |
      | dark  | recovery |
