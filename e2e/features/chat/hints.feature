@core @hints
Feature: Confirm a business meaning before querying data
  Scenario Outline: The user checks the measure and confirms the original grouping
    Given I am signed in as "sam"
    When I check business suggestions in "<theme>"
    And I ask "上周各渠道退货情况"
    Then I can confirm the refund amount with its date definition
    And I should get an answer table with the column "退款金额"
    And I should get an answer table with the column "渠道"
    When I start a new conversation
    And I ask "上周退货占比情况"
    Then the question asks for a comparison scope without offering an amount

    Examples:
      | theme |
      | light |
      | dark  |

  Scenario: An unfamiliar expression keeps its grouping after a real selection
    Given I am signed in as "sam"
    When I ask "上周各渠道退给顾客多少钱"
    Then I can confirm the refund amount with its date definition
    And I should get an answer table with the column "退款金额"
    And I should get an answer table with the column "渠道"
    When I start a new conversation
    And I ask "上周各渠道没成的单有多少"
    Then the assistant asks for details without suggesting paid orders

  Scenario: A visit to payment ratio is a metric rather than a share of amounts
    Given I am signed in as "sam"
    When I ask "昨天各大区访客下单比例"
    Then I confirm the conversion ratio after reading its denominator
    And I should get an answer table with the column "支付转化率"
    And I should get an answer table with the column "大区"
