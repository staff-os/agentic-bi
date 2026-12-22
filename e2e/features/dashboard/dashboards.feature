@core
Feature: Dashboards
  Analysts collect answers into a dashboard, add filters and share it with the team. Everyone who
  opens a shared dashboard sees the numbers their own data permissions allow, and a click on a
  chart narrows the other widgets.

  Scenario: An analyst builds a dashboard from an answer and shares it with the team
    Given I am signed in as "alice"
    When I ask "上周各大区GMV"
    And I add the answer to a new dashboard "E2E 大区周报" as the widget "各大区GMV"
    And I open the dashboard from the answer
    And I add a widget described as "上周GMV"
    And I set the dashboard filters to time "上周" and the dimension "渠道"
    And I share the dashboard with everyone and publish it
    Then the dashboard should be published
    And the widget "上周GMV" should show a figure
    And the widget "各大区GMV" should show "华东" but not "华南"
    Given I am signed in as "bob"
    When I open the "看板" tab
    And I open the dashboard "E2E 大区周报"
    Then the widget "各大区GMV" should show "华南" but not "华东"
    And I should not be able to edit the dashboard

  Scenario: A widget question that cannot be answered offers ones that can
    Given I am signed in as "sam"
    When I ask "上周GMV"
    And I add the answer to a new dashboard "E2E 改问组件" as the widget "上周GMV"
    And I open the dashboard from the answer
    And I open the widget dialog
    And I describe the widget as "上周各渠道期末库存"
    Then the widget dialog should say "「期末库存」没有「渠道」维度" and offer:
      | 上周按大区的期末库存 |
      | 上周按品类的期末库存 |
      | 上周的期末库存     |
    When I choose the widget question "上周按大区的期末库存"
    Then the widget preview should show "华东"

  @question-calculations
  Scenario: A widget question can ask for shares
    Given I am signed in as "sam"
    When I ask "上周GMV"
    And I add the answer to a new dashboard "E2E 占比组件" as the widget "上周GMV"
    And I open the dashboard from the answer
    And I add a widget described as "上周各渠道GMV占比"
    And I share the dashboard with everyone and publish it
    Then the dashboard should be published

  Scenario: Filters and a click on a chart narrow the other widgets
    Given "sam" has shared a dashboard "E2E 联动" filtered by "channel" with the widgets:
      | title    | question      |
      | 各大区GMV | 上周各大区的GMV |
      | 上周GMV   | 上周GMV        |
    And I am signed in as "sam"
    When I open the "看板" tab
    And I open the dashboard "E2E 联动"
    And I note the figure of the widget "上周GMV"
    And I filter "渠道" to "直播"
    Then the figure of the widget "上周GMV" should differ from the noted one
    When I reset the dashboard filters
    Then the figure of the widget "上周GMV" should equal the noted one
    When I click "华东" in the widget "各大区GMV"
    And I choose "按「华东」筛选看板"
    Then the dashboard should be linked by "大区 = 华东"
    And the figure of the widget "上周GMV" should differ from the noted one
    And the widget "各大区GMV" should still show "华东" and "华南"
    When I remove the linkage by "大区"
    Then the figure of the widget "上周GMV" should equal the noted one

  Scenario: A widget the viewer may not read explains itself and the rest still load
    Given "sam" has shared a dashboard "E2E 供需" filtered by "channel" with the widgets:
      | title  | question      |
      | 上周GMV | 上周GMV        |
      | 期末库存 | 上周的期末库存  |
    And I am signed in as "alice"
    When I open the "看板" tab
    And I open the dashboard "E2E 供需"
    Then the widget "上周GMV" should show a figure
    And the widget "期末库存" should say "你没有查看这个组件数据的权限"
    And I should not be able to edit the dashboard

  Scenario: Viewers read shared dashboards but cannot create one
    Given "sam" has shared a dashboard "E2E 只读" filtered by "channel" with the widgets:
      | title   | question |
      | 上周订单数 | 上周订单数 |
      | 上周GMV  | 上周GMV   |
    And I am signed in as "guest"
    When I open the "看板" tab
    Then I should not be offered to create a dashboard
    When I open the dashboard "E2E 只读"
    Then the widget "上周订单数" should show a figure
    And the widget "上周GMV" should say "你没有查看这个组件数据的权限"
    And I should not be able to edit the dashboard

  @dashboard-rows
  Scenario: Long tables and trends show every row up to the widget's own limit
    Given "sam" has shared a dashboard "E2E 每日明细" with daily GMV over the last days:
      | title   | kind  | days |
      | 近七天明细 | table | 7    |
      | 近两月明细 | table | 60   |
      | 近月趋势   | line  | 30   |
    And I am signed in as "sam"
    When I open the "看板" tab
    And I open the dashboard "E2E 每日明细"
    Then the widget "近七天明细" should list 84 rows and scroll inside
    And the widget "近七天明细" should not say that rows are missing
    And the widget "近两月明细" should list 200 rows and scroll inside
    And the widget "近两月明细" should note "只显示前 200 行，缩小筛选范围可查看其余数据"
    And the widget "近月趋势" should not say that rows are missing
    And the CSV of the widget "近七天明细" should hold 84 rows
    When I export the dashboard to Excel
    Then a file named like "E2E 每日明细_*.xlsx" should be downloaded
    Given I am signed in as "alice"
    When I open the "看板" tab
    And I open the dashboard "E2E 每日明细"
    Then the widget "近七天明细" should list 28 rows and scroll inside
