package io.staffos.agent.nlq;

import io.staffos.language.Vocabulary;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** 匹配明确的尾部排序要求，方向为空表示没有识别到。 */
public final class SpokenOrder {
    private static final Vocabulary LEXICON = Vocabulary.of("spoken");

    private static final Pattern SUFFIX =
            Pattern.compile(
                    LEXICON.expand(
                            "[，,]?(?:按(?:照)?)?(?:((?:从|由)(?:低[到往]高|小[到往]大|少[到往]多)|升序)|(?:从|由)(?:高[到往]低|大[到往]小|多[到往]少)|降序)(?:排列|排序|排|列(?:出(?:来)?|一遍)?|{{order.show}})?[。?？]?$"));

    private SpokenOrder() {}

    public static @Nullable Boolean direction(String text) {
        var match = SUFFIX.matcher(text);
        return match.find() ? match.group(1) != null : null;
    }

    public static String withoutDirection(String text) {
        return SUFFIX.matcher(text).replaceFirst("");
    }
}
