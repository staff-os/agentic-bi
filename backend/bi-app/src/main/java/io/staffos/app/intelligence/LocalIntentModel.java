package io.staffos.app.intelligence;

import io.staffos.agent.nlq.NluPredictor;
import io.staffos.agent.route.Intent;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.CancellationException;
import java.util.regex.Pattern;

/** 仅做本地意图分类。特征、标签和校准与 scripts/nlu/train.py 同步版本发布。 */
public final class LocalIntentModel implements NluPredictor {
    public static final String VERSION = "bi-intent-1";
    public static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final Intent[] LABELS = Intent.values();
    private static final Pattern FIELDS = Pattern.compile("[a-z0-9]+|[\\u3400-\\u9fff]+");
    private static final Pattern WORD = Pattern.compile("[a-z]+");
    private static final Pattern FEATURE =
            Pattern.compile("w:[a-z]+|c:[a-z0-9\\u3400-\\u9fff ^$]{1,3}");
    private final Map<String, double[]> weights;
    private final Map<Language, Threshold> thresholds;

    private record Threshold(double minimum, double margin) {}

    private LocalIntentModel(Map<String, double[]> weights, Map<Language, Threshold> thresholds) {
        this.weights = Map.copyOf(weights);
        this.thresholds = Map.copyOf(thresholds);
    }

    public static LocalIntentModel load(Path path) throws IOException {
        if (!Files.isRegularFile(path)) {
            throw invalid();
        }
        try (var input = Files.newInputStream(path)) {
            return load(input.readNBytes(MAX_BYTES + 1));
        }
    }

    /** 若装配层配置了摘要，直接传入同一份已核验的字节，避免重新打开文件。 */
    public static LocalIntentModel load(byte[] data) throws IOException {
        if (data.length > MAX_BYTES || data.length == 0 || data[data.length - 1] != '\n') {
            throw invalid();
        }
        String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString();
        try (var reader = new BufferedReader(new StringReader(text))) {
            if (!("nlu-intent/v1\t" + VERSION).equals(reader.readLine())
                    || !String.join("\t", Arrays.stream(LABELS).map(Intent::name).toList())
                            .equals(reader.readLine())) {
                throw invalid();
            }
            var thresholds = new EnumMap<Language, Threshold>(Language.class);
            for (var lang : List.of(Language.ZH, Language.EN, Language.MIXED)) {
                String line = reader.readLine();
                if (line == null) {
                    throw invalid();
                }
                String[] parts = line.split("\t", -1);
                if (parts.length != 3 || !parts[0].equals(lang.name())) {
                    throw invalid();
                }
                thresholds.put(lang, new Threshold(number(parts[1], 0, 1), number(parts[2], 0, 1)));
            }
            thresholds.put(Language.UNKNOWN, new Threshold(1, 1));
            var weights = new HashMap<String, double[]>();
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.length() > 1024 || weights.size() >= 20000) {
                    throw invalid();
                }
                String[] parts = line.split("\t", -1);
                if (parts.length != LABELS.length + 2 || !FEATURE.matcher(parts[0]).matches()) {
                    throw invalid();
                }
                double[] row = new double[LABELS.length + 1];
                row[0] = number(parts[1], 1, 100);
                for (int i = 1; i < row.length; i++) {
                    row[i] = number(parts[i + 1], -100, 100);
                }
                if (weights.putIfAbsent(parts[0], row) != null) {
                    throw invalid();
                }
            }
            if (weights.isEmpty()) {
                throw invalid();
            }
            return new LocalIntentModel(weights, thresholds);
        }
    }

    private static double number(String input, double low, double high) throws IOException {
        try {
            double value = Double.parseDouble(input);
            if (!Double.isFinite(value) || value < low || value > high) {
                throw invalid();
            }
            return value;
        } catch (NumberFormatException e) {
            throw invalid();
        }
    }

    private static IOException invalid() {
        return new IOException("意图模型包格式、版本或参数无效");
    }

    @Override
    public Prediction predict(String text, Language language, long deadlineNanos) {
        checkTime(deadlineNanos);
        if (text.isBlank() || text.length() > 2000) {
            throw new IllegalArgumentException("意图模型输入长度无效");
        }
        var features = features(text, deadlineNanos);
        double[] logits = new double[LABELS.length];
        double norm = 0;
        for (var row : features) {
            norm += row[0] * row[0];
        }
        if (norm > 0) {
            double scale = Math.sqrt(norm);
            for (var row : features) {
                double value = row[0] / scale;
                for (int i = 0; i < LABELS.length; i++) {
                    logits[i] += value * row[i + 1];
                }
            }
        }
        checkTime(deadlineNanos);
        var threshold = thresholds.get(language);
        return new Prediction(VERSION, softmax(logits), threshold.minimum(), threshold.margin());
    }

    /** 与训练端统一小写、分段、去重以及排序，空输入特征得到均匀分布。 */
    private List<double[]> features(String text, long deadline) {
        var tokens = new TreeSet<String>();
        var segments = FIELDS.matcher(text.toLowerCase(Locale.ROOT));
        var normalized = new StringBuilder("^");
        while (segments.find()) {
            if (normalized.length() > 1) {
                normalized.append(' ');
            }
            normalized.append(segments.group());
        }
        normalized.append('$');
        var words = WORD.matcher(normalized);
        while (words.find()) {
            tokens.add("w:" + words.group());
        }
        for (int start = 0; start < normalized.length(); start++) {
            if ((start & 63) == 0) {
                checkTime(deadline);
            }
            for (int n = 1; n <= 3 && start + n <= normalized.length(); n++) {
                tokens.add("c:" + normalized.substring(start, start + n));
            }
        }
        var result = new ArrayList<double[]>();
        for (var token : tokens) {
            var row = weights.get(token);
            if (row != null) {
                result.add(row);
            }
        }
        return result;
    }

    private static void checkTime(long deadline) {
        if (Thread.currentThread().isInterrupted() || System.nanoTime() - deadline >= 0) {
            throw new CancellationException("意图推理已取消或超时");
        }
    }

    private static Map<Intent, Double> softmax(double[] logits) {
        double peak = Arrays.stream(logits).max().orElseThrow();
        double total = 0;
        for (int i = 0; i < logits.length; i++) {
            logits[i] = Math.exp(logits[i] - peak);
            total += logits[i];
        }
        var result = new EnumMap<Intent, Double>(Intent.class);
        for (int i = 0; i < logits.length; i++) {
            result.put(LABELS[i], logits[i] / total);
        }
        return result;
    }
}
