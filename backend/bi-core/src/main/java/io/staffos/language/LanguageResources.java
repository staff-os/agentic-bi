package io.staffos.language;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** 从应用自己的类路径加载。显式清单让普通目录、测试和可执行 JAR 使用同一顺序。 */
final class LanguageResources {
    private static final Pattern LOCALE = Pattern.compile("[a-z]{2,3}(?:-[A-Za-z0-9]{2,8})*");
    private static final Pattern SECTION = Pattern.compile("[a-z][a-z0-9_-]{0,47}");
    private static final Pattern KEY =
            Pattern.compile("[a-zA-Z][a-zA-Z0-9_-]*(?:\\.[a-zA-Z][a-zA-Z0-9_-]*)*");
    private static final int MAX_BYTES = 512 * 1024;
    private static final JsonMapper JSON =
            JsonMapper.builder()
                    .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
                    .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .build();
    static final List<String> LANGUAGES = languages();

    private LanguageResources() {}

    private static List<String> languages() {
        try (var stream = LanguageResources.class.getResourceAsStream("languages.txt")) {
            var result =
                    read(Objects.requireNonNull(stream, "缺少语言清单"))
                            .lines()
                            .map(String::strip)
                            .filter(s -> !s.isBlank())
                            .toList();
            if (result.isEmpty()
                    || result.stream().distinct().count() != result.size()
                    || result.stream().anyMatch(s -> !LOCALE.matcher(s).matches())) {
                throw new IllegalStateException("语言清单为空、语言标记非法或重复");
            }
            return result;
        } catch (IOException e) {
            throw new IllegalStateException("无法读取语言清单", e);
        }
    }

    static Map<String, Map<String, List<String>>> load(String section) {
        if (!SECTION.matcher(section).matches()) {
            throw new IllegalArgumentException("无效词典模块");
        }
        var files = new LinkedHashMap<String, Map<String, List<String>>>();
        for (var language : LANGUAGES) {
            String path = language + "/" + section + ".json";
            try (var input = LanguageResources.class.getResourceAsStream(path)) {
                if (input != null) {
                    files.put(language, parse(read(input)));
                }
            } catch (IOException | RuntimeException e) {
                throw new IllegalStateException("语言资源无效 " + path, e);
            }
        }
        if (files.isEmpty()) {
            throw new IllegalArgumentException("未注册词典模块 " + section);
        }
        return java.util.Collections.unmodifiableMap(files);
    }

    private static String read(InputStream input) throws IOException {
        var bytes = input.readNBytes(MAX_BYTES + 1);
        if (bytes.length > MAX_BYTES) {
            throw new IOException("语言资源超长");
        }
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    }

    static Map<String, List<String>> parse(String source) {
        var node = JSON.readTree(source);
        if (node == null || !node.isObject() || node.isEmpty()) {
            throw new IllegalArgumentException("词典须为非空对象");
        }
        var groups = new LinkedHashMap<String, List<String>>();
        for (var entry : node.properties()) {
            String key = entry.getKey();
            var values = entry.getValue();
            if (key.length() > 96
                    || !KEY.matcher(key).matches()
                    || !values.isArray()
                    || values.isEmpty()) {
                throw new IllegalArgumentException("无效词组 " + key);
            }
            var terms = new ArrayList<String>();
            for (var value : values) {
                if (!value.isString()) {
                    throw new IllegalArgumentException("词条必须是字符串 " + key);
                }
                var text = value.asString();
                if (text.isBlank()
                        || !text.equals(text.strip())
                        || text.length() > 128
                        || text.codePoints()
                                .anyMatch(c ->
                                        Character.isISOControl(c)
                                                || Character.getType(c) == Character.FORMAT)) {
                    throw new IllegalArgumentException("词条长度或字符无效 " + key);
                }
                terms.add(text);
            }
            groups.put(key, List.copyOf(terms));
        }
        return java.util.Collections.unmodifiableMap(groups);
    }
}
