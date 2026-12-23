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
