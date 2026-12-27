@core @dashboard-versions
Feature: Dashboard version history
  Every publish is kept. The owner and administrators can look at an old version with their own data
  permissions and copy it back into the draft; viewers see it only after it is published again.

  @action-confirm
  Scenario: Discarding changes requires confirmation and cancellation keeps the edits
    Given "alice" has shared a dashboard "销售趋势月报" filtered by "channel" with the widgets:
      | title    | question       |
      | 各大区GMV | 上周各大区的GMV |
    And I am signed in as "alice"
    When I open the "看板" tab
    And I open the dashboard "销售趋势月报"
    And I start editing the dashboard
    Then I can cancel or confirm discarding my dashboard changes

  @action-confirm
  Scenario: An old version is previewed, restored to the draft and published again
    Given "alice" has shared a dashboard "E2E 版本一" filtered by "channel" with the widgets:
      | title    | question      |
      | 各大区GMV | 上周各大区的GMV |
      | 上周GMV   | 上周GMV        |
    And "alice" has republished the dashboard "E2E 版本一" as "E2E 版本二" with only the widget "上周GMV"
    And I am signed in as "ada"
    When I open the "看板" tab
    And I open the dashboard "E2E 版本二"
    And I open the version history
    And I preview version 1
    Then the widget "各大区GMV" should still show "华东" and "华南"
    Given I am signed in as "alice"
    When I open the "看板" tab
    And I open the dashboard "E2E 版本二"
    And I open the version history
    Then the version history should list:
      | version | current | title     | by    |
      | 第 2 版  | 当前发布  | E2E 版本二 | alice |
      | 第 1 版  |         | E2E 版本一 | alice |
    When I preview version 1
    Then the widget "各大区GMV" should show "华东" but not "华南"
    When I restore version 1
    Then the draft should hold version 1
    And "bob" should find the dashboard "E2E 版本二" but not "E2E 版本一"
    When I publish the dashboard
    Then the dashboard should be published
    And "bob" should find the dashboard "E2E 版本一" but not "E2E 版本二"
    Given I am signed in as "bob"
    When I open the "看板" tab
    And I open the dashboard "E2E 版本一"
    Then the widget "各大区GMV" should show "华南" but not "华东"
    And I should not be offered the version history

  Scenario: Restoring over someone else's edit asks to look again first
    Given "alice" has shared a dashboard "E2E 冲突一" filtered by "channel" with the widgets:
      | title  | question |
      | 上周GMV | 上周GMV   |
    And "alice" has republished the dashboard "E2E 冲突一" as "E2E 冲突二" with only the widget "上周GMV"
    And I am signed in as "alice"
    When I open the "看板" tab
    And I open the dashboard "E2E 冲突二"
    And I open the version history
    And I preview version 1
    And "ada" saves the draft of the dashboard "E2E 冲突二" as "E2E 冲突 管理员改过"
    And I restore version 1
    Then the dashboard should refuse with "看板刚被其他人修改，草稿没有变化"
    When I restore version 1
    Then the draft should hold version 1

  Scenario: A version using a metric that went offline explains what to repair
    Given "sam" has shared a dashboard "E2E 失效一" filtered by "channel" with the widgets:
      | title  | question  |
      | 上周GMV | 上周GMV    |
      | 失效指标 | 上周的期末库存 |
    And "sam" has republished the dashboard "E2E 失效一" as "E2E 失效二" with only the widget "上周GMV"
    And the metric "stock_qty" has gone offline
    And I am signed in as "sam"
    When I open the "看板" tab
    And I open the dashboard "E2E 失效二"
    And I open the version history
    And I preview version 1
    Then version 1 should warn "组件「失效指标」：指标「期末库存」已下线"
    And the widget "上周GMV" should show a figure
    And the widget "失效指标" should say "指标「期末库存」已下线"
    And the preview of version 1 should fit a phone screen
    When I restore version 1
    Then the draft should hold version 1
    When I publish the dashboard
    Then the dashboard should refuse with "组件「失效指标」：指标「期末库存」已下线"
    When I remove the widget "失效指标"
    And I publish the dashboard
    Then the dashboard should be published
