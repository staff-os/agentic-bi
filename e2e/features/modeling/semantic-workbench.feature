@core @semantic-workbench
Feature: 语义工作台的概览、建模草案、逻辑视图和语义包

  Scenario: 概览数量随权限变化，草案对已有口径给出防重结论
    Given I am signed in as "sam"
    When I open the "语义工作台" tab
    Then the workbench overview should match the assets I can access
    When I draft metrics from the prompt "ds_trade"
    Then the draft should point "pay_amount" to the existing metric "gmv"
    And I can open the existing metric "gmv" from the draft
    Given I am signed in as "guest"
    When I open the "语义工作台" tab
    Then the workbench overview should match the assets I can access
    And I can neither draft, import nor edit from the workbench

  Scenario: 新建逻辑视图供他人查看，确认后才删除
    Given I am signed in as "sam"
    When I open the "语义工作台" tab
    And I create the logical view "e2e_paid_orders" named "已支付订单视图"
    Then the logical view "e2e_paid_orders" should be listed with 2 columns
    When I create the logical view "e2e_paid_orders" named "重复视图"
    Then the workbench should refuse it because the key is taken
    Given I am signed in as "alice"
    When I open the "语义工作台" tab
    Then I can see the logical view "e2e_paid_orders" but not delete it
    Given I am signed in as "sam"
    When I open the "语义工作台" tab
    And I delete the logical view "e2e_paid_orders" after cancelling once
    Then the logical view "e2e_paid_orders" should be gone from the list and the overview

  Scenario: 语义包先校验再导入，指标变更只进入待治理清单
    Given I am signed in as "sam"
    When I open the "语义工作台" tab
    Then the exported bundle should pass validation
    When I validate a bundle with the logical view "e2e_rejected_view" and a metric on a missing dataset
    Then the bundle should be rejected with the reason and "e2e_rejected_view" not created
    When I import a bundle with the logical view "e2e_bundle_view" and a renamed metric
    Then only the logical view "e2e_bundle_view" should take effect
    When I delete the logical view "e2e_bundle_view" after cancelling once
    Then the logical view "e2e_bundle_view" should be gone from the list and the overview

  Scenario: 逻辑视图加载失败时可重试，不显示为空
    Given I am signed in as "sam"
    When I open the "语义工作台" tab
    And the logical views fail to load once
    Then I should see the failure instead of an empty list and can reload it
