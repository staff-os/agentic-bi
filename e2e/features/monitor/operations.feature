@core @operations
Feature: File sources and weekly reports
  Scenario Outline: Publish a scheduled report and explore uploaded records in <theme>
    Given I am signed in as "sam"
    When I manage a weekly report in "<theme>"
    Then I can preview an uploaded CSV in "<theme>"

    Examples:
      | theme |
      | light |
      | dark  |

  Scenario Outline: Inspect a sample review in <theme>
    Given I am signed in as "ada"
    When I review a sample withheld report in "<theme>"

    Examples:
      | theme |
      | light |
      | dark  |

  @phase-four @report-push
  Scenario Outline: Push a weekly report to enterprise channels in <theme>
    Given a local service receives enterprise messages but "dingtalk" rejects them
    And I am signed in as "sam"
    When I schedule the weekly report "渠道周报 <theme>" for enterprise channels in "<theme>"
    And I run the weekly report "渠道周报 <theme>"
    Then the latest run of "渠道周报 <theme>" should show in "<theme>":
      | channel  | state    |
      | 企业微信 | 已发送   |
      | 飞书     | 已发送   |
      | 钉钉     | 等待重试 |
    And each enterprise message about "渠道周报 <theme>" should carry a summary or reminder and a link
    And the link should ask "sam" to sign in and then open "渠道周报 <theme>" in full in "<theme>"
    And the link should not open the report for "bob"

    Examples:
      | theme |
      | light |
      | dark  |

  @report-period
  Scenario: A daily report covers yesterday
    Given I am signed in as "alice"
    When I schedule the daily report "E2E 日报" by "渠道"
    And I run the weekly report "E2E 日报"
    Then my copy of the report "E2E 日报" should be about "昨天"

  @report-recipient
  Scenario: Each recipient opens only their own weekly report
    Given I am signed in as "sam"
    When I schedule the weekly report "分大区周报" by "大区" for "alice" and "bob"
    And I run the weekly report "分大区周报"
    Then the run of "分大区周报" should list these recipients without a report I can open:
      | user  | state  |
      | alice | 已入队 |
      | bob   | 已入队 |
    And the page should have no "AA" accessibility violations
    And "alice" should see "华东" but not "华南" from the link of "alice"'s report
    And "bob" should see "华南" but not "华东" from the link of "alice"'s report
