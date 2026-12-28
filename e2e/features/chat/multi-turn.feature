@core
Feature: Multi-turn question answering
  A follow-up reuses what the previous answer was about; every answer shows what it was
  understood as, can be narrowed or widened from there, saved for later and rated.

  Scenario: A follow-up keeps the metric and time of the previous answer
    Given I am signed in as "sam"
    When I ask "上周各大区GMV"
    Then I should get an answer table with the column "GMV"
    When I ask "那华南呢"
    Then the answer should say it kept "GMV、上周" from the previous question
    And the answer should be understood as "大区：华南"
    When I ask that again without the previous question
    Then I should be asked which metric I mean
    When I pick "订单数"
    Then the answer should be understood as "订单数"
    And the answer should be understood as "大区：华南"

  Scenario: Metrics that cannot share a split are explained with questions to ask instead
    Given I am signed in as "sam"
    When I ask "上周各渠道的GMV和期末库存"
    Then I should be told "「期末库存」没有「渠道」维度" and offered:
      | 上周按大区的期末库存和GMV |
      | 上周按渠道的GMV      |
      | 上周的期末库存         |
    When I pick "上周按大区的期末库存和GMV"
    Then the answer should be understood as "按大区拆分"
    And I should get an answer table with the column "期末库存"

  Scenario: Dates, exclusions and limits are answered and can be removed
    Given I am signed in as "sam"
    When I ask "11月除了直播以外GMV超过1万的省份"
    Then the answer should be understood as "2026年11月"
    And the answer should be understood as "渠道：不含直播"
    And the answer should be understood as "GMV超过1万"
    When I remove the condition "GMV超过1万"
    Then the answer should not be understood as "GMV超过1万"
    And the answer should be understood as "渠道：不含直播"
    And the answer should have 7 rows
    When I remove the condition "渠道：不含直播"
    Then the answer should not be understood as "渠道：不含直播"

  @question-calculations
  Scenario: Subtracting two metrics is explained instead of listing them silently
    Given I am signed in as "sam"
    When I ask "上周GMV减去退款金额是多少"
    Then I should be told "还不能直接计算「GMV减去退款金额」" and offered:
      | 上周GMV和退款金额是多少 |
    When I pick "上周GMV和退款金额是多少"
    Then I should get an answer table with the column "退款金额"

  @question-ratio
  Scenario: A share and a ratio say how much they changed
    Given I am signed in as "sam"
    When I ask "上周各渠道GMV占比环比"
    Then I should get an answer table with the column "GMV占比 周环比"
    And the answer should be understood as "占比"
    When I ask "上周退款金额占GMV的比例"
    And I ask "看环比"
    Then I should get an answer table with the column "退款金额/GMV 周环比"
    When I ask "上周GMV占比环比下降超过5%的渠道"
    Then I should be told "比率的变化按百分点计算" and offered:
      | 环比下降超过5个百分点 |

  @question-ratio
  Scenario: One metric is divided by another and the ratio survives a follow-up
    Given I am signed in as "sam"
    When I ask "上周退款金额占GMV比例最高的3个省份"
    Then I should get an answer table with the column "退款金额/GMV"
    And the answer should be understood as "退款金额除以GMV"
    And the answer should have 3 rows
    When I ask "按渠道拆开"
    Then I should get an answer table with the column "退款金额/GMV"
    And the answer should be understood as "按渠道拆分"
    When I remove the condition "退款金额除以GMV"
    Then the answer should not be understood as "退款金额除以GMV"
    When I ask "上周GMV占订单数的比例"
    Then I should be told "单位不同，没有占比" and offered:
      | 上周的GMV除以订单数 |
      | 上周的GMV和订单数   |
    When I pick "上周的GMV除以订单数"
    Then I should get an answer table with the column "GMV/订单数（元/单）"

  @change-rank
  Scenario: Groups are ranked by how much a metric fell, as a rate or as an amount
    Given I am signed in as "sam"
    When I ask "上周GMV环比下降最多的3个省份"
    Then I should get an answer table with the column "GMV 周环比"
    And the answer should be understood as "环比下降最多前3名（按变化率）"
    When I ask "按变化量"
    Then I should get an answer table with the column "GMV 周环比变化量"
    And the answer should be understood as "环比下降最多前3名（按变化量）"
    When I ask "上周GMV环比增长但订单数环比下降的渠道"
    Then the answer should be understood as "GMV环比为正，订单数环比为负"

  @rolling-compare
  Scenario: A rolling period is compared with the period just before it
    Given I am signed in as "sam"
    When I ask "近30天GMV环比"
    Then I should get an answer table with the column "GMV 环比上期"
    And the answer should be understood as "近30天"
    When I ask "上周呢"
    Then I should get an answer table with the column "GMV 周环比"
    When I ask "近4个月订单数环比"
    Then the answer should mention "对比期（2026-04-01 ~ 2026-07-31）没有数据，无法计算环比"

  @rolling-compare
  Scenario: A comparison without earlier data says which dates are missing
    Given I am signed in as "sam"
    When I ask "10月1日到10月7日GMV同比增长多少"
    Then the answer should mention "对比期（2025-10-01 ~ 2025-10-07）没有数据，无法计算同比"
    When I ask "9月GMV环比"
    Then the answer should mention "从 2026-08-17 才有数据，月环比仅供参考"

  @question-calculations
  Scenario: Asking for the lowest value names the lowest one
    Given I am signed in as "sam"
    When I ask "昨天订单数最少的省份是什么"
    Then the answer should mention "订单数最低的是"

  @question-calculations
  Scenario: Shares, daily averages and quarters are calculated
    Given I am signed in as "sam"
    When I ask "上周各渠道GMV占比"
    Then I should get an answer table with the column "GMV占比"
    And the answer should be understood as "占比"
    And the answer should have 4 rows
    When I ask "超过20%的"
    Then the answer should be understood as "GMV占比超过20%"
    When I remove the condition "占比"
    Then the answer should not be understood as "占比"
    And the answer should have 4 rows
    When I ask "上周日均订单数"
    Then I should get an answer table with the column "日均订单数"
    When I ask "今年各季度GMV"
    Then the answer should be understood as "季度趋势"

  @question-calculations
  Scenario: Groups can be picked by their change, the average or their rank
    Given I am signed in as "sam"
    When I ask "上周GMV环比下降超过5%的省份"
    Then the answer should be understood as "GMV环比下降超过5%"
    And the answer should have 3 rows
    When I ask "上周GMV高于平均值的省份"
    Then the answer should have 4 rows
    When I ask "上周GMV前20%的省份"
    Then the answer should have 2 rows
    When I ask "上周GMV下降的省份"
    Then I should be told "要和哪一期比较" and offered:
      | 环比下降 |
      | 同比下降 |
    When I pick "环比下降"
    Then the answer should be understood as "GMV环比为负"

  Scenario: Words nobody recognized are pointed out instead of ignored
    Given I am signed in as "sam"
    When I ask "上周新客各渠道的GMV"
    Then I should be told "没有识别到「新客」" and offered:
      | 上周各渠道的GMV |
    When I pick "上周各渠道的GMV"
    Then the answer should be understood as "按渠道拆分"

  @dialogue @clarification-edit
  Scenario Outline: Confirm the full alternative once when a measure is unknown
    Given I am signed in as "sam"
    When I ask "<question>"
    Then I should be told "没有识别到「验收压仓量」" and offered:
      | 上周各品类的期末库存 |
    When I pick "上周各品类的期末库存"
    Then I should get an answer table with the column "期末库存"
    And the answer should be understood as "按品类拆分"
    And the answer should be understood as "上周"

    Examples:
      | question         |
      | 上周各品类验收压仓量     |
      | 上周各品类验收压仓量是多少  |
      | 上周各品类验收压仓量！    |

  @clarification-edit
  Scenario: Do not offer the original unsupported comparison or a ranking without its limit
    Given I am signed in as "sam"
    When I ask "上周GMV超过订单数3倍的省份"
    Then I should be told "比较条件" and offered:
      | 编辑原问题 |
    When I start a new conversation
    And I ask "上周各渠道期末库存前3名"
    Then I should be told "没有「渠道」维度" and offered:
      | 上周按大区的期末库存前3名 |
      | 上周按品类的期末库存前3名 |
    When I pick "上周按品类的期末库存前3名"
    Then I should get an answer table with the column "期末库存"
    And the answer should have 3 rows

  @clarification-edit
  Scenario: Switching to an incompatible metric keeps the period and the selected replacement group
    Given I am signed in as "sam"
    When I ask "上周各渠道订单数"
    Then I should get an answer table with the column "订单数"
    When I ask "换成库存"
    And I pick "上周按品类的期末库存"
    Then I should get an answer table with the column "期末库存"
    And the answer should be understood as "按品类拆分"
    And the answer should be understood as "上周"

  @dialogue @clarification-edit
  Scenario: A unit conflict can be edited without dropping a requirement or submitting a query
    Given I am signed in as "sam"
    When I ask "昨天订单数一共多少美元"
    Then I can revise "昨天订单数一共多少美元" without overwriting my draft or requesting numbers
    When I ask "昨天按渠道统计订单数"
    Then I should get an answer table with the column "订单数"

  @metric-requirements
  Scenario Outline: A different measure requires a choice before showing figures
    Given I am signed in as "sam"
    When I ask "<question>"
    Then I should be told "<reason>" and offered:
      | <alternative> |
    When I pick "<alternative>"
    Then I should get an answer table with the column "<metric>"
    And the answer should be understood as "上周"

    Examples:
      | question | reason            | alternative | metric |
      | 上周期末库存金额 | 「期末库存」的单位是「件」 | 上周期末库存 | 期末库存 |
      | 上周GMV利润率 | 无法回答「利润率」 | 上周GMV | GMV |

  Scenario: Suggested follow-ups and removable conditions
    Given I am signed in as "sam"
    When I ask "上周各大区GMV"
    And I click the suggested follow-up "按省份拆开"
    Then the answer should be understood as "按省份拆分"
    And the answer should have 7 rows
    When I remove the condition "按省份拆分"
    Then the answer should not be understood as "按省份拆分"
    And the answer should have 1 rows

  Scenario: A follow-up still only shows what the analyst may see
    Given I am signed in as "alice"
    When I ask "上周各大区GMV"
    And I click the suggested follow-up "按省份拆开"
    Then the answer should only contain the rows:
      | 上海 |
      | 江苏 |
      | 浙江 |

  Scenario: A saved question is offered again
    Given I am signed in as "bob"
    When I ask "上周GMV"
    And I ask "那华南呢"
    And I save the answer's question
    Then I should be told it was saved as "上周华南的GMV"
    When I start a new conversation
    Then I should see "上周华南的GMV" among my saved questions
    When I ask my saved question "上周华南的GMV"
    Then the answer should be understood as "大区：华南"

  @steward
  Scenario: A steward sees a down-rated answer and reproduces it
    Given I am signed in as "bob"
    When I ask "近7天订单数"
    And I ask "那直播呢"
    And I rate the answer down because "时间不对" with "想看本月"
    Then I should be thanked for the feedback
    Given I am signed in as "sam"
    When I open the "口径治理" tab
    And I open the governance section "问数反馈"
    Then I should see feedback from "bob" on "近7天直播的订单数" because "时间不对"
    When I reproduce the question "近7天直播的订单数"
    Then the answer should be understood as "渠道：直播"

  @verified-question
  Scenario: A down-rated question is corrected once and answered right the next time
    Given I am signed in as "bob"
    When I ask "上周GMV分布"
    Then the answer should have 1 rows
    When I rate the answer down because "筛选或拆分不对" with "要分省份看"
    Then I should be thanked for the feedback
    Given I am signed in as "sam"
    When I open the "口径治理" tab
    And I open the governance section "问数反馈"
    And I correct the question "上周GMV分布" to "上周各省份的GMV"
    Then the trial should have 7 rows and be understood as "按省份拆分"
    When I publish the correction
    And I open the governance section "已验证问句"
    Then the verified question "上周GMV分布" should be "已生效"
    Given I am signed in as "bob"
    When I start a new conversation
    And I ask "上周GMV分布"
    Then the answer should come from the verified question "上周GMV分布"
    And the answer should only contain the rows:
      | 广东 |
      | 福建 |
    Given I am signed in as "sam"
    When I open the "口径治理" tab
    And I open the governance section "已验证问句"
    And I disable the verified question "上周GMV分布"
    Then the verified question "上周GMV分布" should be "已停用"
    When I disable the verified question "上周各省份的GMV"
    Then the verified question "上周各省份的GMV" should be "已停用"
    Given I am signed in as "bob"
    When I start a new conversation
    And I ask "上周GMV分布"
    Then the answer should have 1 rows
