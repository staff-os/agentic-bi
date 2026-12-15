@axe @wcag-aa
Feature: Automated WCAG AA scan of the main pages
  Scenario: Sign-in page
    Given I am not signed in
    Then I should see the demo users to sign in with
    And the page should have no "AA" accessibility violations

  Scenario: Conversation with an answer
    Given I am signed in as "alice"
    When I ask "上周各大区GMV"
    Then I should get an answer table with the column "GMV"
    And the page should have no "AA" accessibility violations

  Scenario: Metric catalog
    Given I am signed in as "alice"
    When I open the "指标目录" tab
    Then the page should have no "AA" accessibility violations
