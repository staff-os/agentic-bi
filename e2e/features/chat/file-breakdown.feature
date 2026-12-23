@core @file-breakdown
Feature: Resolve repeated business dimensions against the selected data
  Scenario: File positions are distinct even when labels or metric prefixes overlap
    Given I am signed in as "sam"
    And three files with overlapping dimension names have been modeled
    When I open the "我的数据" tab
    And I choose to ask about "验收设备浏览"
    And I ask "上周设备浏览量，按设备拆开"
    Then the newest breakdown should show "设备" with "甲" 35 and "乙" 15
    When I ask "按工单号拆开"
    Then the newest breakdown should show "工单号" with "002" 35 and "003" 15
    When I open the "我的数据" tab
    And I choose to ask about "验收设备采集"
    And I ask "上周设备采集量"
    Then I should get an answer table with the column "设备采集量"
    When I ask "按设备拆开"
    Then the newest breakdown should show "设备" with "甲" 70 and "乙" 30
    When I open the "我的数据" tab
    And I choose to ask about "验收城市客流"
    And I ask "上周各城市的城市客流量"
    Then the newest breakdown should show "城市" with "上海" 51 and "杭州" 37
    When I start a new conversation
    And I ask "上周设备采集量，按设备拆开"
    Then the newest breakdown should show "设备" with "甲" 70 and "乙" 30

  Scenario: A question limited to one flat dataset can use time and ranking and be followed up
    Given I am signed in as "sam"
    And three files with overlapping dimension names have been modeled
    When I open the "我的数据" tab
    And I choose to ask about "验收设备浏览"
    And I ask "近两周哪些设备的设备浏览量最高，列出前2个"
    Then the newest breakdown should show "设备" with "甲" 35 and "乙" 15
    When I ask "按工单号拆开"
    Then the newest breakdown should show "工单号" with "002" 35 and "003" 15
