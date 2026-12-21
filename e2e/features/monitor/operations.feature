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
