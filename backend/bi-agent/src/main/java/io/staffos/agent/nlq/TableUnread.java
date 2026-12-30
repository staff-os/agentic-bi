package io.staffos.agent.nlq;

import io.staffos.agent.nlq.TableVocabulary.Column;
import io.staffos.language.Vocabulary;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.regex.Pattern;

/** 单表识别没有用到的词。漏掉品牌、单位或地址会多取别的记录，所以有剩余内容时先追问。 */
final class TableUnread {
    private static final Vocabulary LEXICON = Vocabulary.of("table");

    private TableUnread() {}

    /** 只移除通用语法词。业务对象和动作必须先与当前授权列、取值或表主题核对。 */
    private static final Pattern ORDINARY =
            Pattern.compile(
                    String.join(
                            "|",
                            "(?:要|需要)?" + LEXICON.rx("target.verb") + "(?=多少|几)",
                            LEXICON.expand(
                                    "麻烦|抱歉|百分之几|个?百分点|第几|[一两]职|[一两二三][个家座本种款]|{{unread.description}}|查一?下|查看|查|看看|看一?下|看|问一?下|问|说一?下|算一?下"),
                            LEXICON.alternatives("unread.modal"),
                            LEXICON.alternatives("unread.reference"),
                            LEXICON.expand("{{unread.total}}|平均值?|最大值?|最小值?|{{unread.operation}}"),
                            LEXICON.alternatives("unread.relation"),
                            LEXICON.expand("[台件套册个家]数|{{unread.attribute}}"),
                            "(?<![\\p{IsHan}])[个家部只支座款条笔种名位项辆行间档张艘单台套件把本瓶份根枚次块盒包页集天年户公里斤双对箱桶袋卷盏](?![\\p{IsHan}]{2})",
                            "[的了吗呢吧啊呀哦嘛呗哒啦噢诶欸嗯哈我你您他她它是为在有和与及或以从到给把将被由对就都也还又再只才却但其某每各上下中里内外间后前总共得着过来去吃做能会好大约跟向于,。?!:;、.()\"'“”]"));

    private static final Pattern CONTENT =
            Pattern.compile(
                    "[\\p{IsHan}]{2,}|[a-z0-9%][\\p{IsHan}a-z0-9%.-]*|[\\p{IsHan}][a-z0-9]+|[新老旧男女未无非净]");

    /** 片段里除了日常说法还有内容。 */
    static boolean meaningful(String text) {
        return CONTENT.matcher(ORDINARY.matcher(text).replaceAll(" ")).find();
    }

    /**
     * @param rest 已经识别的部分替换成空格后的问题
     * @param used 返回对象和条件用到的列，问题里提到这些列名不算没读懂
     */
    static List<String> words(String rest, Collection<Column> used, TableVocabulary dict) {
        var text = new StringBuilder(rest);
        for (var column : used) {
            for (String term : column.labels()) {
                if (term.length() < 2) {
                    continue;
                }
                for (int at = text.indexOf(term);
                        at >= 0;
                        at = text.indexOf(term, at + term.length())) {
                    text.replace(at, at + term.length(), " ".repeat(term.length()));
                }
            }
            String label = TableVocabulary.normalize(column.name());
            for (int size = Math.min(label.length(), 12); size >= 2; size--) {
                for (int i = 0; i + size <= label.length(); i++) {
                    String part = label.substring(i, i + size);
                    if (part.matches("[\\p{IsHan}a-z]+")) {
                        for (int at = text.indexOf(part); at >= 0; at = text.indexOf(part)) {
                            text.replace(at, at + size, "，".repeat(size));
                        }
                    }
                }
            }
        }
        List<String> words = new ArrayList<>();
        dict.brief().stream().filter(name -> rest.contains(name)).forEach(words::add);
        var m = CONTENT.matcher(ORDINARY.matcher(text).replaceAll(" "));
        while (m.find()) {
            if (!dict.theme().contains(m.group())) {
                words.add(m.group());
            }
        }
        return words;
    }
}
