package io.staffos.agent.nlq;

import io.staffos.semantic.model.Dataset;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 「岩壁锚杆安装费」里的「岩壁」来自数据集「岩壁锚杆施工记录」的名称，说的是这份数据本身，不是另加的条件。
 *
 * <p>只认名称开头的词，而且问题里紧接着的文字要与名称里紧接着的一致。名称并列了两个范围时，只说其中一个是在缩小范围，仍要追问。
 */
public final class SourceSubject {
    /** 名称里紧接着的文字至少要对上这么多字。 */
    private static final int NEXT = 2;

    /** 「批发和零售」用连接词并列，「线上线下」「进口出口」相同位置有一个字相同。 */
    private static final Pattern PAIR =
            Pattern.compile(
                    "(?=(?:(\\p{IsHan}{2})[和与及或、/](\\p{IsHan}{2})"
                            + "|((\\p{IsHan})(?!\\4)\\p{IsHan})(\\4\\p{IsHan})"
                            + "|(\\p{IsHan}(\\p{IsHan}))(\\p{IsHan}\\7)))");

    private SourceSubject() {}

    /**
     * @param at 这个词在问题里的位置
     */
    static boolean names(Dataset source, String question, int at, String word) {
        String name = source.name().strip();
        int end = at + word.length();
        if (word.length() < 2
                || name.length() < word.length() + NEXT
                || !name.startsWith(word)
                || end > question.length()
                || narrows(name, word)) {
            return false;
        }
        String next = question.substring(end).replaceFirst("^的", "");
        return next.startsWith(name.substring(word.length(), word.length() + NEXT));
    }

    /** 清掉问题里说这份数据本身的词，不管它前面是否还连着没有识别的取值。 */
    static void blank(Dataset source, String question, StringBuilder left) {
        String name = source.name().strip();
        for (int at = 0; at + NEXT <= question.length(); at++) {
            for (int size = name.length() - NEXT; size >= 2; size--) {
                if (question.startsWith(name.substring(0, size), at)
                        && names(source, question, at, name.substring(0, size))) {
                    Conditions.blank(left, at, at + size);
                    break;
                }
            }
        }
    }

    /** 名称并列了两个范围，而这个词只说了其中一个。 */
    static boolean narrows(String name, String word) {
        Matcher m = PAIR.matcher(name);
        while (m.find()) {
            for (int[] pair : new int[][] {{1, 2}, {3, 5}, {6, 8}}) {
                String one = m.group(pair[0]);
                String other = m.group(pair[1]);
                if (one != null
                        && other != null
                        && !one.equals(other)
                        && word.contains(one) != word.contains(other)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 这个词只说了一份数据名称里并列范围的一个。 */
    public static boolean narrows(List<Dataset> sources, String key, String word) {
        return sources.stream().anyMatch(ds -> ds.key().equals(key) && narrows(ds.name(), word));
    }
}
