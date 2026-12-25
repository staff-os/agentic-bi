package io.staffos.app.config;

import io.staffos.query.protocol.SemanticQuery;
import io.swagger.v3.oas.models.media.ObjectSchema;
import org.springdoc.core.utils.SpringDocUtils;
import org.springframework.context.annotation.Configuration;

/** Adjustments to the generated API contract. */
@Configuration(proxyBeanMethods = false)
public class OpenApiConfig {
    static {
        // Widget queries follow the SemQ (semq/v1) protocol, which has its own reference;
        // documenting
        // the record here would add a second "Options" schema that clashes with dataset options.
        SpringDocUtils.getConfig()
                .replaceWithSchema(
                        SemanticQuery.class,
                        new ObjectSchema()
                                .description(
                                        "语义查询，格式见语义查询协议（SemQ，version 固定为 semq/v1，与 POST"
                                                + " /api/v1/query 相同）"));
    }
}
