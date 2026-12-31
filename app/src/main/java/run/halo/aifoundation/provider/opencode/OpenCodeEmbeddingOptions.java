package run.halo.aifoundation.provider.opencode;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import lombok.Builder;
import run.halo.aifoundation.provider.support.EmbeddingOptionOverrides;
import run.halo.aifoundation.provider.support.ParameterMappedEmbeddingOptions;
import run.halo.aifoundation.provider.support.ProviderHeaders;

/** Connection and request-scoped options for OpenCode text embeddings. */
@Builder(toBuilder = true)
record OpenCodeEmbeddingOptions(
        String baseUrl,
        String apiKey,
        String model,
        Integer dimensions,
        String encodingFormat,
        String user,
        Map<String, Object> extraBody,
        Map<String, String> customHeaders,
        Duration timeout)
        implements ParameterMappedEmbeddingOptions {

    OpenCodeEmbeddingOptions {
        extraBody = extraBody == null ? Map.of() : Map.copyOf(extraBody);
        customHeaders = customHeaders == null ? Map.of() : Map.copyOf(customHeaders);
        timeout = timeout == null ? Duration.ofSeconds(60) : timeout;
    }

    @Override
    public String getModel() {
        return model;
    }

    @Override
    public Integer getDimensions() {
        return dimensions;
    }

    OpenCodeEmbeddingOptions merge(
            org.springframework.ai.embedding.EmbeddingOptions requestOptions, Map<String, String> requestHeaders) {
        var overrides = EmbeddingOptionOverrides.from(requestOptions, OpenCodeEmbeddingOptions.class);
        var headers = ProviderHeaders.merge(
                customHeaders, overrides.providerValue(OpenCodeEmbeddingOptions::customHeaders), requestHeaders);
        var mergedBody = new LinkedHashMap<String, Object>(extraBody);
        var requestBody = overrides.providerValue(OpenCodeEmbeddingOptions::extraBody);
        if (requestBody != null) {
            mergedBody.putAll(requestBody);
        }
        return toBuilder()
                .baseUrl(overrides.textOr(OpenCodeEmbeddingOptions::baseUrl, baseUrl))
                .apiKey(overrides.textOr(OpenCodeEmbeddingOptions::apiKey, apiKey))
                .model(overrides.modelOr(model))
                .dimensions(overrides.dimensionsOr(dimensions))
                .encodingFormat(overrides.textOr(OpenCodeEmbeddingOptions::encodingFormat, encodingFormat))
                .user(overrides.textOr(OpenCodeEmbeddingOptions::user, user))
                .extraBody(Map.copyOf(mergedBody))
                .customHeaders(headers)
                .timeout(overrides.valueOr(OpenCodeEmbeddingOptions::timeout, timeout))
                .build();
    }

    @Override
    public OpenCodeEmbeddingOptions withMappedBody(Map<String, Object> mappedBody) {
        var merged = new LinkedHashMap<String, Object>(extraBody);
        if (mappedBody != null) {
            merged.putAll(mappedBody);
        }
        return toBuilder().dimensions(null).extraBody(Map.copyOf(merged)).build();
    }
}
