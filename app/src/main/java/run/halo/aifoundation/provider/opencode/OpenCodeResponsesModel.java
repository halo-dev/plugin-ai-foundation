package run.halo.aifoundation.provider.opencode;

import org.springframework.web.reactive.function.client.WebClient;
import run.halo.aifoundation.provider.protocol.chatcompletions.ChatCompletionsOptions;
import run.halo.aifoundation.provider.protocol.responses.ResponsesModel;

/** OpenCode gateway Responses adapter. */
public final class OpenCodeResponsesModel extends ResponsesModel {

    public OpenCodeResponsesModel(
            ChatCompletionsOptions options, WebClient.Builder webClientBuilder, String providerType) {
        super(options, webClientBuilder, new OpenCodeResponsesProfile(providerType));
    }
}
