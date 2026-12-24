package run.halo.aifoundation.provider.protocol.chatcompletions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.reactive.function.client.WebClient;
import run.halo.aifoundation.capability.ModelCapabilities;
import run.halo.aifoundation.chat.GenerateTextRequest;
import run.halo.aifoundation.exception.StructuredOutputSchemaException;
import run.halo.aifoundation.provider.openailike.OpenAiCompatibleChatModel;
import run.halo.aifoundation.provider.openailike.OpenAiLikeProvider;
import run.halo.aifoundation.schema.OutputSpec;
import run.halo.aifoundation.service.capability.ModelCapabilityMatcher;
import run.halo.aifoundation.service.language.LanguageModelRuntimeConfiguration;
import run.halo.aifoundation.service.language.LanguageModelRuntimeFactory;
import run.halo.aifoundation.service.language.LanguageModelRuntimeProperties;
import run.halo.aifoundation.service.language.LanguageModelRuntimeSupport;
import run.halo.aifoundation.service.media.MediaResourcePolicy;
import run.halo.aifoundation.service.model.ModelRuntimeContext;
import run.halo.aifoundation.service.observation.UsageExecutionObserver;

class ChatCompletionsStructuredOutputRequestBodyTest {

    @Test
    void omittedAndFalseStrictValuesRemainDisabled() {
        var schema = openObjectSchema();

        assertThat(jsonSchema(requestBody(OutputSpec.object(schema))).get("strict"))
                .isEqualTo(false);
        assertThat(jsonSchema(requestBody(OutputSpec.builder()
                                .type(run.halo.aifoundation.schema.OutputType.OBJECT)
                                .schema(schema)
                                .strict(false)
                                .build()))
                        .get("strict"))
                .isEqualTo(false);
    }

    @Test
    void strictClosedSchemaEnablesNativeStrictMode() {
        var output = OutputSpec.builder()
                .type(run.halo.aifoundation.schema.OutputType.OBJECT)
                .schema(closedObjectSchema())
                .strict(true)
                .build();

        var responseFormat = jsonSchema(requestBody(output));

        assertThat(responseFormat)
                .containsEntry("strict", true)
                .containsEntry("name", "structured_output")
                .containsEntry("schema", closedObjectSchema());
    }

    @Test
    void nameAndDescriptionArePreserved() {
        var output = OutputSpec.builder()
                .type(run.halo.aifoundation.schema.OutputType.OBJECT)
                .name("link_metadata")
                .description("Recognized link metadata")
                .schema(openObjectSchema())
                .build();

        assertThat(jsonSchema(requestBody(output)))
                .containsEntry("name", "link_metadata")
                .containsEntry("description", "Recognized link metadata")
                .containsEntry("strict", false);
    }

    @Test
    void pluginLinksStyleOptionalSchemaRemainsNonStrict() {
        var schema = Map.<String, Object>of(
                "type", "object",
                "properties",
                        Map.of(
                                "isLinkApplication", Map.of("type", "boolean"),
                                "url", Map.of("anyOf", List.of(Map.of("type", "string"), Map.of("type", "null")))),
                "required", List.of("isLinkApplication"));

        var responseFormat = jsonSchema(requestBody(OutputSpec.object(schema)));

        assertThat(responseFormat).containsEntry("strict", false).containsEntry("schema", schema);
    }

    @Test
    void arrayAndChoiceKeepTheirTopLevelShapesThroughPromptFallback() {
        var arrayBody = requestBody(OutputSpec.array(Map.of("type", "string")));
        var choiceBody = requestBody(OutputSpec.choice(List.of("friend", "tool")));

        assertThat(arrayBody).doesNotContainKey("response_format");
        assertThat(choiceBody).doesNotContainKey("response_format");
    }

    @Test
    void rawJsonUsesJsonObjectMode() {
        assertThat(requestBody(OutputSpec.json()).get("response_format")).isEqualTo(Map.of("type", "json_object"));
    }

    @Test
    void invalidNameFailsLocally() {
        var output = OutputSpec.builder()
                .type(run.halo.aifoundation.schema.OutputType.OBJECT)
                .name("invalid name")
                .schema(openObjectSchema())
                .build();

        assertThatThrownBy(() -> requestBody(output))
                .isInstanceOfSatisfying(
                        StructuredOutputSchemaException.class,
                        error -> assertThat(error.getValidationPath()).isEqualTo("$.name"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void extraBodyCannotReplaceCanonicalInvocationFields() {
        var options = ChatCompletionsOptions.builder()
                .baseUrl("http://localhost/v1")
                .apiKey("sk-test")
                .model("gpt-test")
                .extraBody(Map.of(
                        "model",
                        "injected-model",
                        "messages",
                        List.of(Map.of("role", "user", "content", "injected")),
                        "stream",
                        false))
                .build();
        var model = new ChatCompletionsModel(options, WebClient.builder(), chatProfile());
        var prompt = new Prompt(List.of(new UserMessage("Actual message")), options);

        var body = (Map<String, Object>) ReflectionTestUtils.invokeMethod(model, "requestBody", prompt, options, true);

        assertThat(body).containsEntry("model", "gpt-test").containsEntry("stream", true);
        assertThat((List<Map<String, Object>>) body.get("messages"))
                .singleElement()
                .satisfies(message -> assertThat(message).containsEntry("content", "Actual message"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void systemPromptWithStructuredOutputSendsSingleLeadingSystemMessageToChatCompletions() throws Exception {
        var objectMapper = new ObjectMapper();
        var capturedBody = new AtomicReference<Map<String, Object>>();
        var server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            try (exchange) {
                var body = (Map<String, Object>) objectMapper.readValue(exchange.getRequestBody(), Map.class);
                capturedBody.set(body);
                var messages = (List<Map<String, Object>>) body.get("messages");
                var invalidSystemPosition = false;
                for (var index = 1; index < messages.size(); index++) {
                    if ("system".equals(messages.get(index).get("role"))) {
                        invalidSystemPosition = true;
                        break;
                    }
                }
                if (invalidSystemPosition) {
                    var error = """
                        {"error":{"message":"invalid request: System message must be at the beginning.",
                         "type":"invalid_request_error","param":null,"code":"invalid_request"}}
                        """.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(400, error.length);
                    exchange.getResponseBody().write(error);
                    return;
                }
                if (Boolean.TRUE.equals(body.get("stream"))) {
                    var sse = """
                        data: {"id":"chatcmpl-1","model":"gpt-test","choices":[{"index":0,"delta":{"role":"assistant","content":"{\\"title\\":\\"Halo\\"}"},"finish_reason":null}]}

                        data: {"id":"chatcmpl-1","model":"gpt-test","choices":[{"index":0,"delta":{},"finish_reason":"stop"}],"usage":{"prompt_tokens":10,"completion_tokens":5,"total_tokens":15}}

                        data: [DONE]

                        """.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
                    exchange.sendResponseHeaders(200, sse.length);
                    exchange.getResponseBody().write(sse);
                    return;
                }
                var payload = """
                    {"id":"chatcmpl-1","model":"gpt-test","choices":[{"index":0,
                     "message":{"role":"assistant","content":"{\\"title\\":\\"Halo\\"}"},
                     "finish_reason":"stop"}],
                     "usage":{"prompt_tokens":10,"completion_tokens":5,"total_tokens":15}}
                    """.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, payload.length);
                exchange.getResponseBody().write(payload);
            }
        });
        server.start();
        try {
            var baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
            var chatOptions = ChatCompletionsOptions.builder()
                    .baseUrl(baseUrl)
                    .endpointPath("/chat/completions")
                    .apiKey("sk-test")
                    .model("gpt-test")
                    .build();
            var chatModel = new OpenAiCompatibleChatModel(chatOptions, WebClient.builder());
            var runtimeFactory = new LanguageModelRuntimeFactory(
                    new LanguageModelRuntimeSupport(),
                    new MediaResourcePolicy(),
                    new ModelCapabilityMatcher(),
                    new LanguageModelRuntimeProperties(),
                    new UsageExecutionObserver());
            var languageModel = runtimeFactory.create(
                    chatModel,
                    new LanguageModelRuntimeConfiguration(
                            ModelRuntimeContext.unresolved("openailike"),
                            new OpenAiLikeProvider().languageModelProviderOptions(),
                            ModelCapabilities.empty()));
            var request = GenerateTextRequest.builder()
                    .system("You extract article titles.")
                    .prompt("Halo 2.28 released")
                    .output(OutputSpec.object(openObjectSchema()))
                    .build();

            var result = languageModel.generateText(request).block();

            assertThat(result).isNotNull();
            assertThat(result.getOutput()).isEqualTo(Map.of("title", "Halo"));
            var messages = (List<Map<String, Object>>) capturedBody.get().get("messages");
            assertThat(messages).extracting(message -> message.get("role")).containsExactly("system", "user");
            assertThat((String) messages.getFirst().get("content"))
                    .startsWith("You extract article titles.\n\nReturn only the requested structured output.");

            capturedBody.set(null);
            var streamOutput = languageModel.streamText(request).output().block();

            assertThat(streamOutput).isEqualTo(Map.of("title", "Halo"));
            var streamMessages = (List<Map<String, Object>>) capturedBody.get().get("messages");
            assertThat(streamMessages)
                    .extracting(message -> message.get("role"))
                    .containsExactly("system", "user");
            assertThat((String) streamMessages.getFirst().get("content"))
                    .startsWith("You extract article titles.\n\nReturn only the requested structured output.");
        } finally {
            server.stop(0);
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> requestBody(OutputSpec output) {
        var request = GenerateTextRequest.builder()
                .prompt("Generate output")
                .output(output)
                .build();
        var builder = ChatCompletionsOptions.builder()
                .baseUrl("http://localhost/v1")
                .apiKey("sk-test")
                .model("gpt-test");
        ChatCompletionsStructuredOutputOptions.apply(builder, request);
        var options = builder.build();
        var model = new ChatCompletionsModel(options, WebClient.builder(), chatProfile());
        var prompt = new Prompt(List.of(new UserMessage("Generate output")), options);
        return (Map<String, Object>) ReflectionTestUtils.invokeMethod(model, "requestBody", prompt, options, false);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> jsonSchema(Map<String, Object> requestBody) {
        var responseFormat = (Map<String, Object>) requestBody.get("response_format");
        assertThat(responseFormat).containsEntry("type", "json_schema");
        return (Map<String, Object>) responseFormat.get("json_schema");
    }

    private Map<String, Object> openObjectSchema() {
        return Map.of("type", "object", "properties", Map.of("title", Map.of("type", "string")));
    }

    private Map<String, Object> closedObjectSchema() {
        return Map.of(
                "type",
                "object",
                "additionalProperties",
                false,
                "properties",
                Map.of("title", Map.of("type", "string")),
                "required",
                List.of("title"));
    }

    private StandardChatCompletionsProfile chatProfile() {
        return new StandardChatCompletionsProfile("test-provider", "test-chat");
    }
}
