package io.staffos.app;

import static org.assertj.core.api.Assertions.assertThat;

import io.staffos.language.Vocabulary;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import tools.jackson.dataformat.yaml.YAMLMapper;

/** 只读取源码、生产资源和仓库内公开的固定回归集。 */
class LanguagePackTest {
    private static final Path BACKEND = Path.of("..");
    private static final Path PACKS =
            BACKEND.resolve("bi-core/src/main/resources/io/staffos/language");
    private static final Pattern STRING =
            Pattern.compile("\"(?:[^\"\\\\]|\\\\.)*+\"(?:\\s*\\+\\s*\"(?:[^\"\\\\]|\\\\.)*+\")*");
    private static final Pattern SECTION =
            Pattern.compile("Vocabulary\\s+LEXICON\\s*=\\s*Vocabulary\\.of\\(\"([a-zA-Z0-9_-]+)\"");
    private static final Pattern TEMPLATE =
            Pattern.compile("LEXICON\\.expand\\(\\s*(" + STRING.pattern() + ")");
    private static final Pattern SLOT = Pattern.compile("\\{\\{([a-zA-Z0-9_.-]+)}}");
    private static final String TERM = "[\\p{L}][\\p{L}\\p{N}_-]*(?: [\\p{L}]+)*";
    private static final Pattern LIST =
            Pattern.compile(
                    "(?:^|(?<=\\|)|(?<=\\()|(?<=\\(\\?:)|(?<=\\(\\?i\\))|(?<=\\(\\?iu\\)))("
                            + TERM
                            + "(?:\\|"
                            + TERM
                            + "){5,})(?=\\||\\)|$)");
    private static final Pattern COLLECTION =
            Pattern.compile(
                    "(?:List|Set)\\.of\\(\\s*((?:\"" + TERM + "\",\\s*){5,}\"" + TERM + "\")");

    @Test
    void productCodeDoesNotSpecialCaseRegressionQuestions() throws IOException {
        var forbidden = new HashSet<String>();
        var questions =
                YAMLMapper.builder()
                        .build()
                        .readTree(
                                Files.readString(Path.of("src/test/resources/eval/questions.yaml")))
                        .get("questions");
        for (var question : questions) {
            forbidden.add(question.get("id").asString());
            // 短词可能同时是合法的指标名称或词义。整句复制和题号由门禁拦截。
            String text = question.get("q").asString().strip();
            if (text.length() > 6) {
                forbidden.add(text);
            }
        }
        assertThat(forbidden).isNotEmpty();
        var violations = new ArrayList<String>();
        try (var sources = Files.walk(BACKEND, 16)) {
            for (var file :
                    sources.filter(p ->
                                    p.toString()
                                            .replace('\\', '/')
                                            .matches(".*/src/main/.*\\.(java|json)"))
                            .toList()) {
                var strings = STRING.matcher(Files.readString(file));
                while (strings.find()) {
                    String raw = strings.group();
                    String text =
                            raw.substring(1, raw.length() - 1).replaceAll("\"\\s*\\+\\s*\"", "");
                    if (forbidden.contains(text.strip())) {
                        violations.add(file.toString());
                        break;
                    }
                }
            }
        }
        assertThat(violations).as("生产代码和词义配置中不得写入固定回归题").isEmpty();
    }

    @Test
    void everyLanguageDirectoryIsRegisteredAndCanBeRead() throws IOException {
        try (var paths = Files.list(PACKS)) {
            assertThat(paths.filter(Files::isDirectory).map(p -> p.getFileName().toString()))
                    .containsExactlyInAnyOrderElementsOf(Vocabulary.languages());
        }
        for (String language : Vocabulary.languages()) {
            try (var files = Files.list(PACKS.resolve(language))) {
                for (var file : files.toList()) {
                    String name = file.getFileName().toString();
                    assertThat(name).endsWith(".json");
                    var terms = Vocabulary.of(name.substring(0, name.length() - 5), language);
                    assertThat(terms.keys("")).as(name).isNotEmpty();
                }
            }
        }
    }

    @Test
    void vocabularyBelongsInResources() throws IOException {
        var violations = new ArrayList<String>();
        for (String module : List.of("bi-agent", "bi-domain", "bi-app", "bi-core")) {
            var root = BACKEND.resolve(module + "/src/main/java/io/staffos");
            try (var files = Files.walk(root)) {
                for (var file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                    String source = Files.readString(file);
                    String path = file.toString().replace('\\', '/');
                    if (path.contains("/agent/")
                            || path.contains("/modeling/")
                            || path.contains("/intelligence/")
                            || path.contains("/language/")) {
                        check(file, source, violations);
                    }
                }
            }
        }
        assertThat(violations).as("请将语言词表放入语言资源，Java 保留语法和语义约束").isEmpty();
    }

    private static void check(Path file, String source, List<String> violations) {
        var section = SECTION.matcher(source);
        if (section.find()) {
            var vocabulary = Vocabulary.of(section.group(1));
            var templates = TEMPLATE.matcher(source);
            while (templates.find()) {
                var slots = SLOT.matcher(templates.group(1).replaceAll("\"\\s*\\+\\s*\"", ""));
                while (slots.find()) {
                    assertThat(vocabulary.has(slots.group(1)))
                            .as("%s 词组 %s", file, slots.group(1))
                            .isTrue();
                }
            }
        }
        var strings = STRING.matcher(source);
        while (strings.find()) {
            String raw = strings.group();
            if (raw.indexOf('|') < 0) {
                continue;
            }
            String literal = raw.substring(1, raw.length() - 1).replaceAll("\"\\s*\\+\\s*\"", "");
            var list = LIST.matcher(literal);
            while (list.find()) {
                if (!list.group(1).matches("[A-Z_0-9|]+")) {
                    violations.add(file.getFileName() + " " + list.group(1));
                }
            }
        }
        var words = COLLECTION.matcher(source);
        while (words.find()) {
            if (words.group().matches("(?s).*\\p{IsHan}.*")) {
                violations.add(file.getFileName() + " " + words.group(1));
            }
        }
    }

    @Test
    void concatenationDoesNotHideWordLists() {
        var violations = new ArrayList<String>();
        check(Path.of("示例"), "\"(?:first|second|third\" + \"|fourth|fifth|sixth)\"", violations);
        assertThat(violations).hasSize(1);
    }
}
