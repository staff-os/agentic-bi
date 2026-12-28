package io.staffos.app.intelligence;

import io.staffos.agent.nlq.ModelCallTrace;
import io.staffos.app.diagnostics.ModelMeter;
import io.staffos.datasource.jdbc.HostPolicy;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

record EmbeddingClient(
        String url,
        String model,
        String key,
        int timeout,
        int dimensions,
        long revision,
        HostPolicy hosts,
        @Nullable ModelMeter meter,
        ModelMeter.@Nullable Target target) {
    EmbeddingClient(
            String url,
            String model,
            String key,
            int timeout,
            int dimensions,
            long revision,
            HostPolicy hosts) {
        this(url, model, key, timeout, dimensions, revision, hosts, null, null);
    }

    EmbeddingClient observed(ModelMeter service, ModelMeter.Target version) {
        return new EmbeddingClient(
                url, model, key, timeout, dimensions, revision, hosts, service, version);
    }

    @Override
    public String toString() {
        return "向量模型连接";
    }

    List<double[]> embed(List<String> input) {
        try {
            if (!hosts.allows(URI.create(url).getHost())) {
                throw new IllegalArgumentException("部署策略禁止连接该地址");
            }
        } catch (UnknownHostException ex) {
            throw new IllegalArgumentException("模型地址无法解析", ex);
        }
        if (meter != null && target != null) {
            var purpose =
                    target.origin() == ModelMeter.Origin.VECTOR_TEST
                            ? ModelMeter.Purpose.TEST
                            : ModelMeter.Purpose.EMBEDDING;
            return meter.direct(target, purpose, () -> request(input));
        }
        return request(input);
    }

    private List<double[]> request(List<String> input) {
        int size = 0;
        for (String text : input) {
            size =
                    Math.addExact(
                            size,
                            Math.addExact(
                                    16,
                                    text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length));
        }
        ModelCallTrace.authorize(size);
        var response =
                JsonPost.send(
                        url,
                        key.isBlank() ? "" : "Bearer " + key,
                        Map.of("input", input, "model", model),
                        timeout);
        ModelMeter.tokens(response, true);
        try {
            return decode(input, response);
        } catch (RuntimeException ex) {
            ModelCallTrace.note(ModelCallTrace.Result.INVALID);
            throw ex;
        }
    }

    private List<double[]> decode(List<String> input, tools.jackson.databind.JsonNode response) {
        var data = response.path("data");
        if (!data.isArray() || data.size() != input.size()) {
            throw new IllegalStateException("嵌入结果数量不一致");
        }
        var out =
                new ArrayList<double[]>(java.util.Collections.nCopies(input.size(), new double[0]));
        for (var item : data) {
            int pos = item.path("index").asInt(-1);
            var vector = item.path("embedding");
            if (pos < 0
                    || pos >= input.size()
                    || out.get(pos).length != 0
                    || !vector.isArray()
                    || vector.isEmpty()
                    || vector.size() > 8192) {
                throw new IllegalStateException("嵌入格式错误");
            }
            var values = new double[vector.size()];
            for (int i = 0; i < values.length; i++) {
                values[i] = vector.get(i).isNumber() ? vector.get(i).asDouble() : Double.NaN;
            }
            double norm = TermVectors.score(values, values);
            if (!Double.isFinite(norm) || norm <= 0) {
                throw new IllegalStateException("无效向量");
            }
            out.set(pos, TermVectors.normalize(values));
        }
        int expected = dimensions == 0 ? out.getFirst().length : dimensions;
        if (out.stream().anyMatch(v -> v.length != expected)) {
            throw new IllegalStateException("向量维度不一致");
        }
        return out;
    }
}
