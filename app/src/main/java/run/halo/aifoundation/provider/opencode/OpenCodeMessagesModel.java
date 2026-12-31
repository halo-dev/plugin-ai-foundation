package run.halo.aifoundation.provider.opencode;

import org.springframework.web.reactive.function.client.WebClient;
import run.halo.aifoundation.provider.protocol.chatcompletions.ChatCompletionsOptions;
import run.halo.aifoundation.provider.protocol.messages.AnthropicMessagesModel;
import run.halo.aifoundation.provider.protocol.messages.StandardAnthropicMessagesProfile;

/** OpenCode gateway Anthropic Messages adapter. */
public final class OpenCodeMessagesModel extends AnthropicMessagesModel {

    public OpenCodeMessagesModel(
            ChatCompletionsOptions options, WebClient.Builder webClientBuilder, String providerType) {
        super(
                options,
                webClientBuilder,
                new StandardAnthropicMessagesProfile(
                        providerType,
                        "opencode-messages",
                        "/messages",
                        StandardAnthropicMessagesProfile.Authentication.BEARER));
    }
}
