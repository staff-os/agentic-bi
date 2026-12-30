Feature: Verify historical BI symptoms in an isolated demo

  @verify-choice
  Scenario: Confirm inventory once
    Given I am signed in as "sam"
    When I ask "上周各品类验收压仓量"
    Then I verify a single inventory choice

  @verify-choice
  Scenario: Keep a necessary comparison question
    Given I am signed in as "sam"
    When I ask "上周GMV下降的省份"
    Then I should be told "要和哪一期比较" and offered:
      | 环比下降 |
      | 同比下降 |
    And I record a legitimate clarification

  @verify-roles
  Scenario: Portal administrator
    Then I verify the test gateway for "ada" as "admin"

  @verify-roles
  Scenario: Portal analyst
    Then I verify the test gateway for "alice" as "analyst"
