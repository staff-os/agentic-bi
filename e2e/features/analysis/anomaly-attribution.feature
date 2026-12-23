@core @auto-analysis
Feature: Automatic attribution with a reviewed report
  Scenario Outline: Adjust and repeat an analysis without overwriting the original in <theme>
    Given I am signed in as "alice"
    And I use the "<theme>" theme for analysis
    When I ask "为什么上周华东GMV下滑了"
    Then I should see an analysis plan running automatically
    Then every plan step should finish
    And I should see a report whose conclusion mentions "直播推流平台故障"
    And the report should be reviewed with credibility shown
    When I adjust the plan to break down only by channel
    Then I should see 2 independent attribution reports
    When I rerun the latest attribution
    Then I should see 3 independent attribution reports
    When I reload and reopen the most recent attribution
    Then I should see 3 independent attribution reports

    Examples:
      | theme |
      | light |
      | dark  |

  @dated-attribution
  Scenario: An attribution over calendar dates compares with the days just before
    Given I am signed in as "sam"
    When I ask "为什么12月1日到7日华东GMV下滑了"
    Then the answer should mention "对比期（2026-11-24 ~ 2026-11-30）"
