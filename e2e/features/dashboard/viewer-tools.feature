@core
Feature: Dashboard viewer tools
  Viewers keep a dashboard current on a screen, drill from an area into its provinces, export the
  whole dashboard and share the exact view they are looking at.

  Scenario: Automatic refresh, the data date and full-screen presentation
    Given "sam" has shared a dashboard "E2E 自动刷新" filtered by "channel" with the widgets:
      | title  | question |
      | 上周GMV | 上周GMV   |
    And I am signed in as "sam"
    When I open the "看板" tab
    And I open the dashboard "E2E 自动刷新"
    Then the widget "上周GMV" should show a figure
    And the dashboard should say "数据截至 12-14"
    When I start editing the dashboard
    And I set the automatic refresh to "每 15 分钟"
    And I share the dashboard with everyone and publish it
    Then the dashboard should say "每 15 分钟自动刷新"
    When I present the dashboard full screen
    Then the dashboard should be presented full screen
    When I press "Escape"
    Then the dashboard should not be presented full screen

  Scenario: Drilling from an area into its provinces and back
    Given "sam" has shared a dashboard "E2E 下钻" filtered by "channel" with the widgets:
      | title    | question      |
      | 各大区GMV | 上周各大区的GMV |
    And I am signed in as "sam"
    When I open the "看板" tab
    And I open the dashboard "E2E 下钻"
    And I click "华东" in the widget "各大区GMV"
    And I choose "下钻到 省份"
    Then the widget "各大区GMV" should show "上海" but not "华南"
    And the widget "各大区GMV" should show the drill path "大区：全部 › 华东"
    When I go back to "大区：全部" in the widget "各大区GMV"
    Then the widget "各大区GMV" should still show "华东" and "华南"

  Scenario: Exporting to Excel and sharing the filtered view
    Given "sam" has shared a dashboard "E2E 导出" filtered by "area" with the widgets:
      | title    | question      |
      | 各渠道GMV | 上周各渠道的GMV |
      | 上周GMV   | 上周GMV        |
    And I am signed in as "sam"
    When I open the "看板" tab
    And I open the dashboard "E2E 导出"
    And I filter "大区" to "华东"
    And I export the dashboard to Excel
    Then a file named like "E2E 导出_*.xlsx" should be downloaded
    When I copy the dashboard link
    And "alice" opens the copied link
    Then the dashboard "E2E 导出" should be open
    And the dashboard filter "大区" should show "华东"
