@core @datasource-connection @datasource
Feature: Connecting a data source
  Data stewards connect databases. The connection is tested before it can be saved, the tables
  are read right after saving, and stewards can browse tables, columns and sample rows.

  Scenario: A steward connects a database and browses its tables
    Given I am signed in as "sam"
    When I open the "数据源" tab
    And I start creating a data source of type "H2 内存库"
    And I fill in the connection form:
      | 显示名称   | 演示库副本 |
      | 标识       | demo_copy  |
      | 内存库名称 | warehouse  |
      | 用户名     | sa         |
    Then saving should wait for a successful connection test
    When I test the connection
    Then the connection test should succeed
    When I save the data source
    Then I should see the data source "演示库副本" with status "可用"
    And the synced tables should include "fct_trade_di"
    When I open the table "fct_trade_di"
    Then I should see the column "pay_amount"
    When I preview the data
    Then I should see sample rows
    And the column "top_buyer_phone" should be masked

  Scenario: A wrong database name is explained before anything is saved
    Given I am signed in as "sam"
    When I open the "数据源" tab
    And I start creating a data source of type "H2 内存库"
    And I fill in the connection form:
      | 显示名称   | 不存在的库 |
      | 标识       | demo_typo  |
      | 内存库名称 | nosuchdb   |
      | 用户名     | sa         |
    And I test the connection
    Then the connection test should fail with "数据库不存在"
    And saving should wait for a successful connection test

  Scenario: An unreachable server is reported as a network problem
    Given I am signed in as "sam"
    When I open the "数据源" tab
    And I start creating a data source of type "MySQL"
    And I fill in the connection form:
      | 显示名称 | 销售库    |
      | 标识     | sales_dw  |
      | 主机     | 127.0.0.1 |
      | 端口     | 1         |
      | 数据库   | sales     |
      | 用户名   | bi_reader |
      | 密码     | secret    |
    And I test the connection
    Then the connection test should fail with "网络不通"
    And the hint should mention "白名单"

  Scenario Outline: A steward can connect directly to <type>
    Given I am signed in as "sam"
    When I open the "数据源" tab
    And I start creating a data source of type "<type>"
    Then the connection form should start with:
      | 端口     | <port> |
      | SSL 模式 | <ssl>  |
    When I fill in the connection form:
      | 显示名称 | 直连库    |
      | 标识     | direct_db |
      | 主机     | 127.0.0.1 |
      | 端口     | 1         |
      | 数据库   | sales     |
      | 用户名   | bi_reader |
      | 密码     | secret    |
    And I test the connection
    Then the connection test should fail with "网络不通"
    And saving should wait for a successful connection test

    Examples:
      | type       | port | ssl      |
      | SQL Server | 1433 | REQUIRED |
      | ClickHouse | 8123 | DISABLED |

  Scenario: Editing a source keeps its stored password
    Given I am signed in as "sam"
    And a data source "待编辑" with key "demo_edit" connected to "warehouse"
    When I edit the data source and rename it to "已改名"
    Then I should see the data source "已改名" with status "可用"
    And the activity log should show "修改"

  Scenario: Another account needs its password typed again
    Given I am signed in as "sam"
    And a data source "换账号" with key "demo_account" connected to "warehouse"
    When I change the account of the data source to "other"
    Then the form should ask for the password again
    And saving should wait for a successful connection test

  Scenario: A source nothing uses can be deleted
    Given I am signed in as "sam"
    And a data source "示例 · 城市订单" with key "demo_delete" connected to "warehouse"
    Then I can cancel deleting the data source "示例 · 城市订单"
    When I delete the data source
    Then the data source list should not show "示例 · 城市订单"

  Scenario: The built-in warehouse is read-only and shows what reads from it
    Given I am signed in as "sam"
    When I open the "数据源" tab
    And I open the data source "演示数仓"
    Then I should be told the source is managed by the deployment
    And I should not be offered to delete it
    When I open the detail tab "引用"
    Then I should see the datasets that use it

  Scenario: A referenced source leads to its datasets instead of offering confirmation
    Given I am signed in as "sam"
    And a data source "订单测试库" with key "demo_in_use" connected to "warehouse"
    When I open the table "fct_traffic_di"
    And I start a dataset from this table
    And I create a draft using this source
    And I open the "数据源" tab
    And I open the data source "订单测试库"
    Then the delete dialog should lead to the referencing draft

  Scenario: Sensitive columns are masked in previews
    Given I am signed in as "sam"
    When I open the "数据源" tab
    And I open the data source "演示数仓"
    And I open the table "fct_trade_di"
    And I preview the data
    Then the column "top_buyer_phone" should be masked

  Scenario: Analysts cannot manage data sources
    Given I am signed in as "alice"
    When I open the "数据源" tab
    Then I should be refused access to data sources

  @datasource-detail
  Scenario Outline: Browse synced fields and jump from search and overview without reading business rows
    Given I am signed in as "sam"
    Then I can locate a field across tables in "<theme>"

    Examples:
      | theme |
      | light |
      | dark  |
