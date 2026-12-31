package run.halo.aifoundation.provider.opencode;

import java.util.List;
import run.halo.aifoundation.provider.support.ProviderUris;

/** Resolves the protocol-specific endpoint families exposed by OpenCode Console. */
public final class OpenCodeEndpointResolver {

    private static final List<String> KNOWN_SUFFIXES =
            List.of("/systemone/v1", "/anthropic/v1", "/openai/v1", "/google/v1beta", "/v1");

    private final String endpointRoot;

    public OpenCodeEndpointResolver(String configuredBaseUrl) {
        if (configuredBaseUrl == null || configuredBaseUrl.isBlank()) {
            throw new IllegalArgumentException("OpenCode base URL is required");
        }
        var normalized = ProviderUris.withoutTrailingSlashes(configuredBaseUrl.trim());
        this.endpointRoot = stripKnownSuffix(normalized);
    }

    public String root() {
        return endpointRoot;
    }

    public String openaiBaseUrl() {
        return endpointRoot + "/openai/v1";
    }

    public String anthropicBaseUrl() {
        return endpointRoot + "/anthropic/v1";
    }

    public String systemOneBaseUrl() {
        return endpointRoot + "/systemone/v1";
    }

    public String modelsUrl() {
        return endpointRoot + "/v1/models";
    }

    private String stripKnownSuffix(String value) {
        for (var suffix : KNOWN_SUFFIXES) {
            if (value.endsWith(suffix)) {
                return value.substring(0, value.length() - suffix.length());
            }
        }
        return value;
    }
}
