@core
Feature: Answering data questions on the fast path
  Analysts ask in natural language; the answer comes from the semantic layer with the
  user's row permissions applied and the caliber shown.

  Scenario: An analyst only sees the areas they are allowed to see
    Given I am signed in as "alice"
    When I ask "上周各大区GMV"
    Then I should get an answer table with the column "GMV"
    And the answer should only contain the rows:
      | 华东 |
    And the answer should state the caliber "gmv@v2"

  Scenario: A trend question is drawn as a chart
    Given I am signed in as "sam"
    When I ask "近8周GMV趋势"
    Then I should see a chart

  @empty-answer
  Scenario: An answer without figures says which condition is why and what to ask instead
    Given I am signed in as "alice"
    When I ask "上周华南GMV"
    Then I should be told why there are no figures: "上周没有「大区：华南」的数据，有数据的大区是华东"
    And the page should have no "AA" accessibility violations
    When I ask the offered question "上周华东的GMV"
    Then I should get an answer table with the column "GMV"
    When I start a new conversation
    And I ask "2020年5月GMV"
    Then I should be told why there are no figures: "2020年5月没有数据，符合其他条件的数据从"

  Scenario: Conversations are restored after a reload
    Given I am signed in as "alice"
    When I ask "上周各大区GMV"
    Then I should get an answer table with the column "GMV"
    When I reload the page
    Then the conversation should be restored with the question "上周各大区GMV"
