@core
Feature: Anomaly attribution with a human in the loop
  Deep analysis proposes a plan, runs it only after the user confirms, and every report is
  checked by an isolated reviewer before it is shown as credible.

  Scenario: An analyst confirms the plan and gets a reviewed attribution report
    Given I am signed in as "alice"
    When I ask "为什么上周华东GMV下滑了"
    Then I should see an analysis plan waiting for confirmation
    When I confirm the plan
    Then every plan step should finish
    And I should see a report whose conclusion mentions "直播推流平台故障"
    And the report should be reviewed with credibility shown
