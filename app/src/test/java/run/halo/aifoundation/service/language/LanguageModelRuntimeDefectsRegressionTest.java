package run.halo.aifoundation.service.language;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import run.halo.aifoundation.chat.FinishReason;
import run.halo.aifoundation.chat.GenerateTextRequest;
import run.halo.aifoundation.chat.GenerateTextResult;
import run.halo.aifoundation.chat.PreparedStep;
import run.halo.aifoundation.chat.StopCondition;
import run.halo.aifoundation.exception.InvalidMediaContentException;
import run.halo.aifoundation.exception.ProviderApiException;
import run.halo.aifoundation.exception.UnsupportedModelCapabilityException;
import run.halo.aifoundation.lifecycle.GenerationFinishEvent;
import run.halo.aifoundation.lifecycle.GenerationLifecycle;
import run.halo.aifoundation.lifecycle.GenerationStartEvent;
import run.halo.aifoundation.lifecycle.GenerationStepFinishEvent;
import run.halo.aifoundation.lifecycle.GenerationStepStartEvent;
import run.halo.aifoundation.provider.protocol.chatcompletions.ChatCompletionsOptions;
import run.halo.aifoundation.provider.protocol.responses.ResponsesModel;
import run.halo.aifoundation.provider.protocol.responses.ResponsesResult;
import run.halo.aifoundation.provider.protocol.responses.StandardResponsesProfile;
import run.halo.aifoundation.schema.OutputSpec;
import run.halo.aifoundation.service.language.mapping.LanguageModelMessageMapper;
import run.halo.aifoundation.service.language.mapping.LanguageModelResponseMapper;
import run.halo.aifoundation.tool.ToolDefinition;

class LanguageModelRuntimeDefectsRegressionTest {

    @Test
    void simpleStreamInvokesAllLifecycleHooks() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(Flux.just(chatResponse("Hello ", null, null, null), chatResponse("world", "stop", 4, 6)));
        var model = new LanguageModelImpl(chatModel, "openai");
        var events = new ArrayList<String>();
        var finishedResult = new AtomicReference<GenerateTextResult>();

        var stream = model.streamText(GenerateTextRequest.builder()
                .prompt("Say hi")
                .lifecycle(new GenerationLifecycle() {
                    @Override
                    public Mono<Void> onStart(GenerationStartEvent event) {
                        events.add("start");
                        return Mono.empty();
                    }

                    @Override
                    public Mono<Void> onStepStart(GenerationStepStartEvent event) {
                        events.add("step-start:" + event.getStepIndex());
                        return Mono.empty();
                    }

                    @Override
                    public Mono<Void> onStepFinish(GenerationStepFinishEvent event) {
                        events.add("step-finish:" + event.getStep().getText());
                        return Mono.empty();
                    }

                    @Override
                    public Mono<Void> onFinish(GenerationFinishEvent event) {
                        events.add("finish:" + event.getResult().getText());
                        finishedResult.set(event.getResult());
                        return Mono.empty();
                    }
                })
                .build());

        StepVerifier.create(stream.result())
                .assertNext(result -> {
                    assertThat(result.getText()).isEqualTo("Hello world");
                    assertThat(result.getFinishReason()).isEqualTo(FinishReason.STOP);
                })
                .verifyComplete();

        assertThat(events).containsExactly("start", "step-start:0", "step-finish:Hello world", "finish:Hello world");
        assertThat(finishedResult.get().getUsage().getTotalTokens()).isEqualTo(10);
    }

    @Test
    void simpleStreamWithoutFinishReasonPreservesAccumulatedTextAndUsage() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(Flux.just(chatResponse("Partial ", null, 3, 2), chatResponse("answer", null, null, null)));
        var model = new LanguageModelImpl(chatModel, "openai");
        var finishedResult = new AtomicReference<GenerateTextResult>();

        var stream = model.streamText(GenerateTextRequest.builder()
                .prompt("Hi")
                .lifecycle(new GenerationLifecycle() {
                    @Override
                    public Mono<Void> onFinish(GenerationFinishEvent event) {
                        finishedResult.set(event.getResult());
                        return Mono.empty();
                    }
                })
                .build());

        StepVerifier.create(stream.result())
                .assertNext(result -> {
                    assertThat(result.getText()).isEqualTo("Partial answer");
                    assertThat(result.getUsage()).isNotNull();
                    assertThat(result.getUsage().getTotalTokens()).isEqualTo(5);
                })
                .verifyComplete();

        assertThat(finishedResult.get().getText()).isEqualTo("Partial answer");
        assertThat(finishedResult.get().getUsage().getTotalTokens()).isEqualTo(5);
    }

    @Test
    void streamingPrepareStepOverridesDoNotLeakIntoSubsequentSteps() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(
                        Flux.just(toolCallResponse("call_1", "search", "{\"q\":\"halo\"}", "tool_calls", 3, 2)),
                        Flux.just(chatResponse("Final answer", "stop", 5, 4)));
        var model = new LanguageModelImpl(chatModel, "openai");
        var stepOneActiveTools = new AtomicReference<List<String>>();
        var stepOneTemp = new AtomicReference<Double>();

        var stream = model.streamText(GenerateTextRequest.builder()
                .prompt("Find and summarize")
                .temperature(0.7)
                .tools(List.of(
                        ToolDefinition.builder()
                                .name("search")
                                .executor(ctx -> Mono.just(Map.of("ok", true)))
                                .build(),
                        ToolDefinition.builder()
                                .name("summarize")
                                .executor(ctx -> Mono.just(Map.of("ok", true)))
                                .build()))
                .stopWhen(StopCondition.stepCountIs(2))
                .prepareStep(context -> {
                    if (context.getStepIndex() == 0) {
                        return PreparedStep.builder()
                                .activeTools(List.of("search"))
                                .temperature(0.1)
                                .build();
                    }
                    stepOneActiveTools.set(context.getTools().stream()
                            .map(ToolDefinition::getName)
                            .toList());
                    stepOneTemp.set(context.getTemperature());
                    return PreparedStep.builder()
                            .activeTools(List.of("summarize"))
                            .build();
                })
                .build());

        StepVerifier.create(stream.result())
                .assertNext(result -> assertThat(result.getText()).isEqualTo("Final answer"))
                .verifyComplete();

        assertThat(stepOneActiveTools.get()).containsExactly("search", "summarize");
        assertThat(stepOneTemp.get()).isEqualTo(0.7);
    }

    @Test
    void streamingPreservesParallelSingleToolEmissionsAndEarlierUsage() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(
                        Flux.just(
                                toolCallResponse("call_1", "alpha", "{\"v\":1}", "tool_use", null, null),
                                toolCallResponse("call_2", "beta", "{\"v\":2}", "tool_use", 10, 5),
                                chatResponse("", null, null, null)),
                        Flux.just(chatResponse("Both done", "end_turn", 12, 8), chatResponse("", null, null, null)));
        var model = new LanguageModelImpl(chatModel, "anthropic");

        var stream = model.streamText(GenerateTextRequest.builder()
                .prompt("Run both tools")
                .tools(List.of(
                        ToolDefinition.builder()
                                .name("alpha")
                                .executor(ctx -> Mono.just(Map.of("r", "a")))
                                .build(),
                        ToolDefinition.builder()
                                .name("beta")
                                .executor(ctx -> Mono.just(Map.of("r", "b")))
                                .build()))
                .stopWhen(StopCondition.stepCountIs(2))
                .build());

        StepVerifier.create(stream.result())
                .assertNext(result -> {
                    assertThat(result.getText()).isEqualTo("Both done");
                    assertThat(result.getFinishReason()).isEqualTo(FinishReason.STOP);
                    assertThat(result.getSteps()).hasSize(2);
                    assertThat(result.getSteps().getFirst().getToolCalls())
                            .extracting("toolCallId")
                            .containsExactly("call_1", "call_2");
                    assertThat(result.getSteps().getFirst().getFinishReason()).isEqualTo(FinishReason.TOOL_CALLS);
                    assertThat(result.getSteps().getFirst().getUsage().getTotalTokens())
                            .isEqualTo(15);
                    assertThat(result.getSteps().get(1).getUsage().getTotalTokens())
                            .isEqualTo(20);
                })
                .verifyComplete();
    }

    @Test
    void structuredOutputDoesNotRedactBusinessFieldsNamedTokenSecretOrPassword() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(chatResponse(
                        "{\"tokenCount\":128,\"passwordPolicy\":\"strong\",\"secretHint\":\"none\"}", "stop", 3, 5));
        var model = new LanguageModelImpl(chatModel, "openai");
        var schema = Map.<String, Object>of(
                "type", "object",
                "properties",
                        Map.of(
                                "tokenCount", Map.of("type", "integer"),
                                "passwordPolicy", Map.of("type", "string"),
                                "secretHint", Map.of("type", "string")),
                "required", List.of("tokenCount", "passwordPolicy", "secretHint"));

        StepVerifier.create(model.generateText(GenerateTextRequest.builder()
                        .prompt("Generate config")
                        .output(OutputSpec.object(schema))
                        .build()))
                .assertNext(result -> {
                    assertThat(result.getOutput()).isInstanceOf(Map.class);
                    @SuppressWarnings("unchecked")
                    var output = (Map<String, Object>) result.getOutput();
                    assertThat(output)
                            .containsEntry("tokenCount", 128)
                            .containsEntry("passwordPolicy", "strong")
                            .containsEntry("secretHint", "none");
                })
                .verifyComplete();
    }

    @Test
    void doesNotRetryDeterministicDomainOrClientErrors() {
        var capabilityModel = mock(ChatModel.class);
        when(capabilityModel.call(any(Prompt.class)))
                .thenThrow(new UnsupportedModelCapabilityException(
                        "m", "p", "openai", "language.imageInput", true, false));
        StepVerifier.create(new LanguageModelImpl(capabilityModel, "openai")
                        .generateText(GenerateTextRequest.builder()
                                .prompt("Hi")
                                .maxRetries(2)
                                .build()))
                .expectError(UnsupportedModelCapabilityException.class)
                .verify();
        verify(capabilityModel, times(1)).call(any(Prompt.class));

        var mediaModel = mock(ChatModel.class);
        when(mediaModel.call(any(Prompt.class))).thenThrow(new InvalidMediaContentException("bad media"));
        StepVerifier.create(new LanguageModelImpl(mediaModel, "openai")
                        .generateText(GenerateTextRequest.builder()
                                .prompt("Hi")
                                .maxRetries(2)
                                .build()))
                .expectError(InvalidMediaContentException.class)
                .verify();
        verify(mediaModel, times(1)).call(any(Prompt.class));

        var api400Model = mock(ChatModel.class);
        when(api400Model.call(any(Prompt.class))).thenThrow(new ProviderApiException("bad request", 400, "openai"));
        StepVerifier.create(new LanguageModelImpl(api400Model, "openai")
                        .generateText(GenerateTextRequest.builder()
                                .prompt("Hi")
                                .maxRetries(2)
                                .build()))
                .expectError(ProviderApiException.class)
                .verify();
        verify(api400Model, times(1)).call(any(Prompt.class));
    }

    @Test
    void mapsAnthropicAndResponsesFinishReasonsAccurately() {
        var mapper = new LanguageModelResponseMapper("anthropic", new LanguageModelMessageMapper("anthropic"));
        assertThat(mapper.mapFinishReason("end_turn")).isEqualTo(FinishReason.STOP);
        assertThat(mapper.mapFinishReason("stop_sequence")).isEqualTo(FinishReason.STOP);
        assertThat(mapper.mapFinishReason("tool_use")).isEqualTo(FinishReason.TOOL_CALLS);
        assertThat(mapper.mapFinishReason("refusal")).isEqualTo(FinishReason.CONTENT_FILTER);
        assertThat(mapper.mapFinishReason("max_output_tokens")).isEqualTo(FinishReason.LENGTH);

        var options = ChatCompletionsOptions.builder()
                .baseUrl("http://localhost/v1")
                .apiKey("sk-test")
                .model("gpt-test")
                .build();
        var responsesModel = new ResponsesModel(
                options, WebClient.builder(), new StandardResponsesProfile("openai", "openai-responses"));
        var incompleteResult = new ResponsesResult(
                "resp_1",
                "gpt-test",
                "incomplete",
                "cut off",
                "",
                List.of(),
                List.of(),
                List.of(),
                null,
                Map.of("incomplete_details", Map.of("reason", "max_output_tokens")));
        var response = (ChatResponse)
                ReflectionTestUtils.invokeMethod(responsesModel, "response", incompleteResult, "diag-1", true);
        assertThat(response).isNotNull();
        assertThat(response.getResult().getMetadata().getFinishReason()).isEqualTo("max_output_tokens");
        assertThat(mapper.mapFinishReason(response.getResult().getMetadata().getFinishReason()))
                .isEqualTo(FinishReason.LENGTH);
    }

    @Test
    void simpleStreamDeduplicatesRepeatedFinishReasonChunks() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(Flux.just(chatResponse("Hi", "stop", 3, 2), chatResponse("", "stop", 3, 2)));
        var model = new LanguageModelImpl(chatModel, "openai");
        var stepFinishCalls = new java.util.concurrent.atomic.AtomicInteger();
        var finishCalls = new java.util.concurrent.atomic.AtomicInteger();

        var stream = model.streamText(GenerateTextRequest.builder()
                .prompt("Hi")
                .lifecycle(new GenerationLifecycle() {
                    @Override
                    public Mono<Void> onStepFinish(GenerationStepFinishEvent event) {
                        stepFinishCalls.incrementAndGet();
                        return Mono.empty();
                    }

                    @Override
                    public Mono<Void> onFinish(GenerationFinishEvent event) {
                        finishCalls.incrementAndGet();
                        return Mono.empty();
                    }
                })
                .build());

        var parts = stream.fullStream().collectList().block();
        assertThat(parts).isNotNull();
        assertThat(parts.stream()
                        .filter(p -> run.halo.aifoundation.part.PartType.FINISH_STEP.equals(p.getType()))
                        .count())
                .isEqualTo(1);
        assertThat(parts.stream()
                        .filter(p -> run.halo.aifoundation.part.PartType.FINISH.equals(p.getType()))
                        .count())
                .isEqualTo(1);
        assertThat(stepFinishCalls).hasValue(1);
        assertThat(finishCalls).hasValue(1);
    }

    @Test
    void streamingPreservesWhitespaceOnlyReasoningDeltas() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(Flux.just(
                        reasoningChunk("Step", null),
                        reasoningChunk(" ", null),
                        reasoningChunk("1", null),
                        chatResponse("Answer", "stop", 2, 3)));
        var model = new LanguageModelImpl(chatModel, "ollama");

        var stream =
                model.streamText(GenerateTextRequest.builder().prompt("Think").build());
        var reasoningDeltas = stream.fullStream()
                .filter(p -> run.halo.aifoundation.part.PartType.REASONING_DELTA.equals(p.getType()))
                .map(run.halo.aifoundation.part.TextStreamPart::getDelta)
                .collectList()
                .block();
        assertThat(reasoningDeltas).containsExactly("Step", " ", "1");

        StepVerifier.create(stream.result())
                .assertNext(result -> {
                    assertThat(result.getReasoningText()).isEqualTo("Step 1");
                    assertThat(result.getSteps())
                            .singleElement()
                            .satisfies(
                                    step -> assertThat(step.getReasoningText()).isEqualTo("Step 1"));
                    assertThat(result.getText()).isEqualTo("Answer");
                })
                .verifyComplete();
    }

    private ChatResponse reasoningChunk(String reasoning, String finishReason) {
        var assistant = AssistantMessage.builder()
                .content("")
                .properties(Map.of("reasoningContent", reasoning))
                .build();
        var generation = new Generation(
                assistant,
                ChatGenerationMetadata.builder().finishReason(finishReason).build());
        return new ChatResponse(
                List.of(generation), ChatResponseMetadata.builder().build());
    }

    private ChatResponse chatResponse(
            String text, String finishReason, Integer promptTokens, Integer completionTokens) {
        var generation = new Generation(
                new AssistantMessage(text),
                ChatGenerationMetadata.builder().finishReason(finishReason).build());
        var metadata = ChatResponseMetadata.builder();
        if (promptTokens != null || completionTokens != null) {
            metadata.usage(new DefaultUsage(promptTokens, completionTokens));
        }
        return new ChatResponse(List.of(generation), metadata.build());
    }

    private ChatResponse toolCallResponse(
            String id, String name, String args, String finishReason, Integer promptTokens, Integer completionTokens) {
        var assistant = AssistantMessage.builder()
                .content("")
                .toolCalls(List.of(new AssistantMessage.ToolCall(id, "function", name, args)))
                .build();
        var generation = new Generation(
                assistant,
                ChatGenerationMetadata.builder().finishReason(finishReason).build());
        var metadata = ChatResponseMetadata.builder();
        if (promptTokens != null || completionTokens != null) {
            metadata.usage(new DefaultUsage(promptTokens, completionTokens));
        }
        return new ChatResponse(List.of(generation), metadata.build());
    }
}
