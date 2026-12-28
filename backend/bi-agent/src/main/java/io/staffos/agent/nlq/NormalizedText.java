package io.staffos.agent.nlq;

import java.util.ArrayList;
import java.util.List;

/** 只折叠空白和全角 ASCII。每个规范化边界均可映回原句，大小写在词项匹配时处理。 */
record NormalizedText(String text, List<Integer> boundaries) {
    NormalizedText {
        boundaries = List.copyOf(boundaries);
        if (boundaries.size() != text.length() + 1) {
            throw new IllegalArgumentException("缺少原文位置");
        }
    }

    static NormalizedText of(String original) {
        var normalized = new StringBuilder();
        var offsets = new ArrayList<Integer>();
        offsets.add(0);
        boolean space = false;
        for (int i = 0; i < original.length(); i++) {
            char ch = original.charAt(i);
            boolean blank = Character.isWhitespace(ch) || Character.isSpaceChar(ch);
            if (blank && space) {
                offsets.set(offsets.size() - 1, i + 1);
                continue;
            }
            space = blank;
            if (ch >= '！' && ch <= '～') {
                ch = (char) (ch - '！' + '!');
            }
            normalized.append(blank ? ' ' : ch);
            offsets.add(i + 1);
        }
        return new NormalizedText(normalized.toString(), offsets);
    }

    ParsedRequest.Span span(int start, int end) {
        new ParsedRequest.Span(start, end).slice(text);
        return new ParsedRequest.Span(boundaries.get(start), boundaries.get(end));
    }
}
