package run.halo.aifoundation.provider.opencode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.test.StepVerifier;
import run.halo.aifoundation.decision.DecisionQuestion;
import run.halo.aifoundation.decision.DecisionRequest;
import run.halo.aifoundation.embedding.EmbeddingContent;
import run.halo.aifoundation.embedding.EmbeddingRequest;
import run.halo.aifoundation.extension.AiProvider;
import run.halo.aifoundation.provider.contract.ProviderContractSource;
import run.halo.aifoundation.provider.mapping.ModelParameter;
import run.halo.aifoundation.provider.protocol.chatcompletions.ChatCompletionsOptions;
import run.halo.aifoundation.provider.support.AdapterType;
import run.halo.aifoundation.provider.support.DiscoveredModel;
import run.halo.aifoundation.provider.support.ModelFeature;
import run.halo.aifoundation.provider.support.ModelType;
import run.halo.aifoundation.provider.support.ProviderEmbeddingRequest;
import run.halo.aifoundation.provider.support.ProviderModelRef;
import run.halo.app.extension.Metadata;

@ProviderContractSource(
        provider = "opencode",
        officialDocumentation = "https://opencode.ai/docs/console/models/; "
                + "https://opencode.ai/docs/console/go/; "
                + "https://opencode.ai/docs/console/api/inference/; "
                + "https://opencode.ai/docs/console/api/models/; "
                + "https://opencode.ai/docs/console/api/ai-sdk/",
        retrievedAt = "2026-12-31")
class OpenCodeProviderTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final OpenCodeZenProvider zen = new OpenCodeZenProvider();
    private final OpenCodeGoProvider go = new OpenCodeGoProvider();

    private final AtomicReference<String> response = new AtomicReference<>("{}");
    private final AtomicReference<String> requestBody = new AtomicReference<>();
    private final AtomicReference<String> path = new AtomicReference<>();
    private final AtomicReference<Map<String, String>> headers = new AtomicReference<>(Map.of());
    private HttpServer server;
    private String baseUrl;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            path.set(exchange.getRequestURI().getPath());
            headers.set(headers(exchange));
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            var bytes = response.get().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void declaresZenAndGoProviderMetadataAndProtocolAdapters() {
        assertThat(zen.getProviderType()).isEqualTo("opencode");
        assertThat(zen.getDisplayName()).isEqualTo("OpenCode Zen");
        assertThat(zen.getDefaultBaseUrl()).isEqualTo("https://opencode.ai/inference");
        assertThat(zen.getIconUrl()).isEqualTo("/plugins/ai-foundation/assets/static/brands/opencode.png");
        assertThat(zen.getWebsiteUrl()).isEqualTo("https://opencode.ai/zen");
        assertThat(zen.getDocumentationUrl()).isEqualTo("https://opencode.ai/docs/console/models");

        assertThat(go.getProviderType()).isEqualTo("opencode-go");
        assertThat(go.getDisplayName()).isEqualTo("OpenCode Go");
        assertThat(go.getDefaultBaseUrl()).isEqualTo("https://opencode.ai/inference/go");
        assertThat(go.getIconUrl()).isEqualTo("/plugins/ai-foundation/assets/static/brands/opencode.png");
        assertThat(go.getWebsiteUrl()).isEqualTo("https://opencode.ai/go");
        assertThat(go.getDocumentationUrl()).isEqualTo("https://opencode.ai/docs/console/go");

        assertThat(getClass().getResource("/static/brands/opencode.png")).isNotNull();
        assertThat(zen.getSupportedAdapterTypes())
                .containsExactly(
                        AdapterType.OPENCODE_RESPONSES,
                        AdapterType.OPENCODE_CHAT,
                        AdapterType.OPENCODE_MESSAGES,
                        AdapterType.OPENCODE_EMBEDDING,
                        AdapterType.OPENCODE_SYSTEM_ONE);
        assertThat(zen.getSupportedModelTypes())
                .containsExactly(ModelType.LANGUAGE, ModelType.EMBEDDING, ModelType.DECISION);
        assertThat(zen.getSupportedFeatures())
                .containsExactlyInAnyOrder(
                        ModelFeature.STREAMING,
                        ModelFeature.VISION,
                        ModelFeature.AUDIO_INPUT,
                        ModelFeature.TOOL_CALL,
                        ModelFeature.STRUCTURED_OUTPUT,
                        ModelFeature.REASONING);
        assertThat(zen.getSupportedFeatures(AdapterType.OPENCODE_MESSAGES)).doesNotContain(ModelFeature.AUDIO_INPUT);
        assertThat(zen.getSupportedFeatures(AdapterType.OPENCODE_EMBEDDING)).isEmpty();
        assertThat(zen.getSupportedFeatures(AdapterType.OPENCODE_SYSTEM_ONE)).isEmpty();

        var provider = provider(baseUrl + "/openai/v1/");
        assertThat(zen.buildChatModel(provider, "key", "model")).isInstanceOf(OpenCodeResponsesModel.class);
        var chat = zen.buildChatModel(
                provider, "key", new ProviderModelRef("model", ModelType.LANGUAGE, AdapterType.OPENCODE_CHAT));
        assertThat(chat).isInstanceOf(OpenCodeChatModel.class);
        assertThat(((OpenCodeChatModel) chat).getOptions().getBaseUrl()).isEqualTo(baseUrl + "/openai/v1");
        assertThat(((OpenCodeChatModel) chat).getOptions().getEndpointPath()).isEqualTo("/chat/completions");
        assertThat(((OpenCodeChatModel) chat).getOptions().getCustomHeaders())
                .containsEntry("User-Agent", "halo-ai-foundation")
                .containsKey("x-opencode-session");
        var messages = zen.buildChatModel(
                provider, "key", new ProviderModelRef("model", ModelType.LANGUAGE, AdapterType.OPENCODE_MESSAGES));
        assertThat(messages).isInstanceOf(OpenCodeMessagesModel.class);
        assertThat(((OpenCodeMessagesModel) messages).getOptions().getBaseUrl()).isEqualTo(baseUrl + "/anthropic/v1");
        assertThat(((OpenCodeMessagesModel) messages).getOptions().getEndpointPath())
                .isEqualTo("/messages");
        assertThat(zen.languageModelProviderOptions().nativeStrictToolSchemas()).isTrue();
        assertThat(zen.languageModelProviderOptions(AdapterType.OPENCODE_MESSAGES)
                        .nativeStrictToolSchemas())
                .isFalse();
        assertThat(zen.getDefaultParameterMappings()
                        .get(ModelParameter.MAX_OUTPUT_TOKENS)
                        .template())
                .isEqualTo("openai.max-completion-tokens");
        assertThat(zen.getDefaultParameterMappings(AdapterType.OPENCODE_CHAT)
                        .get(ModelParameter.REASONING)
                        .template())
                .isEqualTo("reasoning.effort");
        assertThat(zen.getDefaultParameterMappings(AdapterType.OPENCODE_RESPONSES)
                        .get(ModelParameter.REASONING)
                        .template())
                .isEqualTo("reasoning.responses-effort");
        assertThat(zen.getDefaultParameterMappings(AdapterType.OPENCODE_MESSAGES)
                        .get(ModelParameter.REASONING)
                        .template())
                .isEqualTo("reasoning.opencode-messages");
        var goChat = go.buildChatModel(
                goProvider(baseUrl + "/go"),
                "key",
                new ProviderModelRef("model", ModelType.LANGUAGE, AdapterType.OPENCODE_CHAT));
        assertThat(((OpenCodeChatModel) goChat).getOptions().getBaseUrl()).isEqualTo(baseUrl + "/go/openai/v1");
        assertThat(zen.embeddingModelProviderOptions().embeddingOptionsFactory())
                .isNotNull();
        assertThat(zen.decisionCapabilities().getQuestionTypes())
                .containsExactly(
                        run.halo.aifoundation.decision.DecisionQuestionType.YES_NO,
                        run.halo.aifoundation.decision.DecisionQuestionType.CHOICE,
                        run.halo.aifoundation.decision.DecisionQuestionType.SCORE);
    }

    @Test
    void resolvesProtocolPathsFromZenAndGoRoots() {
        var zenRoot = new OpenCodeEndpointResolver("https://opencode.ai/inference/");
        assertThat(zenRoot.openaiBaseUrl()).isEqualTo("https://opencode.ai/inference/openai/v1");
        assertThat(zenRoot.anthropicBaseUrl()).isEqualTo("https://opencode.ai/inference/anthropic/v1");
        assertThat(zenRoot.systemOneBaseUrl()).isEqualTo("https://opencode.ai/inference/systemone/v1");
        assertThat(zenRoot.modelsUrl()).isEqualTo("https://opencode.ai/inference/v1/models");

        var zenOpenAi = new OpenCodeEndpointResolver("https://opencode.ai/inference/openai/v1/");
        assertThat(zenOpenAi.anthropicBaseUrl()).isEqualTo("https://opencode.ai/inference/anthropic/v1");
        assertThat(zenOpenAi.modelsUrl()).isEqualTo("https://opencode.ai/inference/v1/models");

        var goRoot = new OpenCodeEndpointResolver("https://opencode.ai/inference/go");
        assertThat(goRoot.openaiBaseUrl()).isEqualTo("https://opencode.ai/inference/go/openai/v1");
        assertThat(goRoot.anthropicBaseUrl()).isEqualTo("https://opencode.ai/inference/go/anthropic/v1");
        assertThat(goRoot.systemOneBaseUrl()).isEqualTo("https://opencode.ai/inference/go/systemone/v1");
        assertThat(goRoot.modelsUrl()).isEqualTo("https://opencode.ai/inference/go/v1/models");
        assertThatThrownBy(() -> new OpenCodeEndpointResolver(" ")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void discoversSupportedOpenCodeModelsWithRemoteMetadata() {
        response.set("""
            {"object":"list","data":[
              {"id":"gpt-x","name":"GPT X","type":"chat","recommended_api":"responses",
               "capabilities":{"tools":{"supported":true},"structured_output":true,
                 "reasoning":{"supported":true}},
               "modalities":{"input":["text","image/png","application/pdf"],"output":["text"]},
               "api":{"responses":{"base_url":"https://opencode.ai/inference/openai/v1"}}},
              {"id":"claude-x","name":"Claude X","type":"chat","recommended_api":"messages",
               "capabilities":{"tools":{"supported":true},"reasoning":{"supported":true}},
               "modalities":{"input":["text","image/jpeg"],"output":["text"]},
               "api":{"messages":{"base_url":"https://opencode.ai/inference/anthropic/v1"}}},
              {"id":"glm-x","name":"GLM X","type":"chat","recommended_api":"chat-completions",
               "capabilities":{"tools":{"supported":true},"structured_output":true},
               "modalities":{"input":["text","audio/mpeg"],"output":["text"]},
               "api":{"chat-completions":{"base_url":"https://opencode.ai/inference/openai/v1"}}},
              {"id":"gemini-x","name":"Gemini X","type":"chat","recommended_api":"interactions",
               "capabilities":{"tools":{"supported":false},"reasoning":{"supported":true}},
               "modalities":{"input":["text"],"output":["text"]},
               "api":{"generate-content":{"base_url":"https://opencode.ai/inference/google/v1beta"},
                 "interactions":{"base_url":"https://opencode.ai/inference/google/v1beta"}}},
              {"id":"embed-x","name":"Embed X","type":"embedding",
               "api":{"embeddings":{"base_url":"https://opencode.ai/inference/openai/v1"}}},
              {"id":"jev-x","name":"Jev X","type":"decision",
               "api":{"systemone":{"base_url":"https://opencode.ai/inference/systemone/v1"}}},
              {"id":"video-x","name":"Video X","type":"video",
               "api":{"videos":{"base_url":"https://opencode.ai/inference/minimax/v2"}}},
              {"id":"image-x","name":"Image X","type":"image",
               "api":{"images":{"base_url":"https://opencode.ai/inference/openai/v1"}}}
            ]}
            """);
        var models = zen.discoverModels(provider(baseUrl), "test-key").block();
        assertThat(path.get()).isEqualTo("/v1/models");
        assertThat(headers.get())
                .containsEntry("authorization", "Bearer test-key")
                .containsEntry("user-agent", "halo-ai-foundation");
        assertThat(models)
                .extracting(DiscoveredModel::modelId)
                .containsExactly("gpt-x", "claude-x", "glm-x", "gemini-x", "embed-x", "jev-x");

        var gpt = model(models, "gpt-x");
        assertThat(gpt.adapterType()).isEqualTo(AdapterType.OPENCODE_RESPONSES);
        assertThat(gpt.features())
                .contains(
                        ModelFeature.STREAMING,
                        ModelFeature.VISION,
                        ModelFeature.TOOL_CALL,
                        ModelFeature.STRUCTURED_OUTPUT,
                        ModelFeature.REASONING);
        assertThat(gpt.capabilities().getLanguage().getImageInput()).isTrue();
        assertThat(gpt.capabilities().getLanguage().getFileInput()).isTrue();
        assertThat(gpt.capabilities().getLanguage().getInputMediaTypes())
                .containsExactly("image/png", "application/pdf");
        assertThat(gpt.capabilitySources().getLanguage())
                .isEqualTo(run.halo.aifoundation.capability.CapabilitySource.REMOTE);

        var claude = model(models, "claude-x");
        assertThat(claude.adapterType()).isEqualTo(AdapterType.OPENCODE_MESSAGES);
        assertThat(claude.features()).doesNotContain(ModelFeature.AUDIO_INPUT);
        var glm = model(models, "glm-x");
        assertThat(glm.adapterType()).isEqualTo(AdapterType.OPENCODE_CHAT);
        assertThat(glm.features()).contains(ModelFeature.AUDIO_INPUT);
        var gemini = model(models, "gemini-x");
        assertThat(gemini.adapterType()).isEqualTo(AdapterType.OPENCODE_CHAT);
        assertThat(gemini.features()).contains(ModelFeature.REASONING);
        assertThat(model(models, "embed-x").adapterType()).isEqualTo(AdapterType.OPENCODE_EMBEDDING);
        assertThat(model(models, "jev-x").modelType()).isEqualTo(ModelType.DECISION);
        assertThat(model(models, "jev-x").adapterType()).isEqualTo(AdapterType.OPENCODE_SYSTEM_ONE);

        response.set("""
            {"object":"list","data":[
              {"id":"go-chat","name":"Go Chat","type":"chat","recommended_api":"chat-completions",
               "api":{"chat-completions":{"base_url":"https://opencode.ai/inference/go/openai/v1"}}}
            ]}
            """);
        var goModels =
                go.discoverModels(goProvider(baseUrl + "/go"), "test-key").block();
        assertThat(path.get()).isEqualTo("/go/v1/models");
        assertThat(goModels).extracting(DiscoveredModel::modelId).containsExactly("go-chat");
    }

    @Test
    void callsChatResponsesAndMessagesWithGatewayHeadersAndSessionOverride() {
        response.set("""
            {"id":"chat-1","model":"glm-x","choices":[{"index":0,"message":{
              "role":"assistant","content":"Hi from chat"},"finish_reason":"stop"}],
             "usage":{"prompt_tokens":3,"completion_tokens":2,"total_tokens":5}}
            """);
        var chatModel = (OpenCodeChatModel) zen.buildChatModel(
                provider(baseUrl),
                "test-key",
                new ProviderModelRef("glm-x", ModelType.LANGUAGE, AdapterType.OPENCODE_CHAT));
        var chatResponse = chatModel.call(new Prompt(new UserMessage("Hello")));
        assertThat(path.get()).isEqualTo("/openai/v1/chat/completions");
        assertThat(headers.get())
                .containsEntry("authorization", "Bearer test-key")
                .containsEntry("user-agent", "halo-ai-foundation");
        assertThat(headers.get().get("x-opencode-session")).startsWith("ses_");
        assertThat(chatResponse.getResult().getOutput().getText()).isEqualTo("Hi from chat");

        var overridden = chatModel.call(new Prompt(
                List.of(new UserMessage("Hello again")),
                ChatCompletionsOptions.builder()
                        .customHeaders(Map.of("x-opencode-session", "ses_custom"))
                        .build()));
        assertThat(headers.get().get("x-opencode-session")).isEqualTo("ses_custom");
        assertThat(overridden.getResult().getOutput().getText()).isEqualTo("Hi from chat");

        response.set("""
            {"id":"msg-1","type":"message","role":"assistant","model":"claude-x",
             "content":[{"type":"text","text":"Hi from messages"}],"stop_reason":"end_turn",
             "usage":{"input_tokens":3,"output_tokens":2}}
            """);
        var messagesModel = (OpenCodeMessagesModel) zen.buildChatModel(
                provider(baseUrl),
                "test-key",
                new ProviderModelRef("claude-x", ModelType.LANGUAGE, AdapterType.OPENCODE_MESSAGES));
        var messagesResponse = messagesModel.call(new Prompt(new UserMessage("Hello")));
        assertThat(path.get()).isEqualTo("/anthropic/v1/messages");
        assertThat(headers.get())
                .containsEntry("authorization", "Bearer test-key")
                .containsEntry("anthropic-version", "2023-06-01");
        assertThat(headers.get().get("x-opencode-session")).startsWith("ses_");
        assertThat(messagesResponse.getResult().getOutput().getText()).isEqualTo("Hi from messages");
        assertThat(parseBody().get("max_tokens")).isEqualTo(4096);

        response.set("""
            {"id":"resp-1","model":"gpt-x","status":"completed","output":[
              {"id":"msg-1","type":"message","role":"assistant",
               "content":[{"type":"output_text","text":"Hi from responses"}]}],
             "usage":{"input_tokens":3,"output_tokens":2,"total_tokens":5}}
            """);
        var responsesModel = (OpenCodeResponsesModel) zen.buildChatModel(
                provider(baseUrl),
                "test-key",
                new ProviderModelRef("gpt-x", ModelType.LANGUAGE, AdapterType.OPENCODE_RESPONSES));
        var responsesResponse = responsesModel.call(new Prompt(new UserMessage("Hello")));
        assertThat(path.get()).isEqualTo("/openai/v1/responses");
        assertThat(headers.get())
                .containsEntry("authorization", "Bearer test-key")
                .containsEntry("user-agent", "halo-ai-foundation");
        assertThat(headers.get().get("x-opencode-session")).startsWith("ses_");
        assertThat(responsesResponse.getResult().getOutput().getText()).isEqualTo("Hi from responses");
        assertThat(parseBody().get("store")).isEqualTo(false);
    }

    @Test
    @SuppressWarnings("unchecked")
    void responsesAreStatelessAndDoNotForwardChatStreamOptions() {
        var options = ChatCompletionsOptions.builder()
                .baseUrl(baseUrl + "/openai/v1")
                .model("gpt-x")
                .build();
        var model = new OpenCodeResponsesModel(options, WebClient.builder(), "opencode");
        var body = (Map<String, Object>) ReflectionTestUtils.invokeMethod(model, "requestBody", options, true);
        assertThat(body).containsEntry("store", false).doesNotContainKey("stream_options");
        assertThat((List<String>) body.get("include")).contains("reasoning.encrypted_content");
        assertThat(new OpenCodeResponsesProfile("opencode-go").normalizeProviderMetadata(Map.of("trace", "1")))
                .containsKey("opencode-go");
    }

    @Test
    void discoversAndCallsEmbeddingsForZenAndGo() {
        response.set("""
            {"id":"emb-1","model":"embed-x","data":[{"index":0,"embedding":[0.25,0.75]}],
             "usage":{"prompt_tokens":3,"total_tokens":3}}
            """);
        var embedding = zen.buildEmbeddingModel(provider(baseUrl), "test-key", "embed-x");
        var embeddingOptions = zen.embeddingModelProviderOptions()
                .withNativeOptions(Map.of("encoding_format", "base64", "user", "halo"))
                .buildOptions(
                        EmbeddingRequest.builder()
                                .inputs(List.of("hello", "world"))
                                .dimensions(512)
                                .build(),
                        new java.util.ArrayList<>());
        EmbeddingResponse result = embedding.call(
                new org.springframework.ai.embedding.EmbeddingRequest(List.of("hello", "world"), embeddingOptions));
        assertThat(result.getResult().getOutput()).containsExactly(0.25f, 0.75f);
        assertThat(path.get()).isEqualTo("/openai/v1/embeddings");
        assertThat(headers.get())
                .containsEntry("authorization", "Bearer test-key")
                .containsEntry("user-agent", "halo-ai-foundation");
        var body = parseBody();
        assertThat(body.get("model")).isEqualTo("embed-x");
        assertThat(body.get("input")).isEqualTo(List.of("hello", "world"));
        assertThat(body.get("dimensions")).isEqualTo(512);
        assertThat(body.get("encoding_format")).isEqualTo("base64");
        assertThat(body.get("user")).isEqualTo("halo");

        var goEmbedding = go.buildEmbeddingModel(goProvider(baseUrl + "/go"), "test-key", "embed-x");
        goEmbedding.call(new org.springframework.ai.embedding.EmbeddingRequest(List.of("hello"), null));
        assertThat(path.get()).isEqualTo("/go/openai/v1/embeddings");

        assertThatThrownBy(() -> new OpenCodeEmbeddingModel(
                                "opencode",
                                OpenCodeEmbeddingOptions.builder()
                                        .baseUrl(baseUrl + "/openai/v1")
                                        .model("embed-x")
                                        .build(),
                                WebClient.builder())
                        .call(new ProviderEmbeddingRequest(
                                List.of(),
                                List.of(EmbeddingContent.image(
                                        run.halo.aifoundation.media.DataContent.data(new byte[] {1}, "image/png"))),
                                null,
                                Map.of())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("text inputs only");
        assertThatThrownBy(() -> zen.embeddingModelProviderOptions()
                        .withNativeOptions(Map.of("encoding_format", "hex"))
                        .buildOptions(
                                EmbeddingRequest.builder().inputs(List.of("x")).build(), new java.util.ArrayList<>()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("encoding_format");
    }

    @Test
    void discoversAndCallsDecisionModelsForZenAndGo() {
        response.set("""
            {"model":"jev-x","answers":{"urgent":{"type":"noul","noul":0.9}},
             "usage":{"input_tokens":10,"output_tokens":2}}
            """);
        var request = DecisionRequest.builder()
                .state("My payments failed")
                .questions(Map.of("urgent", DecisionQuestion.yesNo("Is it urgent?")))
                .build();
        var client = zen.buildDecisionClient(
                provider(baseUrl),
                "test-key",
                new ProviderModelRef("jev-x", ModelType.DECISION, AdapterType.OPENCODE_SYSTEM_ONE));
        StepVerifier.create(client.decide(request))
                .assertNext(result -> {
                    assertThat(result.getAnswers().get("urgent").getProbability())
                            .isEqualTo(0.9);
                    assertThat(result.getUsage().getInputTokens()).isEqualTo(10);
                })
                .verifyComplete();
        assertThat(path.get()).isEqualTo("/systemone/v1/systemone");
        assertThat(headers.get())
                .containsEntry("authorization", "Bearer test-key")
                .containsEntry("user-agent", "halo-ai-foundation");
        assertThat(parseBody().get("model")).isEqualTo("jev-x");

        var goClient = go.buildDecisionClient(
                goProvider(baseUrl + "/go"), "test-key", new ProviderModelRef("jev-x", ModelType.DECISION, null));
        goClient.decide(request).block();
        assertThat(path.get()).isEqualTo("/go/systemone/v1/systemone");

        assertThatThrownBy(() -> zen.buildDecisionClient(
                        provider(baseUrl),
                        "test-key",
                        new ProviderModelRef(
                                "jev-x",
                                ModelType.DECISION,
                                AdapterType.OPENCODE_SYSTEM_ONE,
                                Map.of("temperature", 0.2))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("native options");
    }

    private AiProvider provider(String url) {
        return provider("opencode", url);
    }

    private AiProvider goProvider(String url) {
        return provider("opencode-go", url);
    }

    private AiProvider provider(String providerType, String url) {
        var provider = new AiProvider();
        provider.setMetadata(new Metadata());
        provider.getMetadata().setName("opencode-test");
        var spec = new AiProvider.AiProviderSpec();
        spec.setProviderType(providerType);
        spec.setBaseUrl(url);
        provider.setSpec(spec);
        return provider;
    }

    private DiscoveredModel model(List<DiscoveredModel> models, String id) {
        return models.stream()
                .filter(model -> model.modelId().equals(id))
                .findFirst()
                .orElseThrow();
    }

    private Map<String, String> headers(HttpExchange exchange) {
        var values = new java.util.LinkedHashMap<String, String>();
        exchange.getRequestHeaders().forEach((name, list) -> {
            if (!list.isEmpty()) {
                values.put(name.toLowerCase(Locale.ROOT), list.getFirst());
            }
        });
        return values;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> parseBody() {
        try {
            return OBJECT_MAPPER.readValue(requestBody.get(), Map.class);
        } catch (IOException error) {
            throw new IllegalStateException(error);
        }
    }
}
