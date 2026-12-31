package run.halo.aifoundation.provider.opencode;

import org.springframework.web.reactive.function.client.WebClient;
import run.halo.aifoundation.provider.protocol.systemone.SystemOneDecisionClient;

/** OpenCode System One decision gateway. */
public final class OpenCodeDecisionClient extends SystemOneDecisionClient {

    public OpenCodeDecisionClient(
            String providerType, String baseUrl, String apiKey, String model, WebClient.Builder builder) {
        super(providerType, baseUrl, apiKey, model, OpenCodeHeaders.defaults(), builder);
    }
}
