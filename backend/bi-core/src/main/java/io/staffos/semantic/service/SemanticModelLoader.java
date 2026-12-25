package io.staffos.semantic.service;

import io.staffos.common.Copies;
import io.staffos.common.Hashing;
import io.staffos.semantic.model.BusinessEvent;
import io.staffos.semantic.model.DataSource;
import io.staffos.semantic.model.Dataset;
import io.staffos.semantic.model.Dimension;
import io.staffos.semantic.model.Domain;
import io.staffos.semantic.model.Enums.VerifiedQueryStatus;
import io.staffos.semantic.model.Metric;
import io.staffos.semantic.model.MetricCaliber;
import io.staffos.semantic.model.PhysicalTable;
import io.staffos.semantic.model.RowPolicy;
import io.staffos.semantic.model.SemanticModel;
import io.staffos.semantic.model.UserMemory;
import io.staffos.semantic.model.VerifiedQuery;
import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * Loads the semantic layer from YAML documents ("semantics as code"). Several documents are merged
 * in order, so domains can live in separate files. The result is validated before use.
 */
public final class SemanticModelLoader {
    private final YAMLMapper yaml =
            YAMLMapper.builder()
                    .enable(MapperFeature.ACCEPT_CASE_INSENSITIVE_ENUMS)
                    .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .build();
    private final JsonMapper json = JsonMapper.builder().build();

    /** The top-level shape of one YAML document. Every section is optional. */
    record Document(
            List<DataSource> dataSources,
            List<Domain> domains,
            List<Metric> metrics,
            List<MetricCaliber> calibers,
            List<Dimension> dimensions,
            List<Dataset> datasets,
            List<PhysicalTable> tables,
            List<RowPolicy> rowPolicies,
            List<VerifiedQueryDoc> verifiedQueries,
            List<BusinessEvent> events,
            List<UserMemory> userMemories) {}

    /** A verified query whose semantic query is written inline as YAML. */
    record VerifiedQueryDoc(
            String id,
            String question,
            JsonNode query,
            String verifiedBy,
            VerifiedQueryStatus status) {}

    /** Loads and validates documents in order. */
    public SemanticModel load(List<InputStream> documents) {
        SemanticModel.Builder b = SemanticModel.builder();
        for (InputStream in : documents) {
            Document d = yaml.readValue(in, Document.class);
            b.dataSources(Copies.list(d.dataSources()))
                    .domains(Copies.list(d.domains()))
                    .metrics(Copies.list(d.metrics()))
                    .calibers(Copies.list(d.calibers()))
                    .dimensions(Copies.list(d.dimensions()))
                    .datasets(Copies.list(d.datasets()))
                    .tables(Copies.list(d.tables()))
                    .rowPolicies(Copies.list(d.rowPolicies()))
                    .events(Copies.list(d.events()))
                    .userMemories(Copies.list(d.userMemories()));
            List<VerifiedQuery> vqs = new ArrayList<>();
            for (VerifiedQueryDoc v : Copies.list(d.verifiedQueries())) {
                vqs.add(toVerifiedQuery(v));
            }
            b.verifiedQueries(vqs);
        }
        SemanticModel model = b.build();
        new SemanticModelValidator().validate(model);
        return model;
    }

    private VerifiedQuery toVerifiedQuery(VerifiedQueryDoc v) {
        List<String> metrics = new ArrayList<>();
        for (JsonNode m : v.query().path("metrics")) {
            metrics.add(m.isString() ? m.asString() : m.path("metric").asString());
        }
        List<String> dims = new ArrayList<>();
        for (JsonNode d : v.query().path("dimensions")) {
            dims.add(d.isString() ? d.asString() : d.path("dimension").asString());
        }
        return new VerifiedQuery(
                v.id(),
                v.question(),
                questionHash(v.question()),
                json.writeValueAsString(v.query()),
                metrics,
                dims,
                v.verifiedBy(),
                0,
                Instant.EPOCH,
                v.status() == null ? VerifiedQueryStatus.ACTIVE : v.status(),
                null);
    }

    /** Hash of a question after removing whitespace and punctuation and lower-casing. */
    public static String questionHash(String question) {
        String normalized =
                question.toLowerCase(Locale.ROOT).replaceAll("[\\s\\p{Punct}，。？！、：；“”‘’（）]", "");
        return Hashing.shortSha256(normalized);
    }
}
