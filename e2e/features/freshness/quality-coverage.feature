@quality-coverage
Feature: Recheck the quality coverage of an existing result

  Scenario: A daily check cannot certify an entire week
    Given I am signed in as "sam"
    When I open the "数据集" tab
    And I open the dataset "交易渠道日汇总"
    And I open the editor tab "数据更新"
    Then a new daily quality check changes the cached weekly answer without exposing its key
