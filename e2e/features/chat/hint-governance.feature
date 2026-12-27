@core @hint-governance
Feature: Two-person business concept governance
  Scenario: Review an evaluated concept and restore the initial catalog as a new version
    Given I am signed in as "sam"
    When I open the "口径治理" tab
    And I open the governance section "业务概念"
    And I prepare the warehouse concept and review its examples
    Then my concept replay is ready for another steward
    Given I am signed in as "ada"
    When I open the "口径治理" tab
    And I inspect the queued proposal "新增「仓储结余」"
    And I open the governance section "业务概念"
    And I approve the concept proposal in dark mode
    Then the warehouse concept is published as version 1
    Given I am signed in as "sam"
    When I open the "问数" tab
    And I ask "昨天各大区压仓量"
    Then I can choose the governed stock meaning
    And I should get an answer table with the column "期末库存"
    And I should get an answer table with the column "大区"
    When I open the "口径治理" tab
    And I open the governance section "业务概念"
    And I prepare a rollback to the initial catalog
    Then my concept replay is ready for another steward
    Given I am signed in as "ada"
    When I open the "口径治理" tab
    And I open the governance section "业务概念"
    And I approve the catalog rollback after checking lost cases
    Then both concept releases remain in the history
    Given I am signed in as "sam"
    When I open the "问数" tab
    And I ask "昨天各大区压仓量"
    Then the retired warehouse suggestion is gone

  @hint-runtime
  Scenario: A tenant admin changes recall live and restores the previous mode
    Given I am signed in as "ada"
    When I open the "口径治理" tab
    And I open the governance section "业务概念"
    And I verify domain and topic choices for a business concept
    And I apply the shadow mode for the current tenant
    Given I am signed in as "sam"
    When I ask "昨天各渠道退给顾客多少钱"
    Then the word suggestion is only compared in the background
    Given I am signed in as "ada"
    When I open the "口径治理" tab
    And I open the governance section "业务概念"
    And I roll back the tenant recall mode
    Given I am signed in as "sam"
    When I open the "问数" tab
    And I start a new conversation
    And I ask "上周各渠道退给买家多少元"
    Then I can confirm the refund amount with its date definition
    And I should get an answer table with the column "退款金额"
    And I should get an answer table with the column "渠道"
    When I open the "口径治理" tab
    And I open the governance section "业务概念"
    Then I see recall statistics without admin controls
