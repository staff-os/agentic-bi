@core @weekly-confirm
Feature: Automatic weekly reports do not prompt for manual confirmation
  Scenario Outline: One report per turn in <theme>, including historical replay
    Given I am signed in as "bob"
    And I use the "<theme>" theme for analysis
    When I ask "上周GMV按渠道生成经营周报"
    Then the automatic weekly report should be final and unique
    When I reopen the last automatic weekly report
    Then the automatic weekly report should be final and unique

    Examples:
      | theme |
      | light |
      | dark  |
