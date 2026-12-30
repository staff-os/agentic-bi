package io.staffos.agent.nlq;

import io.staffos.language.Vocabulary;

/** 仅在列举集合或维度成员数的语境中使用。不能用成员量词代替结果单位。 */
final class SpokenMembers {
    private static final Vocabulary LEXICON = Vocabulary.of("spoken");

    static final String NUMBER = "(?:[0-9]{1,3}|[一二三四五六七八九]?十[一二三四五六七八九]?|[一二两三四五六七八九])";
    static final String CLASSIFIER = LEXICON.expand("(?:{{member.counter}})");

    private SpokenMembers() {}
}
