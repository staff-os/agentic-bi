@goal-progress @core
Feature: Goal progress is recomputed with current reader access
  Scenario: A typed monthly question can be pinned without copying its result
    Given two November regional plans have been independently published
    And I am signed in as "alice"
    When I ask "2026年11月华东GMV目标达成率"
    Then I can inspect the current regional target on both themes
    When I pin this goal to a new dashboard
    And I am signed in as "alice"
    And I open the "看板" tab
    And I open the dashboard "华东目标跟踪"
    Then the dashboard recomputes the current target
    When the administrator revokes my regional plan access
    Then the goal card hides the figures on the next check
