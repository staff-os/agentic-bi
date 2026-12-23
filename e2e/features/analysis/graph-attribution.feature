@core @graph-attribution
Feature: Complete an attribution plan from what the catalog and events relate to
  Scenario: A ratio is split into its two inputs before looking for causes
    Given I am signed in as "sam"
    When I ask "为什么上周华东支付转化率下降了"
    Then I should see an analysis plan running automatically
    And every plan step should finish
    And the plan should include the step "检查 支付转化率 的构成变化"
    And I should see a report whose conclusion mentions "按算式拆开看"
    And I should see a report whose conclusion mentions "直播推流平台故障"
    And the report should be reviewed with credibility shown

  Scenario: A dimension named by an event is added with the reason
    Given I am signed in as "sam"
    When I ask "为什么上周各省份GMV下滑了"
    Then I should see an analysis plan running automatically
    And every plan step should finish
    And the plan should include the step "按 渠道 拆解 GMV 的变化（同期事件涉及）"
    And I should see a report whose conclusion mentions "直播推流平台故障"

  Scenario: Events outside the reader's rows leave no trace in the plan
    Given I am signed in as "bob"
    When I ask "为什么上周各省份GMV下滑了"
    Then I should see an analysis plan running automatically
    And the plan should not mention "同期事件涉及"
