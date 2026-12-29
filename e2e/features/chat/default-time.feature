@core @default-time
Feature: Business time defaults and explicit overrides
  Scenario: The trend contains complete weeks, including the first one
    Given I am signed in as "alice"
    When I ask "GMV周趋势"
    Then the answer should mention "本期 2026-10-19 至 2026-12-13"
    And the answer should mention "最近 8 个完整周"
    When I switch the answer to "表格"
    Then the answer should have 8 rows

  Scenario: A comparison without a unit requires a choice and retains the selected scope
    Given I am signed in as "sam"
    When I ask "华东各渠道的GMV环比"
    Then I should be told "未指定时间范围" and offered:
      | 日环比 |
      | 周环比 |
      | 月环比 |
    When I pick "月环比"
    Then the answer should mention "本期 2026-11-01 至 2026-11-30"
    And the answer should be understood as "华东"
    And the answer should have 4 rows

  Scenario: A dashboard keeps an automatic snapshot separate from a monthly sales answer
    Given I am signed in as "sam"
    When I ask "GMV是多少"
    And I add the answer to a new dashboard "E2E 业务时间" as the widget "经营月累计"
    And I open the dashboard from the answer
    And I open the widget dialog
    And I describe the widget as "GMV和期末库存是多少"
    Then the widget should ask for a common period
    When I describe the widget as "期末库存是多少"
    Then the widget should preview and save its automatic snapshot
    When I publish the dashboard
    Then the time comparison dashboard should be published privately
    And the widget "经营月累计" should use "本期 2026-12-01 至 2026-12-15"
    And the widget "最新库存" should use "快照日 2026-12-14"

  Scenario: Sales start at the month boundary, and follow-ups preserve the chosen period
    Given I am signed in as "sam"
    And I use the "light" theme for analysis
    When I ask "GMV是多少"
    Then the latest answer should use "本期 2026-12-01 至 2026-12-15" and include the value "¥1991.58万"
    And the answer should mention "默认时间"
    When I ask "按大区拆开"
    Then the latest answer should use "本期 2026-12-01 至 2026-12-15" and include the value "¥970.22万"
    And the answer should have 3 rows
    When I ask "上周呢"
    Then the latest answer should use "本期 2026-12-07 至 2026-12-13" and include the value "¥460.74万"
    And the answer should have 3 rows
    When I ask "只看华东"
    Then the latest answer should use "本期 2026-12-07 至 2026-12-13" and include the value "¥460.74万"
    And the answer should have 1 rows

  Scenario: Explicit rolling days still exclude the anchor day
    Given I am signed in as "sam"
    When I ask "近30天GMV"
    Then the latest answer should use "本期 2026-11-15 至 2026-12-14" and include the value "¥4335.94万"

  Scenario: A snapshot uses the latest observed day and opens on that exact date
    Given I am signed in as "sam"
    And I use the "dark" theme for analysis
    When I ask "期末库存是多少"
    Then the latest answer should use "快照日 2026-12-14" and include the value "110,072"
    And the answer should mention "默认时间"
    When I open the answer in analysis
    Then the analysis should use the single day "2026-12-14"
    And the analysis detail should include "110,072"

  Scenario: Sales and inventory need a common period before returning figures
    Given I am signed in as "sam"
    When I ask "GMV和期末库存是多少"
    Then the current turn should ask for a common period without displaying figures
    When I ask "上周GMV和期末库存是多少"
    Then the latest answer should use "本期 2026-12-07 至 2026-12-13" and include the value "¥972.21万"
    And I should get an answer table with the column "期末库存"
    And the answer should mention "110,204"

  Scenario: A blank analysis respects the same default as a question under row permissions
    Given I am signed in as "alice"
    When I open the "分析" tab
    And I start a new analysis
    And I add the metric "GMV"
    Then the analysis range should be "按业务自动"
    When I run the analysis
    Then the analysis detail should include "¥970.22万"
    When I set the analysis time range to "上周"
    And I run the analysis
    Then the analysis detail should include "¥460.74万"
    When I set the analysis time range to "按业务自动"
    And I run the analysis
    Then the analysis detail should include "¥970.22万"

  Scenario: Reusing month-to-date sales in analysis preserves its calendar semantics
    Given I am signed in as "alice"
    When I ask "GMV是多少"
    Then the latest answer should use "本期 2026-12-01 至 2026-12-15" and include the value "¥970.22万"
    When I open the answer in analysis
    Then the analysis range should be "本月"
    And the analysis detail should include "¥970.22万"

  Scenario: Explicit intervals and month-end comparisons use the requested single day
    Given I am signed in as "sam"
    When I ask "昨天GMV周环比"
    Then the latest answer should use "本期 2026-12-14 至 2026-12-14" and include the value "0.0314%"
    When I ask "2026年11月30日GMV月环比"
    Then the latest answer should use "本期 2026-11-30 至 2026-11-30" and include the value "0.86%"

  Scenario: A named month with a cutoff keeps its comparison period across turns
    Given I am signed in as "sam"
    When I ask "12月截至昨天GMV"
    Then the latest answer should use "本期 2026-12-01 至 2026-12-14" and include the value "¥1991.58万"
    When I ask "看环比"
    Then the latest answer should use "本期 2026-12-01 至 2026-12-14" and include the value "¥1991.58万"
    And the answer should mention "月环比"
