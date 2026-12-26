@core @messages
Feature: Subscriptions, alerts and messages
  Analysts subscribe colleagues to a dashboard and set alerts on metrics. Every scheduled message
  is computed with each recipient's own data permissions, arrives in the message center, and an
  alert leads straight to an analysis of why the metric moved.

  Scenario: A subscription sends each recipient their own numbers
    Given "sam" has shared a dashboard "E2E 订阅周报" filtered by "channel" with the widgets:
      | title    | question      |
      | 各大区GMV | 上周各大区的GMV |
      | 上周GMV   | 上周GMV        |
    And I am signed in as "alice"
    When I open the "看板" tab
    And I open the dashboard "E2E 订阅周报"
    And I subscribe to the dashboard as "E2E 周报订阅" for "bob"
    Then I should be told "已订阅「E2E 周报订阅」"
    When I open the "订阅与告警" tab
    And I open the list "订阅"
    And I run "E2E 周报订阅" now
    Then I should be told "「E2E 周报订阅」发送完成：已发送 2 人"
    When I open the messages
    Then I can expand the table "各大区GMV" in the message "【订阅】E2E 周报订阅"
    And the message "【订阅】E2E 周报订阅" should show "华东" but not "华南"
    Given I am signed in as "bob"
    When I open the messages
    Then I can expand the table "各大区GMV" in the message "【订阅】E2E 周报订阅"
    And the message "【订阅】E2E 周报订阅" should show "华南" but not "华东"

  @attribution-alert
  Scenario: An alert finds a drop and leads to an analysis of why
    Given I am signed in as "alice"
    When I open the "订阅与告警" tab
    And I start a new alert "E2E GMV 周环比" on "GMV" split by "大区" when it drops more than "5" percent
    And I try the alert
    Then the trial should fire for "华东"
    When I save the alert
    And I run "E2E GMV 周环比" now
    Then I should be told "「E2E GMV 周环比」检查完成：触发 1 人"
    And I should have unread messages
    When I open the messages
    And I follow "分析原因" in the message "【告警】E2E GMV 周环比 · 华东"
    Then I should see an analysis plan running automatically

  @attribution-alert @alert-analysis
  Scenario: An alert can say why the metric moved
    Given I am signed in as "alice"
    When I open the "订阅与告警" tab
    And I start a new alert "E2E 自动分析" on "GMV" split by "大区" when it drops more than "5" percent
    And I ask the alert to analyze what it finds
    And I save the alert
    And I run "E2E 自动分析" now
    Then I should be told "「E2E 自动分析」检查完成：触发 1 人"
    When I open the messages
    Then the message "【告警】E2E 自动分析 · 华东" should show "同期发生，待核实：「直播推流平台故障" but not "主要原因"
    When I rate the analysis in the message "【告警】E2E 自动分析 · 华东" as "准确"
    And I open the "口径治理" tab
    And I open the messages
    Then the analysis in the message "【告警】E2E 自动分析 · 华东" should be rated "准确"
    And the page should have no "AA" accessibility violations

  @alert-analysis
  Scenario: A recipient follows an anomaly from the message
    Given I am signed in as "alice"
    When I open the "订阅与告警" tab
    And I start a new alert "E2E 异常跟踪" on "GMV" split by "大区" when it drops more than "5" percent
    And I save the alert
    And I run "E2E 异常跟踪" now
    And I open the messages
    And I follow "跟踪处理" in the message "【告警】E2E 异常跟踪 · 华东"
    Then the anomaly of "E2E 异常跟踪" should be "持续中" and "待确认"
    When I handle the anomaly of "E2E 异常跟踪" as "处理中" with the note "等待直播团队确认"
    Then the anomaly of "E2E 异常跟踪" should be "持续中" and "处理中"

  @alert-conditions
  Scenario: An alert with several conditions says which of them held
    Given I am signed in as "alice"
    When I open the "订阅与告警" tab
    And I start a new alert "E2E 组合告警" on "GMV" split by "大区" when it drops more than "50" percent
    And I add the anomaly condition "下降"
    And I try the alert
    Then the trial should not fire for "华东"
    When I require "任一满足" of the conditions
    And I try the alert
    Then the trial should fire for "华东"
    And the trial for "华东" should show "已满足 · 异常下降：正常区间 ¥"
    When I save the alert
    Then the alert "E2E 组合告警" should read "任一满足：周环比下降超过 50%；异常下降"
    When I run "E2E 组合告警" now
    Then I should be told "「E2E 组合告警」检查完成：触发 1 人"
    And the latest run of "E2E 组合告警" should say "异常下降：正常区间 ¥"
    When I edit the alert "E2E 组合告警"
    Then the alert dialog should have 2 conditions joined by "任一满足"
    When I close the dialog
    And I open the messages
    Then the message "【告警】E2E 组合告警" should show "已满足 · 异常下降：正常区间 ¥" but not "无法判断"
    And the message "【告警】E2E 组合告警" should show "未满足 · 周环比下降超过 50%" but not "无法判断"

  @alert-conditions
  Scenario: An anomaly alert without enough history stays quiet and says why
    Given I am signed in as "alice"
    When I open the "订阅与告警" tab
    And I start a new monthly anomaly alert "E2E 月度异常" on "GMV"
    And I save the alert
    And I run "E2E 月度异常" now
    Then I should be told "「E2E 月度异常」检查完成：未触发，异常波动未判断"
    And the latest run of "E2E 月度异常" should say "历史数据不足，需要连续 8 个月的数据"

  @inbox-race
  Scenario Outline: Opening messages before an alert finishes keeps the latest inbox
    Given I am signed in as "alice"
    When I open the "订阅与告警" tab
    And I start a new alert "<name>" on "GMV" split by "大区" when it drops more than "5" percent
    And I save the alert
    And I open messages during "<name>" with the old list arriving "<order>"
    Then I should see the message "【告警】<name>"
    When I mark the message "【告警】<name>" as read
    Then the message "【告警】<name>" should be read

    Examples:
      | name          | order  |
      | 快速切页告警  | first  |
      | 筛选乱序告警  | last   |

  Scenario: A KPI widget's menu starts an alert on its metric
    Given "sam" has shared a dashboard "E2E 指标卡告警" filtered by "channel" with the widgets:
      | title  | question |
      | 上周GMV | 上周GMV   |
    And I am signed in as "sam"
    When I open the "看板" tab
    And I open the dashboard "E2E 指标卡告警"
    And I set an alert on the widget "上周GMV"
    Then the alert dialog should watch "GMV" every week
    When I save the alert
    Then I should be told "已新建告警「上周GMV告警」"

  Scenario: Viewers receive messages but cannot create subscriptions or alerts
    Given "sam" has run an order count alert "E2E 订单数提醒" for "guest"
    And I am signed in as "guest"
    When I open the "订阅与告警" tab
    Then I should not be offered to create an alert
    When I open the messages
    Then I should see the message "【告警】E2E 订单数提醒"
    When I mark the message "【告警】E2E 订单数提醒" as read
    Then the message "【告警】E2E 订单数提醒" should be read

  @unread-inbox
  Scenario: Only unread messages of the selected type remain until they are read
    Given "sam" has run an order count alert "已处理订单提醒" for "guest"
    And "sam" has run an order count alert "待处理订单提醒" for "guest"
    And I am signed in as "guest"
    When I open the messages
    And I mark the message "【告警】已处理订单提醒" as read
    Then the message "【告警】已处理订单提醒" should be read
    When I filter messages to unread alerts
    Then the unread list includes "【告警】待处理订单提醒" but excludes "【告警】已处理订单提醒"
    When I mark the message "【告警】待处理订单提醒" as read
    Then the unread alerts are empty and I can return to "【告警】待处理订单提醒"

  @unread-inbox @mark-unread
  Scenario: A recipient puts a read alert back into the unread list
    Given "sam" has run an order count alert "稍后处理提醒" for "guest"
    And I am signed in as "guest"
    When I open the messages
    And I mark the message "【告警】稍后处理提醒" as read
    Then the message "【告警】稍后处理提醒" should be read
    When I mark the message "【告警】稍后处理提醒" as unread
    Then the reminder "【告警】稍后处理提醒" is still unread after reloading
    And the page should have no "AA" accessibility violations
    When I mark the message "【告警】稍后处理提醒" as read
    Then the unread alerts are empty and I can return to "【告警】稍后处理提醒"
