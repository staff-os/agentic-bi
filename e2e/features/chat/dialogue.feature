@core @dialogue
Feature: Discover data and understand a metric in the same conversation
  Scenario Outline: Browse, pin and query in <theme>
    Given I am signed in as "sam"
    And I use the "<theme>" theme for analysis
    And I monitor the dialogue for browser errors
    When I ask "有哪些可用的数据集"
    Then the assistant should reply without querying "交易渠道日汇总"
    And the discovery cards should fit in the "<theme>" workspace
    When I pin "交易渠道日汇总" from the assistant
    Then the question box should be limited to "交易渠道日汇总"
    When I inspect "GMV" in the card for "交易渠道日汇总"
    Then the assistant should reply without querying "剔除测试账号"
    And the definition card should fit in the "<theme>" conversation
    When I ask "可以按哪些维度分析？"
    Then the assistant should reply without querying "渠道"
    When I ask "那帮我看看上周各渠道的情况"
    Then my question should note it was limited to "交易渠道日汇总"
    And I should get an answer table with the column "GMV"
    And the answer should be understood as "按渠道拆分"
    And the dialogue should have no browser errors

    Examples:
      | theme |
      | light |
      | dark  |

  Scenario: A delayed submission accepts only one question and keeps the next draft
    Given I am signed in as "sam"
    When I ask "有哪些可用的数据集"
    Then the assistant should reply without querying "交易渠道日汇总"
    When I pin "交易渠道日汇总" from the assistant
    Then repeated Enter during submission sends one pinned question
    And the assistant should reply without querying "渠道"

  @question-conflict
  Scenario Outline: A rejected request (<status>) leaves the question and its scope ready for a manual retry
    Given I am signed in as "sam"
    When I ask "有哪些可用的数据集"
    Then the assistant should reply without querying "交易渠道日汇总"
    When I pin "交易渠道日汇总" from the assistant
    Then a <status> rejection should keep the pinned draft until I resend it
    And the answer should be understood as "按渠道拆分"

    Examples:
      | status |
      | 409    |
      | 429    |

  @question-conflict
  Scenario: A limited event stream reconnects without resending the accepted question
    Given I am signed in as "sam"
    Then a throttled event stream should recover one answer without resubmitting

  Scenario: Discovery waits for the question event and exposes both contract metrics
    Given I am signed in as "sam"
    Then a delayed discovery stream should show one question and two contract metric buttons

  Scenario: Search and multi-select use the same scope as the composer
    Given I am signed in as "sam"
    Then I can search a long discovery reply and change its selection without submitting

  Scenario: An aside after a mixed request keeps the original query frame
    Given I am signed in as "sam"
    When I ask "解释一下GMV口径，再看看上周是多少"
    Then the same reply should include the definition and data for "GMV"
    When I ask "谢谢你"
    Then the assistant should reply without querying "智析助手"
    When I ask "那华东呢"
    Then the answer should be understood as "大区：华东"
    And the answer should say it kept "GMV、上周" from the previous question
    When I reopen the dialogue titled "解释一下GMV口径，再看看上周是多少"
    Then the answer should be understood as "大区：华东"
    And the replay should retain the dialogue and its definition

  Scenario: Metric recommendations only contain permitted fields
    Given I am signed in as "guest"
    When I ask "有哪些可用的数据集"
    Then the assistant should reply without querying "订单数"
    And the latest dialogue should not mention "GMV"
    When I ask "GMV是什么"
    Then the assistant should reply without querying "没有找到"
    And the latest dialogue should not mention "支付金额"

  Scenario: Business recommendations are tied to actual datasets
    Given I am signed in as "sam"
    When I ask "我想了解公司的销售情况，有什么数据可以看"
    Then the assistant should reply without querying "建议先了解"
    And the assistant should reply without querying "GMV"
    And the latest dialogue should not mention "期末库存"
    When I ask "和GMV相关的指标有哪些"
    Then the assistant should reply without querying "订单数"

  Scenario: Asking what the top value is gets figures, not a definition
    Given I am signed in as "sam"
    When I ask "上周GMV最高的渠道是什么"
    Then I should get an answer table with the column "GMV"
    And the answer should be understood as "按渠道拆分"
    When I ask "上周GMV下滑的原因是什么"
    Then I should see an analysis plan running automatically

  @axe @wcag-aa
  Scenario: Accessible data discovery
    Given I am signed in as "sam"
    When I ask "有哪些可用的数据集"
    Then the assistant should reply without querying "交易渠道日汇总"
    And the page should have no "AA" accessibility violations
