@core @holidays
Feature: Holidays and workdays
  Which days are off is announced year by year, so an administrator imports them; until then the
  assistant asks for other dates instead of guessing.

  Scenario: An administrator imports the years and questions use them
    Given I am signed in as "sam"
    When I ask "国庆期间的GMV"
    Then I should be asked for other dates instead of "国庆"
    Given I am signed in as "ada"
    When I open the "口径治理" tab
    And I open the governance section "节假日安排"
    And I import the holidays of 2026 as "2026-10-08,上班,国庆节"
    Then the holiday import should be refused because "不是周末"
    When I correct the holidays to:
      | 2026-10-01~2026-10-07,放假,国庆节 |
      | 2026-10-10,上班,国庆节           |
    Then the holidays of 2026 should read "放假 7 天，调休上班 1 天"
    And the page should have no "AA" accessibility violations
    When I import the holidays of 2025 as "2025-10-01~2025-10-08,放假,国庆节、中秋节"
    Then the holidays of 2025 should read "放假 8 天，调休上班 0 天"
    Given I am signed in as "sam"
    When I ask "国庆期间GMV同比"
    Then the answer should be understood as "2026年国庆节期间（10月1日至10月7日）"
    And the answer should mention "对比期 8 天"
    When I ask "10月工作日的订单数"
    Then the answer should be understood as "2026年10月的工作日"
    When I remove the condition "2026年10月的工作日"
    Then the answer should be understood as "2026年10月"
    When I open the "口径治理" tab
    And I open the governance section "节假日安排"
    Then I should not be able to change the holidays
    Given I am signed in as "ada"
    When I open the "口径治理" tab
    And I open the governance section "节假日安排"
    And I remove the holidays of 2026
    And I remove the holidays of 2025
    Then no holidays should be imported
