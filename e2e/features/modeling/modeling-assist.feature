@modeling-assist
Feature: Hints while modeling a dataset
  The editor finds joins by comparing values, reports what changed in the data and drafts texts.
  It only proposes: nothing enters the dataset until the steward picks it.

  Scenario: A lookup table is found although its column has another name
    Given I am signed in as "sam"
    When I open the "数据集" tab
    And I create a dataset "访问来源" with key "e2e_assist" from the query "SELECT dt, region_code AS prov, channel, page_view FROM fct_traffic_di"
    And I look for joins by value
    Then the join "prov" to "dim_region" should be recommended with "100.0%"
    And the page should have no "AA" accessibility violations
    When I use the recommended join "prov" to "dim_region"
    Then the join "dim_region" should pass its check

  Scenario: New values in the data are reviewed after publishing
    Given I am signed in as "sam"
    When I open the "数据集" tab
    And I create a dataset "来源变化" with key "e2e_changes" from the query "SELECT dt, channel AS way, page_view FROM fct_traffic_di WHERE channel IN ('搜索', '推荐')"
    And I collect the values of the field "way"
    And I change the query to "SELECT dt, channel AS way, page_view FROM fct_traffic_di"
    And I publish the dataset
    Then the dataset should be published
    When I close the publish dialog
    And I check the dataset for changes
    Then 2 changes should wait for review
    And the page should have no "AA" accessibility violations
    When I ignore the new value "线下"
    And I take in the new value "直播"
    Then no changes should wait for review

  Scenario: Texts drafted by the model are checked and picked by the steward
    Given I am signed in as "sam"
    When I open the "数据集" tab
    And I create a dataset "说明草稿" with key "e2e_texts" from the query "SELECT dt, channel AS origin, visitor_phone, page_view FROM fct_traffic_di"
    And I draft texts with a local model that answers "访客来源" and "引流方式、GMV" for "origin"
    Then the synonym "GMV" should be refused and "引流方式" offered
    And the page should have no "AA" accessibility violations
    When I take the drafted texts with the synonym "引流方式"
    Then the field "origin" should be described as "访客来源"
    And the dimension of "origin" should have the synonym "引流方式"
