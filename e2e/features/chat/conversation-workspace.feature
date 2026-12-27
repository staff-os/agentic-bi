@core
Feature: Conversation workspace
  问数 is the home page: a new task greets the user with a big question box, every question gets
  one assistant reply with its status, steps and data source, a question can be limited to chosen
  data, and conversations can be pinned, renamed and deleted.

  Scenario: A new task asks from the big box and the reply shows its status and source
    Given I am signed in as "alice"
    Then I should be greeted as "alice" with a question box
    When I type "上周各大区GMV" and a line break in the question box
    And I send the question with Enter
    Then the reply should be "执行完毕"
    And the reply should name its data source "交易渠道日汇总"
    And I should get an answer table with the column "GMV"
    When I switch the answer to "图表"
    Then I should see a chart

  Scenario: Limit a question to chosen data with @
    Given I am signed in as "sam"
    When I pick the data "库存日快照" with @
    And I ask "上周各大区期末库存"
    Then my question should note it was limited to "库存日快照"
    And I should get an answer table with the column "期末库存"
    When I ask "上周GMV"
    Then I should be told the chosen data has no "GMV"
    When I ask again without the limit
    Then I should get an answer table with the column "GMV"

  @delete-confirm
  Scenario: Pin, rename and delete a conversation
    Given I am signed in as "bob"
    When I ask "上周华南GMV"
    Then I should get an answer table with the column "GMV"
    When I pin the open conversation
    Then the first conversation in the history should be pinned and called "上周华南GMV"
    When I rename the open conversation to "华南周报"
    Then the history should list "华南周报"
    When I delete the open conversation
    Then the history should not list "华南周报"
    And I should be greeted as "bob" with a question box

  Scenario: Ask about one dataset from 我的数据
    Given I am signed in as "sam"
    When I open the "我的数据" tab
    And I choose to ask about "库存日快照"
    Then the question box should be limited to "库存日快照"
