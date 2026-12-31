package run.halo.aifoundation.provider.opencode;

import org.springframework.web.reactive.function.client.WebClient;
import run.halo.aifoundation.provider.protocol.chatcompletions.ChatCompletionsModel;
import run.halo.aifoundation.provider.protocol.chatcompletions.ChatCompletionsOptions;
import run.halo.aifoundation.provider.protocol.chatcompletions.StandardChatCompletionsProfile;

/** OpenCode gateway Chat Completions adapter. */
public final class OpenCodeChatModel extends ChatCompletionsModel {

    public OpenCodeChatModel(ChatCompletionsOptions options, WebClient.Builder webClientBuilder, String providerType) {
        super(options, webClientBuilder, new StandardChatCompletionsProfile(providerType, "opencode-chat"));
    }
}
