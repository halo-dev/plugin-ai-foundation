package run.halo.aifoundation.provider.opencode;

import java.util.Map;
import run.halo.aifoundation.provider.protocol.chatcompletions.ChatCompletionsOptions;
import run.halo.aifoundation.provider.protocol.responses.ResponsesProfile;
import run.halo.aifoundation.provider.support.ProviderMetadataMaps;

/** OpenCode policy for stateless managed-model Responses calls. */
record OpenCodeResponsesProfile(String providerType) implements ResponsesProfile {

    @Override
    public String adapterType() {
        return "opencode-responses";
    }

    @Override
    public void customizeRequestBody(Map<String, Object> body, ChatCompletionsOptions options, boolean stream) {
        body.put("store", false);
        body.remove("stream_options");
    }

    @Override
    public Map<String, Object> normalizeProviderMetadata(Map<String, Object> metadata) {
        return ProviderMetadataMaps.namespaced(providerType, metadata);
    }
}
