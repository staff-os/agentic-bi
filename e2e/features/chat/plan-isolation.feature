@core @plan-isolation
Feature: Keep analysis plans and dataset selection within their own scope
  Scenario Outline: A second plan starts clean and an early stop stays local in <theme>
    Given I am signed in as "sam"
    And I use the "<theme>" theme for analysis
    When I pick the data "交易渠道日汇总" with @
    And I ask "为什么上周华东GMV下滑了"
    Then I should see an analysis plan waiting for confirmation
    When I confirm the plan
    Then every plan step should finish
    And I should see a report whose conclusion mentions "直播推流平台故障"
    When I ask "为什么上周期末库存下降了"
    Then I should be told the chosen data has no "期末库存"
    When I ask again without the limit
    Then the inventory plan should have five untouched steps
    When I confirm the plan
    Then the inventory stop should not change the GMV plan
    When I reload and reopen the most recent attribution
    Then the inventory stop should not change the GMV plan

    Examples:
      | theme |
      | light |
      | dark  |

  Scenario: A published dataset without metrics offers guidance instead of an empty question
    Given I am signed in as "sam"
    And a published dataset has no metrics
    When I open the "我的数据" tab
    Then the empty dataset should explain why asking is disabled
    When I open the "问数" tab
    Then the picker should reject the empty dataset with the mouse and keyboard
    When I pick the data "交易渠道日汇总" with @
    And I ask "上周各大区GMV"
    Then I should get an answer table with the column "GMV"
