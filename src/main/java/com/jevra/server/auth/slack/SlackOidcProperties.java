package com.jevra.server.auth.slack;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code jevra.auth.slack.*} 설정 (#166, JEV-239).
 */
@ConfigurationProperties(prefix = "jevra.auth.slack")
public record SlackOidcProperties(
        boolean enabled,
        String clientId,
        String clientSecret,
        String allowedTeamId,
        List<String> allowedRedirectUris,
        Duration connectTimeout,
        Duration readTimeout
) {

    private static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration DEFAULT_READ_TIMEOUT = Duration.ofSeconds(5);

    public SlackOidcProperties {
        clientId = trimToEmpty(clientId);
        clientSecret = trimToEmpty(clientSecret);
        allowedTeamId = trimToEmpty(allowedTeamId);
        allowedRedirectUris = allowedRedirectUris == null
                ? List.of()
                : allowedRedirectUris.stream()
                        .map(SlackOidcProperties::trimToEmpty)
                        .filter(uri -> !uri.isEmpty())
                        .toList();
        connectTimeout = connectTimeout == null ? DEFAULT_CONNECT_TIMEOUT : connectTimeout;
        readTimeout = readTimeout == null ? DEFAULT_READ_TIMEOUT : readTimeout;
    }

    public boolean isConfigured() {
        return enabled && !clientId.isEmpty() && !clientSecret.isEmpty();
    }

    public boolean isAllowedRedirectUri(String redirectUri) {
        return redirectUri != null && allowedRedirectUris.contains(redirectUri.trim());
    }

    public boolean isAllowedTeam(String teamId) {
        return allowedTeamId.isEmpty() || allowedTeamId.equals(teamId);
    }

    private static String trimToEmpty(String value) {
        return value == null ? "" : value.trim();
    }
}
