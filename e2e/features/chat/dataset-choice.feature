@core @dataset-choice
Feature: Choosing which data answers a question
  When several uploaded files hold a metric of the same name, the assistant uses the only one that
  fits, says which, and asks when more than one does.

  Scenario: An administrator turns it on and the user switches the data
    Given two rental files that both hold "押金金额" have been modeled
    And I am signed in as "ada"
    When I open the "口径治理" tab
    And I open the governance section "自动化准入"
    Then the dataset choice should need "真实盲测：自动选用准确率"
    When I set the dataset choice mode to "启用"
    Then the dataset choice mode should be "启用"
    And the page should have no "AA" accessibility violations
    Given I am signed in as "sam"
    When I ask "上周押金金额"
    Then I should be asked to choose between "验收柜台租赁" and "验收线上租赁"
    When I choose the dataset "验收柜台租赁"
    Then the answer should use the dataset "验收柜台租赁" and show 42
    When I switch the answer to the dataset "验收线上租赁"
    Then the answer should use the dataset "验收线上租赁" and show 500
    And the page should have no "AA" accessibility violations
    When I open the "口径治理" tab
    And I open the governance section "自动化准入"
    Then I should not be able to change the dataset choice mode
