@core @accounts
Feature: Built-in accounts and signing in
  Standalone deployments manage their own accounts: administrators create them, reset
  passwords and disable them, guessing passwords locks an account, and a company identity
  provider can sign people in next to the built-in accounts.

  Scenario: Only administrators manage accounts
    Given I am signed in as "sam"
    Then I should not see the tab "账号管理"
    Given I am signed in as "ada"
    Then I should see the tab "账号管理"

  Scenario: A new user replaces the temporary password before anything else
    Given I am signed in as "ada"
    When I create the account "e2e.new" named "新同事" with the role "分析师"
    Then the account "e2e.new" should be "待修改临时密码"
    When "e2e.new" signs in with the temporary password
    Then I should have to set a new password
    When I reload the page
    Then I should have to set a new password
    When I set the new password "E2e-Own-Pass-1"
    Then I should still be signed in
    And I should not see the tab "账号管理"

  @action-confirm
  Scenario: Resetting a password shows the new password only after confirmation
    Given the account "e2e.reset" named "重置密码测试" is in use
    And I am signed in as "ada"
    When I confirm resetting the password of "e2e.reset"
    Then the account "e2e.reset" should be "待修改临时密码"
    When "e2e.reset" signs in with the temporary password
    Then I should have to set a new password

  Scenario: Disabling an account signs its user out at once
    Given the account "e2e.leaver" named "离职同事" is in use
    And I am signed in as "ada"
    When I disable the account "e2e.leaver"
    Then the account "e2e.leaver" should be "已停用"
    When I go back to "e2e.leaver" and open 我的看板
    Then I should be told on the sign-in page "登录已失效，请重新登录"

  Scenario: Guessing passwords locks the account until an administrator lifts the lock
    Given the account "e2e.locked" named "忘记密码" is in use
    When "e2e.locked" signs in elsewhere with a wrong password 5 times
    Then signing in with the right password should be refused as "密码错误次数过多"
    Given I am signed in as "ada"
    When I unlock the account "e2e.locked"
    Then the account "e2e.locked" should be "正常"

  Scenario: Users change their own password
    Given the account "e2e.self" named "自助改密" is in use
    When I change my password to "E2e-Own-Pass-2"
    Then I should still be signed in
    When I sign out
    And I sign in as "e2e.self" with the password "E2e-Own-Pass-2"
    Then I should still be signed in

  @sso
  Scenario: The company account signs in and returns to the shared link
    Given the company identity provider is running
    And I open the shared address "/?dashboard=missing-e2e" without being signed in
    When I sign in with the company account and cancel there
    Then I should be told on the sign-in page "已取消单点登录"
    When I sign in with the company account as "li.na" named "李娜"
    Then I should still be signed in
    And the address should be "/?dashboard=missing-e2e"
    And I should not be offered to change my password

  @sso @permissions
  Scenario: A company group makes its people members of a user group
    Given the company identity provider is running
    And I am signed in as "ada"
    When I open the "数据权限" tab
    And I open the permission tab "用户与用户组"
    And I create the user group "华南同步" for the company group "/销售/华南" with the attribute "area" = "华南"
    Then I should be told "已保存用户组「华南同步」"
    Given I open the shared address "/" without being signed in
    When I sign in with the company account as "e2e.synced" named "同步用户"
    Then I should still be signed in
    Given I am signed in as "ada"
    When I open the "数据权限" tab
    And I open the permission tab "用户与用户组"
    Then the user "e2e.synced" should have "area：华南" from "用户组"
    And the user "e2e.synced" should be synced into "华南同步"
