@business-object
Feature: Govern the published business catalog

  @core
  Scenario: A steward submits a daily object and a second person publishes it
    Given I am signed in as "sam"
    When I open the "数据集" tab
    And I submit the daily trade object for review
    Then I cannot approve the business definition I submitted
    Given I am signed in as "ada"
    When I open the "数据集" tab
    And I review and publish the daily trade object
    Then the catalog retains the published daily trade definition
