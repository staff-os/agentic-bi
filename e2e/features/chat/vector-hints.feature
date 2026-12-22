@external-model @vector-hints
Feature: Semantic recall using a loopback embedding service
  Scenario: Confirm a dense recall result only after checking its proposed rewrite
    Given I am signed in as "sam"
    When I ask "上月各渠道原路退回去多少钱"
    Then the vector clarification proposes "上月各渠道退款金额" for "退款金额"
    And I should get an answer table with the column "退款金额"
    And I should get an answer table with the column "渠道"
