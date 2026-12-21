@phase-three @core
Feature: Semantic discovery, metric relationships and time series
  Scenario Outline: Explore a metric and run analytics in <theme>
    Given I am signed in as "sam"
    When I explore the semantic catalog and the time series in "<theme>"

    Examples:
      | theme |
      | light |
      | dark  |
