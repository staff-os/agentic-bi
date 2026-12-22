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
