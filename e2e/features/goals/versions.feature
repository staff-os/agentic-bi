@goal-versions @core
Feature: Monthly goal revisions and independent approval

  Scenario: An administrator delegates entry and reviews two complete revisions
    Given I am signed in as "ada"
    When I open the "经营目标" tab
    And I create the regional GMV plan and grant "sam" entry rights
    Given I am signed in as "sam"
    When I open the "经营目标" tab
    And I import the regional plan with "1000000" yuan as version 1
    Then my draft requires an independent goal reviewer
    Given I am signed in as "ada"
    When I open the "经营目标" tab
    And I approve and publish goal version 1
    Given I am signed in as "sam"
    When I open the "经营目标" tab
    And I import the regional plan with "1200000" yuan as version 2
    Then my draft requires an independent goal reviewer
    Given I am signed in as "ada"
    When I open the "经营目标" tab
    And I approve and publish goal version 2
    Then I can compare both regional plan versions and inspect their approvals
