@core @hint-governance
Feature: Two-person business concept governance
  Scenario: Review an evaluated concept and restore the initial catalog as a new version
    Given I am signed in as "sam"
    When I open the "口径治理" tab
    And I prepare the warehouse concept and review its examples
    Then my concept replay is ready for another steward
    Given I am signed in as "ada"
    When I open the "口径治理" tab
    And I approve the concept proposal in dark mode
    Then the warehouse concept is published as version 1
    Given I am signed in as "sam"
    When I open the "问数" tab
    And I ask "昨天各大区压仓量"
    Then I can choose the governed stock meaning
    And I should get an answer table with the column "期末库存"
    And I should get an answer table with the column "大区"
    When I open the "口径治理" tab
    And I prepare a rollback to the initial catalog
    Then my concept replay is ready for another steward
    Given I am signed in as "ada"
    When I open the "口径治理" tab
    And I approve the catalog rollback after checking lost cases
    Then both concept releases remain in the history
    Given I am signed in as "sam"
    When I open the "问数" tab
    And I ask "昨天各大区压仓量"
    Then the retired warehouse suggestion is gone
