package io.staffos.agent.nlq;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** 引号里的名称在分句前作为单个词元隔离。只有成员位置能解出原文，时间词、连接词、字段名不再改写取值。 */
record LanguageInput(String text, List<String> literals) {
    private static final char FIRST = '\uE000';
    private static final int MAX_LITERALS = 10;
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{M}\\p{N} _./-]+");

    static LanguageInput read(String original) {
        var normalized = NormalizedText.of(original);
        var source = normalized.text();
        if (source.chars().anyMatch(c -> c >= FIRST && c < FIRST + MAX_LITERALS)) {
            throw new IllegalArgumentException("保留字符不能作为名称");
        }
        var text = new StringBuilder();
        var terms = new ArrayList<String>();
        for (int i = 0; i < source.length(); i++) {
            char c = source.charAt(i);
            int close =
                    switch (c) {
                        case '"' -> '"';
                        case '\'' ->
                                i > 0 && Character.isLetterOrDigit(source.charAt(i - 1))
                                        ? -1
                                        : '\'';
                        case '“' -> '”';
                        case '«' -> '»';
                        case '「' -> '」';
                        default -> -1;
                    };
            if (close < 0) {
                text.append(c);
                continue;
            }
            int end = source.indexOf(close, i + 1);
            if (end <= i + 1 || terms.size() >= MAX_LITERALS) {
                throw new IllegalArgumentException("缺少成对引号或名称");
            }
            String term = normalized.span(i + 1, end).slice(original);
            if (term.isBlank()
                    || term.length() > 64
                    || !term.equals(term.strip())
                    || term.codePoints().anyMatch(Character::isISOControl)) {
                throw new IllegalArgumentException("无效的成员名称");
            }
            text.append((char) (FIRST + terms.size()));
            terms.add(term);
            i = end;
        }
        return new LanguageInput(
                text.toString().strip().replaceFirst("[?.!。]$", "").strip(), List.copyOf(terms));
    }

    private static boolean placeholder(String token) {
        return token.length() == 1
                && token.charAt(0) >= FIRST
                && token.charAt(0) < FIRST + MAX_LITERALS;
    }

    static boolean validMember(String token) {
        return placeholder(token) || !token.isBlank() && WORD.matcher(token).matches();
    }

    String decode(String token) {
        return placeholder(token) ? literals.get(token.charAt(0) - FIRST) : token;
    }
}
