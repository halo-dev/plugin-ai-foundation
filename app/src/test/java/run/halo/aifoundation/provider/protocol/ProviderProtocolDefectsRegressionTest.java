package run.halo.aifoundation.provider.protocol;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.content.Media;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.util.MimeTypeUtils;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.test.StepVerifier;
import run.halo.aifoundation.extension.AiProvider;
import run.halo.aifoundation.message.ModelMessage;
import run.halo.aifoundation.message.ModelMessagePart;
import run.halo.aifoundation.message.ModelMessageRole;
import run.halo.aifoundation.part.ReasoningPart;
import run.halo.aifoundation.provider.ollama.OllamaChatModel;
import run.halo.aifoundation.provider.ollama.OllamaChatOptions;
import run.halo.aifoundation.provider.openrouter.OpenRouterProvider;
import run.halo.aifoundation.provider.protocol.chatcompletions.ChatCompletionsModel;
import run.halo.aifoundation.provider.protocol.chatcompletions.ChatCompletionsOptions;
import run.halo.aifoundation.provider.protocol.chatcompletions.StandardChatCompletionsProfile;
import run.halo.aifoundation.provider.protocol.messages.AnthropicMessagesModel;
import run.halo.aifoundation.provider.protocol.messages.StandardAnthropicMessagesProfile;
import run.halo.aifoundation.service.language.mapping.LanguageModelMessageMapper;
import run.halo.aifoundation.service.language.stream.ProviderStreamPart;

class ProviderProtocolDefectsRegressionTest {

    @Test
    @SuppressWarnings("unchecked")
    void chatCompletionsEncodesAudioMpegAsMp3AndPreservesOtherAudioSubtypes() {
        var options = ChatCompletionsOptions.builder()
                .baseUrl("http://localhost/v1")
                .apiKey("sk-test")
                .model("gpt-4o-audio")
                .build();
        var model = new ChatCompletionsModel(
                options, WebClient.builder(), new StandardChatCompletionsProfile("openai", "openai-chat"));
        var user = UserMessage.builder()
                .text("Listen")
                .media(List.of(
                        Media.builder()
                                .mimeType(MimeTypeUtils.parseMimeType("audio/mpeg"))
                                .data(new byte[] {1, 2, 3})
                                .build(),
                        Media.builder()
                                .mimeType(MimeTypeUtils.parseMimeType("audio/ogg; codecs=opus"))
                                .data(new byte[] {4, 5, 6})
                                .build(),
                        Media.builder()
                                .mimeType(MimeTypeUtils.parseMimeType("audio/x-wav"))
                                .data(new byte[] {7, 8, 9})
                                .build()))
                .build();
        var body = (Map<String, Object>) ReflectionTestUtils.invokeMethod(
                model, "requestBody", new Prompt(List.of(user), options), options, false);
        var messages = (List<Map<String, Object>>) body.get("messages");
        var parts = (List<Map<String, Object>>) messages.getFirst().get("content");
        var audioFormats = parts.stream()
                .filter(part -> "input_audio".equals(part.get("type")))
                .map(part -> ((Map<String, Object>) part.get("input_audio")).get("format"))
                .toList();

        assertThat(audioFormats).containsExactly("mp3", "ogg", "wav");
    }

    @Test
    void ollamaStreamPreservesWhitespaceOnlyContentAndThinkingDeltas() throws Exception {
        var server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/api/chat", exchange -> {
            try (exchange) {
                var ndjson = ("""
                        {"model":"qwen3","message":{"role":"assistant","content":"Hello"},"done":false}
                        {"model":"qwen3","message":{"role":"assistant","content":" "},"done":false}
                        {"model":"qwen3","message":{"role":"assistant","content":"\\n"},"done":false}
                        {"model":"qwen3","message":{"role":"assistant","content":"world"},"done":false}
                        {"model":"qwen3","message":{"role":"assistant","content":""},"done":true,"done_reason":"stop"}
                        """).getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/x-ndjson");
                exchange.sendResponseHeaders(200, ndjson.length);
                exchange.getResponseBody().write(ndjson);
            }
        });
        server.start();
        try {
            var baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            var model = new OllamaChatModel(
                    baseUrl, null, OllamaChatOptions.builder().model("qwen3").build(), WebClient.builder());
            var joined = model.streamParts(new Prompt("Hi"))
                    .ofType(ProviderStreamPart.ChatResponsePart.class)
                    .map(part -> part.response().getResult().getOutput().getText())
                    .collectList()
                    .block();

            assertThat(String.join("", joined)).isEqualTo("Hello \nworld");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void anthropicStreamPreservesWhitespaceOnlyInitialBlockText() throws Exception {
        var server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/v1/messages", exchange -> {
            try (exchange) {
                var sse = """
                        event: content_block_start
                        data: {"type":"content_block_start","index":0,"content_block":{"type":"text","text":" "}}

                        event: content_block_delta
                        data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"world"}}

                        event: message_delta
                        data: {"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":2}}

                        event: message_stop
                        data: {"type":"message_stop"}

                        """.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                exchange.sendResponseHeaders(200, sse.length);
                exchange.getResponseBody().write(sse);
            }
        });
        server.start();
        try {
            var options = ChatCompletionsOptions.builder()
                    .baseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1")
                    .apiKey("sk-test")
                    .model("claude-test")
                    .build();
            var model = new AnthropicMessagesModel(
                    options,
                    WebClient.builder(),
                    new StandardAnthropicMessagesProfile(
                            "anthropic",
                            "anthropic-messages",
                            "/messages",
                            StandardAnthropicMessagesProfile.Authentication.X_API_KEY));
            var joined = model.streamParts(new Prompt("Hi"))
                    .ofType(ProviderStreamPart.ChatResponsePart.class)
                    .map(part -> part.response().getResult().getOutput().getText())
                    .collectList()
                    .block();

            assertThat(String.join("", joined)).isEqualTo(" world");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void openRouterDiscoverModelsPropagatesErrorWhenAllEndpointsFail() throws Exception {
        var server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                var body = "{\"error\":{\"message\":\"Invalid API key\"}}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(401, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        try {
            var provider = new AiProvider();
            var spec = new AiProvider.AiProviderSpec();
            spec.setProviderType("openrouter");
            spec.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1");
            provider.setSpec(spec);

            StepVerifier.create(new OpenRouterProvider().discoverModels(provider, "bad-key"))
                    .expectError()
                    .verify();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void chatCompletionsOptionsCombineWithPreservesEndpointPathAndMergesToolContext() {
        var base = ChatCompletionsOptions.builder()
                .baseUrl("https://example.com/v1")
                .endpointPath("/custom/chat")
                .model("model-a")
                .toolContext(Map.of("a", 1))
                .build();
        var override = ChatCompletionsOptions.builder()
                .endpointPath("/override/chat")
                .toolContext(Map.of("b", 2))
                .build();

        var combined = base.mutate().combineWith(override.mutate()).build();
        assertThat(combined.getEndpointPath()).isEqualTo("/override/chat");
        assertThat(combined.getToolContext()).containsEntry("a", 1).containsEntry("b", 2);

        var keepBase = base.mutate()
                .combineWith(ChatCompletionsOptions.builder()
                        .temperature(0.2)
                        .build()
                        .mutate())
                .build();
        assertThat(keepBase.getEndpointPath()).isEqualTo("/custom/chat");
    }

    @Test
    @SuppressWarnings("unchecked")
    void messageMapperMergesMultiBlockReasoningMetadataWithoutOverwriting() {
        var mapper = new LanguageModelMessageMapper("anthropic");
        var message = new ModelMessage(
                ModelMessageRole.ASSISTANT,
                List.of(
                        ModelMessagePart.reasoning(ReasoningPart.builder()
                                .text("Step 1. ")
                                .signature("sig-1")
                                .providerMetadata(Map.of(
                                        "anthropic",
                                        Map.of(
                                                "reasoningBlocks",
                                                List.of(Map.of("type", "thinking", "thinking", "Step 1.")))))
                                .build()),
                        ModelMessagePart.reasoning(ReasoningPart.builder()
                                .text("Step 2.")
                                .providerMetadata(Map.of(
                                        "anthropic",
                                        Map.of(
                                                "reasoningBlocks",
                                                List.of(Map.of("type", "thinking", "thinking", "Step 2.")))))
                                .build()),
                        ModelMessagePart.text("Done")));

        var converted = (AssistantMessage) mapper.convert(message);
        assertThat(converted.getMetadata()).containsEntry("reasoningSignature", "sig-1");
        var providerMetadata = (Map<String, Object>) converted.getMetadata().get("reasoningProviderMetadata");
        var anthropic = (Map<String, Object>) providerMetadata.get("anthropic");
        var blocks = (List<Map<String, Object>>) anthropic.get("reasoningBlocks");
        assertThat(blocks).hasSize(2);
    }
}
