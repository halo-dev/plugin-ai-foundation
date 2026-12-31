package run.halo.aifoundation.provider.opencode;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.ai.document.Document;
import org.springframework.ai.document.MetadataMode;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.embedding.EmbeddingResponseMetadata;
import org.springframework.util.Assert;
import org.springframework.web.reactive.function.client.WebClient;
import run.halo.aifoundation.provider.support.JsonNodes;
import run.halo.aifoundation.provider.support.ProviderEmbeddingModel;
import run.halo.aifoundation.provider.support.ProviderEmbeddingRequest;
import run.halo.aifoundation.provider.support.ProviderUris;
import run.halo.aifoundation.provider.support.embedding.EmbeddingHttpRequest;
import run.halo.aifoundation.provider.support.embedding.EmbeddingHttpTransport;
import run.halo.aifoundation.provider.support.embedding.IndexedEmbeddingDecoder;
import run.halo.aifoundation.provider.usage.ProviderUsage;

/** OpenCode text embedding adapter using its OpenAI-compatible embeddings endpoint. */
public final class OpenCodeEmbeddingModel implements ProviderEmbeddingModel {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final int MAX_INPUTS = 2048;

    private final OpenCodeEmbeddingOptions defaults;
    private final EmbeddingHttpTransport transport;

    public OpenCodeEmbeddingModel(
            String providerType, OpenCodeEmbeddingOptions defaults, WebClient.Builder webClientBuilder) {
        Assert.notNull(defaults, "defaults must not be null");
        Assert.notNull(webClientBuilder, "webClientBuilder must not be null");
        this.defaults = defaults;
        this.transport = new EmbeddingHttpTransport(providerType, webClientBuilder);
    }

    @Override
    public EmbeddingResponse call(org.springframework.ai.embedding.EmbeddingRequest request) {
        Assert.notNull(request, "EmbeddingRequest must not be null");
        return call(new ProviderEmbeddingRequest(request.getInstructions(), List.of(), request.getOptions(), Map.of()));
    }

    @Override
    public EmbeddingResponse call(ProviderEmbeddingRequest request) {
        Assert.notNull(request, "ProviderEmbeddingRequest must not be null");
        var options = defaults.merge(request.options(), request.headers());
        var input = textInput(request);
        var body = requestBody(input, options);
        var url = ProviderUris.withoutTrailingSlashes(options.baseUrl()) + "/embeddings";
        var exchange = EmbeddingHttpRequest.builder(url, body)
                .adapterType("opencode-embedding")
                .apiKey(options.apiKey())
                .headers(options.customHeaders())
                .timeout(options.timeout())
                .build();
        return embeddingResponse(transport.post(exchange), options.model());
    }

    @Override
    public float[] embed(Document document) {
        Assert.notNull(document, "Document must not be null");
        var response = call(new org.springframework.ai.embedding.EmbeddingRequest(
                List.of(document.getFormattedContent(MetadataMode.EMBED)), defaults));
        return response.getResults().isEmpty()
                ? new float[0]
                : response.getResult().getOutput();
    }

    private List<String> textInput(ProviderEmbeddingRequest request) {
        if (!request.contents().isEmpty()) {
            throw new IllegalArgumentException("OpenCode embeddings support text inputs only");
        }
        var inputs = request.inputs();
        if (inputs == null || inputs.isEmpty() || inputs.size() > MAX_INPUTS) {
            throw new IllegalArgumentException(
                    "OpenCode embedding input must contain 1 to " + MAX_INPUTS + " non-blank strings");
        }
        if (inputs.stream().anyMatch(value -> value == null || value.isBlank())) {
            throw new IllegalArgumentException(
                    "OpenCode embedding input must contain 1 to " + MAX_INPUTS + " non-blank strings");
        }
        return List.copyOf(inputs);
    }

    private Map<String, Object> requestBody(List<String> input, OpenCodeEmbeddingOptions options) {
        var body = new LinkedHashMap<String, Object>(options.extraBody());
        body.put("model", options.model());
        body.put("input", input);
        put(body, "dimensions", options.dimensions());
        put(body, "encoding_format", options.encodingFormat());
        put(body, "user", options.user());
        return body;
    }

    private EmbeddingResponse embeddingResponse(String data, String requestedModel) {
        try {
            var root = OBJECT_MAPPER.readTree(data);
            var values = IndexedEmbeddingDecoder.decode(
                    root.path("data"),
                    value -> IndexedEmbeddingDecoder.floatArrayOrBase64(
                            value, "OpenCode embedding vector has an invalid shape"));
            var usage = root.path("usage");
            var raw = JsonNodes.isAbsent(usage) ? null : OBJECT_MAPPER.convertValue(usage, Object.class);
            var model = text(root, "model") != null ? text(root, "model") : requestedModel;
            return new EmbeddingResponse(
                    values,
                    new EmbeddingResponseMetadata(
                            model, ProviderUsage.embedding(usage, "prompt_tokens", "total_tokens", raw), Map.of()));
        } catch (IOException | IllegalArgumentException e) {
            throw new IllegalStateException("Failed to parse OpenCode embedding response", e);
        }
    }

    private void put(Map<String, Object> body, String field, Object value) {
        if (value != null) {
            body.put(field, value);
        }
    }

    private String text(JsonNode node, String field) {
        return node.path(field).isTextual() ? node.path(field).asText() : null;
    }
}
