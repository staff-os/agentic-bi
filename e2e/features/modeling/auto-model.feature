@auto-model
Feature: Review verified modeling suggestions on the same physical data
  @core
  Scenario Outline: Review join evidence before adopting a change
    Given I am signed in as "sam"
    When I open the "数据集" tab
    And I create a dataset "建议流量<theme>" with key "suggest_<theme>" from the table "fct_traffic_di"
    And I review the modeling advice in "<theme>"
    Then I can undo the suggestions without changing the stored draft
    Examples:
      | theme |
      | light |
      | dark  |

  @modeling-cost
  Scenario: Compare the effort to model traffic and inventory tables
    Given I am signed in as "sam"
    When I open the "数据集" tab
    And I compare the two modeling paths using separate drafts

  @auto-publish
  Scenario: A confirmed suggestion survives save and the standard publishing checks
    Given I am signed in as "sam"
    When I open the "数据集" tab
    And I create a dataset "辅助流量测试" with key "auto_flow" from the table "fct_traffic_di"
    And I review the modeling advice in "light"
    And I save and close the proposed model
    And I open the dataset "辅助流量测试"
    Then the automatic relationship still requires a publishing check
    When I publish the dataset
    Then the dataset should be published
    When I ask the suggested question "近7天各渠道的浏览量"
    Then I should get an answer table with the column "浏览量"
    And the answer should state the caliber "auto_flow_page_view@v1"

  @relation-audit
  Scenario Outline: An administrator explicitly checks the saved and the published relationship
    Given I am signed in as "ada"
    When I open the "数据集" tab
    And I create a dataset "关联核验<theme>" with key "audit_<theme>" from the table "fct_traffic_di"
    And I review the modeling advice in "<theme>"
    And I approve a full relationship audit in "<theme>"
    Then the dataset should be published
    And the published relationship can be checked again without republishing
    Examples:
      | theme |
      | light |
      | dark  |
