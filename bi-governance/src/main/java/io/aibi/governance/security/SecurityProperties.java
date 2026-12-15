package io.aibi.governance.security;

import jakarta.validation.constraints.Size;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Token settings.
 *
 * @param jwtSecret HS256 secret, at least 32 bytes; production uses an OIDC issuer instead
 * @param issuerUri OIDC issuer; when set, tokens are validated against its keys
 */
@Validated
@ConfigurationProperties("bi.security")
public record SecurityProperties(@Size(min = 32) String jwtSecret, String issuerUri) {}
