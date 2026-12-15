@smoke
Feature: Signing in
  Scenario: A visitor who is not signed in sees the demo users
    Given I am not signed in
    Then I should see the demo users to sign in with

  Scenario: A signed-in analyst stays signed in after a reload
    Given I am signed in as "alice"
    When I reload the page
    Then I should still be signed in
