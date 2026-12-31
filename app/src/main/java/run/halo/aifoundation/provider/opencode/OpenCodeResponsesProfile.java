package run.halo.aifoundation.provider.opencode;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import run.halo.aifoundation.provider.protocol.chatcompletions.ChatCompletionsOptions;
import run.halo.aifoundation.provider.protocol.responses.ResponsesProfile;
import run.halo.aifoundation.provider.support.ProviderMetadataMaps;

/** OpenCode policy for stateless managed-model Responses calls. */
record OpenCodeResponsesProfile(String providerType) implements ResponsesProfile {

    private static final String ENCRYPTED_REASONING = "reasoning.encrypted_content";

    @Override
    public String adapterType() {
        return "opencode-responses";
    }

    @Override
    public void customizeRequestBody(Map<String, Object> body, ChatCompletionsOptions options, boolean stream) {
        body.put("store", false);
        body.remove("stream_options");
        requestEncryptedReasoning(body);
    }

    @Override
    public Map<String, Object> normalizeProviderMetadata(Map<String, Object> metadata) {
        return ProviderMetadataMaps.namespaced(providerType, metadata);
    }

    private void requestEncryptedReasoning(Map<String, Object> body) {
        var include = new ArrayList<String>();
        if (body.get("include") instanceof List<?> values) {
            values.stream().map(Object::toString).forEach(include::add);
        }
        if (!include.contains(ENCRYPTED_REASONING)) {
            include.add(ENCRYPTED_REASONING);
        }
        body.put("include", List.copyOf(include));
    }
}
