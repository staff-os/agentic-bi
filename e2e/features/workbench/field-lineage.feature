@core @field-lineage
Feature: Field lineage in the research pane and analysis

  Scenario: An analyst follows the business path without physical columns
    Given I am signed in as "alice"
    When I ask "上周各大区GMV"
    Then I should get an answer table with the column "GMV"
    And I inspect the field graph in "chat"

  Scenario: A SQL explorer can inspect the join and switch to the table
    Given I am signed in as "sam"
    When I open the "分析" tab
    And I start a new analysis
    And I add the metric "GMV"
    And I add the row dimension "大区"
    And I set the analysis time range to "上周"
    And I run the analysis
    Then the chart picker should suggest "柱状图"
    And I inspect the field graph in "analysis"

  Scenario: Inspect an attribution step independently
    Given I am signed in as "alice"
    When I ask "为什么上周华东GMV下滑了"
    Then every plan step should finish
    And I should see a report whose conclusion mentions "直播推流平台故障"
    And I can trace a single attribution step
