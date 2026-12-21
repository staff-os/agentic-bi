@core @impact
Feature: 发布前影响核验
  Scenario Outline: 评审人只试编译受影响的查询，不切换默认口径
    Given I am signed in as "ada"
    When I inspect a proposed conversion definition in "<theme>"
    Then the published conversion definition should be unchanged

    Examples:
      | theme |
      | light |
      | dark  |
