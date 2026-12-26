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
    And I validate the selected business definition as a release
    Given I am signed in as "alice"
    When I query the published business object by province
    Then I should get an answer table with the column "GMV"

  @answer-quality
  Scenario: A historical answer can be recomputed under the same dates
    Given I am signed in as "alice"
    When I ask "上周华东GMV是多少"
    Then I should get an answer table with the column "GMV"
    And I can recompute the answer for the original dates
