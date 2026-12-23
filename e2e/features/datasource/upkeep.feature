@core @datasource-upkeep
Feature: Keep data sources current
  A steward syncs a source in the background or on a schedule, chooses what to read from a
  workbook, and can put back a file that was replaced by mistake.

  Scenario: Sync in the background and change the schedule
    Given I am signed in as "sam"
    And a data source "维护测试库" with key "e2e_upkeep" connected to "warehouse"
    When I sync its structure by hand
    Then the sync should finish in the background
    When I schedule the sync for "周五" at "04:30"
    Then the activity log should show "修改定时同步"
    When I delete the data source
    Then the data source list should not show "维护测试库"

  Scenario: Import one sheet, replace it with a GBK file and restore it
    Given I am signed in as "sam"
    When I import the sheet "明细" of a workbook as "设备流量明细" with key "e2e_sheets"
    Then the preview should contain "38"
    When I replace the file with a GBK encoded CSV
    Then the preview should contain "防火墙"
    When I restore the previous version of the file
    Then the preview should contain "交换机"
    And the activity log should show "恢复历史文件"
    When I delete the data source
    Then the data source list should not show "设备流量明细"
