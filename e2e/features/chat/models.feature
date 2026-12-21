@models @core
Feature: Model management and selection
  Scenario: Non-admins only see available choices
    Given I am signed in as "sam"
    Then I cannot access model administration

  Scenario Outline: Manage a compatible model and switch during a chat in <theme>
    Given I am signed in as "ada"
    When I configure and select a local test model in "<theme>"

    Examples:
      | theme |
      | light |
      | dark  |

  @embedding
  Scenario Outline: Test, activate and clear the embedding connection in <theme>
    Given I am signed in as "ada"
    When I manage an isolated embedding service in "<theme>"

    Examples:
      | theme |
      | light |
      | dark  |
