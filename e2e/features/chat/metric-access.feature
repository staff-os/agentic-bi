@core @metric-access
Feature: Metric choices and effective field permissions agree
  Scenario Outline: A viewer gets only usable choices in <theme>
    Given I am signed in as "guest"
    And I use the "<theme>" theme for analysis
    When I open the "我的数据" tab
    Then the viewer can choose orders but not GMV
    When I choose to ask about "交易渠道日汇总"
    And I ask "上周GMV"
    Then the denial explains permissions without field identifiers
    When I ask "上周各大区订单数"
    Then I should get an answer table with the column "订单数"
    And the answer should only contain the rows:
      | 华东 |

    Examples:
      | theme |
      | light |
      | dark  |
