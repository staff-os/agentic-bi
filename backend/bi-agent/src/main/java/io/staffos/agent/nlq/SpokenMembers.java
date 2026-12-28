package io.staffos.agent.nlq;

/** 仅在列举集合或维度成员数的语境中使用。不能用成员量词代替结果单位。 */
final class SpokenMembers {
    static final String NUMBER = "(?:[0-9]{1,3}|[一二三四五六七八九]?十[一二三四五六七八九]?|[一二两三四五六七八九])";
    static final String CLASSIFIER =
            "(?:个|家|种|类|项|处|座|条|间|所|组|台|栋|站|名|位|部|批|支|场|辆|套|单|份|区|点|本|张|宗|笔)";

    private SpokenMembers() {}
}
