@core @date-switch
Feature: Tables and calibers that change on a date
  A steward splits a dataset between the archived table and the current one, and gives a caliber
  the business date it applies from. Results read the right table for each day, and say when the
  dates asked about cross a change.

  Scenario: Split a table by date, then change the caliber from a date and roll it back
    Given I am signed in as "sam"
    When I open the "数据集" tab
    And I create a dataset "分段流量" with key "e2e_split" from the table "fct_traffic_di"
    And I split the table by date with "fct_traffic_his_di" before "2026-08-17"
    Then the split should have no problems
    When I end the first table on "2026-08-10"
    Then the split should be refused with "2026-08-11 至 2026-08-16 没有对应的底表"
    When I add a metric "全站浏览量" with key "e2e_split_pv" that sums "浏览量"
    And I confirm the metric
    And I start publishing the dataset
    Then publishing should be blocked by "2026-08-11"
    When I go back to the split from the publish dialog
    And I end the first table on "2026-08-16"
    Then the split should have no problems
    When I publish the dataset
    Then the dataset should be published
    When I close the publish dialog
    Then the total of "e2e_split_pv" from "2026-08-10" to "2026-08-23" should add up across "2026-08-17"

    When I open the "问数" tab
    And I ask "近130天全站浏览量"
    Then the answer should note "底表在 2026-08-17 切换"
    When I ask "近7天全站浏览量"
    Then the answer should not note "切换"

    When I open the "指标目录" tab
    And I open the metric "全站浏览量"
    And I start changing the caliber
    And I add the filter "渠道" "不等于" "直播"
    And I set the date the caliber applies from to "2026-12-08"
    And I give the reason "直播流量单独核算"
    And I submit the change for review
    Then I should be told "已提交 v2 评审"
    Given I am signed in as "ada"
    When I open the "口径治理" tab
    And I review "全站浏览量" v2
    Then the review should say the caliber applies "2026-12-08 起"
    When I approve the change
    Then I should be told "已批准 e2e_split_pv@v2"

    Given "sam" has shared a dashboard "口径切换看板" filtered by "channel" with the widgets:
      | title    | question  |
      | 跨期浏览量 | 上周全站浏览量 |
      | 成交额    | 上周GMV     |
    And I am signed in as "sam"
    When I ask "近14天全站浏览量"
    Then the answer should note "跨越口径切换日 2026-12-08（e2e_split_pv@v1 → e2e_split_pv@v2）"
    When I ask "近3天全站浏览量"
    Then the answer should not note "切换"
    When I open the "分析" tab
    And I start a new analysis
    And I add the metric "全站浏览量"
    And I set the analysis time range to "近 30 天"
    And I run the analysis
    Then the analysis should note "跨越口径切换日 2026-12-08"
    When I open the "看板" tab
    And I open the dashboard "口径切换看板"
    Then the widget "跨期浏览量" should warn "跨越口径切换日 2026-12-08"
    And the widget "成交额" should not warn "切换"

    When I open the "指标目录" tab
    And I open the metric "全站浏览量"
    And I open the metric tab "版本"
    Then the version "v1" should be "至 2026-12-07"
    And the version "v2" should be "2026-12-08 起"
    When I roll the metric back with the reason "直播仍需计入"
    Then I should be told "已回滚到 v1"
    When I open the "问数" tab
    And I ask "近14天全站浏览量"
    Then the answer should not note "切换"
