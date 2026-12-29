@core @chat-upload
Feature: Ask questions about a personal file from the composer
  Scenario: Make the question visible before sending and protect a handwritten draft
    Given I am signed in as "alice"
    When I attach a sales file and build a question from its fields
    And I send the question with Enter
    Then the newest breakdown should show "地区" with "华东" 100 and "华南" 60
    And the file report should show caliber "销售额（求和）"
    And the latest file answer should show the date scope "不限日期"

  Scenario: Attach a single sheet directly and adjust its aggregation after a follow-up
    Given I am signed in as "alice"
    And I use the "light" theme for analysis
    When I pick the data "交易渠道日汇总" with @
    And I type "上周流量，按设备拆开" and a line break in the question box
    And I attach "measurements.xlsx" to sum traffic in the composer
    Then only "measurements.xlsx · 验收" should be selected with my unsent draft
    When I cancel editing the attached Excel fields
    Then only "measurements.xlsx · 验收" should be selected with my unsent draft
    When I send the question with Enter
    Then my question should note it was limited to "measurements.xlsx · 验收"
    And the newest breakdown should show "设备" with "甲" 70 and "乙" 30
    And the latest file answer should show the date scope "本期 2026-12-07 至 2026-12-13"
    When I ask "按工单号拆开"
    Then the newest breakdown should show "工单号" with "002" 70 and "003" 30
    And the latest file answer should show the date scope "本期 2026-12-07 至 2026-12-13"
    When I switch from the report to the file fields and apply average traffic
    And I ask "平均流量，按设备拆开"
    Then the newest breakdown should show "设备" with "甲" 45 and "乙" 30
    And the file report should show caliber "平均流量"
    And the first file report should still use "流量（求和）"
    And the latest file answer should show the date scope "不限日期"

  Scenario: Switch an existing conversation to an undated file and keep it after failed replacements
    Given I am signed in as "sam"
    And I use the "dark" theme for analysis
    When I ask "上周各大区GMV"
    Then I should get an answer table with the column "GMV"
    When I type "流量，按设备拆开" and a line break in the question box
    And I attach "设备.tsv" to sum traffic in the composer
    Then only "设备.tsv" should be selected with my unsent draft
    When I reselect "设备.tsv" from recent uploads
    Then only "设备.tsv" should be selected with my unsent draft
    When I inspect the undated file in the mobile field drawer
    Then only "设备.tsv" should be selected with my unsent draft
    When I cancel attaching a different worksheet
    Then only "设备.tsv" should be selected with my unsent draft
    When I try attaching a CSV without data rows
    Then only "设备.tsv" should be selected with my unsent draft
    When I send the question with Enter
    Then my question should note it was limited to "设备.tsv"
    And the newest breakdown should show "设备" with "甲" 35 and "乙" 34
    And the latest file answer should show the date scope "不限日期"

  Scenario: Confirm the detail worksheet instead of silently using the first sheet
    Given I am signed in as "alice"
    When I confirm the traffic detail sheet of a workbook
    And I ask "入流量，按设备拆开"
    Then my question should note it was limited to "device-traffic.xlsx · 明细"
    And the newest breakdown should show "设备" with "路由器" 11 and "交换机" 20

  Scenario: Resolve an ambiguous date and a non-additive column before asking
    Given I am signed in as "sam"
    And I use the "dark" theme for analysis
    When I confirm delivery date and average price for an ambiguous file
    And I ask "上周平均单价，按设备拆开"
    Then the newest breakdown should show "设备" with "甲" 15 and "乙" 30
    And the file report should show caliber "平均单价"
    And the latest file answer should show the date scope "本期 2026-12-07 至 2026-12-13"
