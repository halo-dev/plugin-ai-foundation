package run.halo.aifoundation.service.language;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.content.Media;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.test.StepVerifier;
import run.halo.aifoundation.capability.InputSource;
import run.halo.aifoundation.capability.LanguageCapability;
import run.halo.aifoundation.capability.ModelCapabilities;
import run.halo.aifoundation.chat.FinishReason;
import run.halo.aifoundation.chat.GenerateTextRequest;
import run.halo.aifoundation.chat.GenerationTimeouts;
import run.halo.aifoundation.chat.PreparedStep;
import run.halo.aifoundation.chat.ReasoningOptions;
import run.halo.aifoundation.chat.StepContext;
import run.halo.aifoundation.chat.StopCondition;
import run.halo.aifoundation.control.CancellationSource;
import run.halo.aifoundation.exception.AiGenerationCancelledException;
import run.halo.aifoundation.exception.AiGenerationTimeoutException;
import run.halo.aifoundation.exception.StructuredOutputSchemaException;
import run.halo.aifoundation.exception.StructuredOutputTerminationException;
import run.halo.aifoundation.exception.StructuredOutputValidationException;
import run.halo.aifoundation.exception.UnsupportedModelCapabilityException;
import run.halo.aifoundation.lifecycle.GenerationLifecycle;
import run.halo.aifoundation.lifecycle.GenerationStepFinishEvent;
import run.halo.aifoundation.lifecycle.GenerationStepStartEvent;
import run.halo.aifoundation.lifecycle.GenerationToolCallFinishEvent;
import run.halo.aifoundation.lifecycle.GenerationToolCallStartEvent;
import run.halo.aifoundation.media.DataContent;
import run.halo.aifoundation.message.ModelMessage;
import run.halo.aifoundation.message.ModelMessagePart;
import run.halo.aifoundation.message.ModelMessageRole;
import run.halo.aifoundation.part.PartType;
import run.halo.aifoundation.part.TextStreamPart;
import run.halo.aifoundation.provider.deepseek.DeepSeekProvider;
import run.halo.aifoundation.provider.kimi.KimiProvider;
import run.halo.aifoundation.provider.mimo.MiMoProvider;
import run.halo.aifoundation.provider.ollama.OllamaChatOptions;
import run.halo.aifoundation.provider.protocol.chatcompletions.ChatCompletionsOptions;
import run.halo.aifoundation.provider.support.LanguageModelProviderOptions;
import run.halo.aifoundation.provider.support.ReasoningControlOptions;
import run.halo.aifoundation.provider.tokenhub.TokenHubProvider;
import run.halo.aifoundation.provider.transport.ProviderHttpException;
import run.halo.aifoundation.provider.zhipu.ZhiPuProvider;
import run.halo.aifoundation.schema.OutputSpec;
import run.halo.aifoundation.service.capability.ModelCapabilityMatcher;
import run.halo.aifoundation.service.language.stream.StreamProtocolNormalizer;
import run.halo.aifoundation.service.media.MediaResourcePolicy;
import run.halo.aifoundation.service.model.ModelRuntimeContext;
import run.halo.aifoundation.service.observation.NormalizedUsage;
import run.halo.aifoundation.service.observation.UsageCallSession;
import run.halo.aifoundation.service.observation.UsageExecutionObserver;
import run.halo.aifoundation.service.observation.UsageUnitKind;
import run.halo.aifoundation.tool.ToolApprovalRequest;
import run.halo.aifoundation.tool.ToolApprovalResponse;
import run.halo.aifoundation.tool.ToolCall;
import run.halo.aifoundation.tool.ToolCallRepairResult;
import run.halo.aifoundation.tool.ToolDefinition;
import run.halo.aifoundation.tool.ToolError;
import run.halo.aifoundation.tool.ToolExecutor;
import run.halo.aifoundation.tool.ToolResult;

class LanguageModelImplTest {

    @Test
    void streamTextMarksErrorPartsAsLogicalCallFailureForFilteredProjections() {
        var session = mock(UsageCallSession.class);
        var model = new LanguageModelImpl(mock(ChatModel.class), "openai");
        var request = GenerateTextRequest.builder().prompt(" ").build();

        StepVerifier.create(model.streamText(request)
                        .textStream()
                        .contextWrite(context -> context.put(UsageCallSession.REACTOR_CONTEXT_KEY, session)))
                .verifyComplete();

        verify(session).fail(any(IllegalStateException.class), eq(0));
    }

    @Test
    void nonStructuredOutputProjectionDoesNotInvokeProvider() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.just(chatResponse("Done", "stop", 1, 1)));
        var model = new LanguageModelImpl(chatModel, "openai");

        StepVerifier.create(model.streamText(
                                GenerateTextRequest.builder().prompt("Hello").build())
                        .output())
                .verifyComplete();

        org.mockito.Mockito.verifyNoInteractions(chatModel);
    }

    @Test
    void generateText_mapsMessagesAndOptionsToSpringPrompt() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("Done", "stop", 3, 5));
        var model = new LanguageModelImpl(chatModel, "openai");

        var request = GenerateTextRequest.builder()
                .system("You are concise.")
                .messages(List.of(ModelMessage.user("Hello"), ModelMessage.assistant("Hi")))
                .temperature(0.2)
                .maxOutputTokens(128)
                .topP(0.9)
                .topK(40)
                .presencePenalty(0.1)
                .frequencyPenalty(0.3)
                .stopSequences(List.of("END"))
                .build();

        StepVerifier.create(model.generateText(request))
                .assertNext(result -> {
                    assertThat(result.getText()).isEqualTo("Done");
                    assertThat(result.getContent()).singleElement().satisfies(part -> {
                        assertThat(part.getType()).isEqualTo("text");
                        assertThat(part.getText()).isEqualTo("Done");
                    });
                    assertThat(result.getFinishReason()).isEqualTo(FinishReason.STOP);
                    assertThat(result.getRawFinishReason()).isEqualTo("stop");
                    assertThat(result.getUsage().getInputTokens()).isEqualTo(3);
                    assertThat(result.getUsage().getOutputTokens()).isEqualTo(5);
                    assertThat(result.getUsage().getTotalTokens()).isEqualTo(8);
                    assertThat(result.getTotalUsage().getTotalTokens()).isEqualTo(8);
                    assertThat(result.getRequest().getMetadata()).containsEntry("providerType", "openai");
                    assertThat(result.getResponse().getMessages())
                            .singleElement()
                            .satisfies(message -> assertThat(message.getRole())
                                    .isEqualTo(run.halo.aifoundation.message.ModelMessageRole.ASSISTANT));
                    assertThat(result.getResponseMessages()).singleElement().satisfies(message -> {
                        assertThat(message.getRole()).isEqualTo(ModelMessageRole.ASSISTANT);
                        assertThat(message.getContent().getFirst().getType()).isEqualTo(PartType.TEXT);
                        assertThat(message.getContent().getFirst().getText()).isEqualTo("Done");
                    });
                    assertThat(result.getSteps()).singleElement().satisfies(step -> {
                        assertThat(step.getStepIndex()).isZero();
                        assertThat(step.getText()).isEqualTo("Done");
                        assertThat(step.getUsage().getTotalTokens()).isEqualTo(8);
                        assertThat(step.getResponseMessages()).containsExactlyElementsOf(result.getResponseMessages());
                    });
                })
                .verifyComplete();

        var captor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(captor.capture());

        var prompt = captor.getValue();
        assertThat(prompt.getInstructions())
                .extracting(message -> message.getMessageType().getValue())
                .containsExactly("system", "user", "assistant");
        assertThat(prompt.getOptions().getTemperature()).isEqualTo(0.2);
        assertThat(prompt.getOptions().getMaxTokens()).isEqualTo(128);
        assertThat(prompt.getOptions().getTopP()).isEqualTo(0.9);
        assertThat(prompt.getOptions().getTopK()).isEqualTo(40);
        assertThat(prompt.getOptions().getPresencePenalty()).isEqualTo(0.1);
        assertThat(prompt.getOptions().getFrequencyPenalty()).isEqualTo(0.3);
        assertThat(prompt.getOptions().getStopSequences()).containsExactly("END");
    }

    @Test
    void generateText_mapsUserImageDataToSpringMedia() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("Done", "stop", 3, 5));
        var model = languageModelWithCapabilities(
                chatModel,
                LanguageCapability.builder()
                        .imageInput(true)
                        .inputMediaTypes(List.of("image/*"))
                        .inputSources(List.of(InputSource.DATA))
                        .build());

        StepVerifier.create(model.generateText(GenerateTextRequest.builder()
                        .messages(List.of(new ModelMessage(
                                ModelMessageRole.USER,
                                List.of(
                                        ModelMessagePart.text("Describe this"),
                                        ModelMessagePart.image(
                                                DataContent.data(new byte[] {1, 2, 3}, "image/png", "diagram.png"))))))
                        .build()))
                .assertNext(result -> assertThat(result.getText()).isEqualTo("Done"))
                .verifyComplete();

        var captor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(captor.capture());
        var userMessage = (UserMessage) captor.getValue().getInstructions().getFirst();
        assertThat(userMessage.getText()).isEqualTo("Describe this");
        assertThat(userMessage.getMedia()).singleElement().satisfies(media -> {
            assertThat(media.getMimeType().toString()).isEqualTo("image/png");
            assertThat(media.getName()).isEqualTo("diagram.png");
            assertThat((byte[]) media.getData()).containsExactly(1, 2, 3);
        });
        assertThat(model.capabilities().modelCapabilities().getLanguage().getImageInput())
                .isTrue();
    }

    @Test
    void generateText_mapsUserFileDataToSpringMedia() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("Done", "stop", 3, 5));
        var model = languageModelWithCapabilities(
                chatModel,
                LanguageCapability.builder()
                        .fileInput(true)
                        .inputMediaTypes(List.of("application/pdf"))
                        .inputSources(List.of(InputSource.DATA))
                        .build());

        StepVerifier.create(model.generateText(GenerateTextRequest.builder()
                        .messages(List.of(new ModelMessage(
                                ModelMessageRole.USER,
                                List.of(
                                        ModelMessagePart.text("Summarize this"),
                                        ModelMessagePart.file(
                                                DataContent.data(new byte[] {4, 5}, "application/pdf", "brief.pdf"))))))
                        .build()))
                .assertNext(result -> assertThat(result.getText()).isEqualTo("Done"))
                .verifyComplete();

        var captor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(captor.capture());
        var userMessage = (UserMessage) captor.getValue().getInstructions().getFirst();
        assertThat(userMessage.getMedia()).singleElement().satisfies(media -> {
            assertThat(media.getMimeType().toString()).isEqualTo("application/pdf");
            assertThat(media.getName()).isEqualTo("brief.pdf");
            assertThat((byte[]) media.getData()).containsExactly(4, 5);
        });
    }

    @Test
    void generateText_preservesAssistantUrlMediaHistory() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("Done", "stop", 3, 5));
        var model = languageModelWithCapabilities(
                chatModel,
                LanguageCapability.builder()
                        .imageInput(true)
                        .inputMediaTypes(List.of("image/*"))
                        .inputSources(List.of(InputSource.URL))
                        .build());

        StepVerifier.create(model.generateText(GenerateTextRequest.builder()
                        .messages(List.of(
                                ModelMessage.assistant(List.of(
                                        ModelMessagePart.text("Generated this image earlier."),
                                        ModelMessagePart.image(DataContent.url(
                                                "https://example.com/image.png", "image/png", "image.png")))),
                                ModelMessage.user("Use that image as context.")))
                        .build()))
                .assertNext(result -> assertThat(result.getText()).isEqualTo("Done"))
                .verifyComplete();

        var captor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(captor.capture());
        var assistantMessage = captor.getValue().getInstructions().stream()
                .filter(AssistantMessage.class::isInstance)
                .map(AssistantMessage.class::cast)
                .findFirst()
                .orElseThrow();
        assertThat(assistantMessage.getText()).isEqualTo("Generated this image earlier.");
        assertThat(assistantMessage.getMedia())
                .singleElement()
                .extracting(Media::getData)
                .isEqualTo("https://example.com/image.png");
    }

    @Test
    void generateText_allowsTokenHubUploadedMediaReferences() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("Done", "stop", 1, 1));
        var model = languageModelWithCapabilities(
                chatModel,
                "tokenhub",
                new TokenHubProvider().languageModelProviderOptions(),
                LanguageCapability.builder()
                        .fileInput(true)
                        .inputMediaTypes(List.of("video/mp4"))
                        .inputSources(List.of(InputSource.URL))
                        .build());

        StepVerifier.create(model.generateText(GenerateTextRequest.builder()
                        .messages(List.of(new ModelMessage(
                                ModelMessageRole.USER,
                                List.of(
                                        ModelMessagePart.text("Describe"),
                                        ModelMessagePart.file(
                                                DataContent.url("ms://uploaded-video", "video/mp4", "clip.mp4"))))))
                        .build()))
                .assertNext(result -> assertThat(result.getText()).isEqualTo("Done"))
                .verifyComplete();

        verify(chatModel).call(any(Prompt.class));
    }

    @Test
    void generateText_rejectsSystemMediaBeforeProviderCall() {
        var chatModel = mock(ChatModel.class);
        var model = languageModelWithCapabilities(
                chatModel,
                LanguageCapability.builder()
                        .imageInput(true)
                        .inputMediaTypes(List.of("image/*"))
                        .inputSources(List.of(InputSource.DATA))
                        .build());

        StepVerifier.create(model.generateText(GenerateTextRequest.builder()
                        .messages(List.of(new ModelMessage(
                                ModelMessageRole.SYSTEM,
                                List.of(ModelMessagePart.image(DataContent.data(new byte[] {1}, "image/png"))))))
                        .build()))
                .expectErrorMessage("media content part is only supported for user or assistant messages")
                .verify();

        verify(chatModel, times(0)).call(any(Prompt.class));
    }

    @Test
    void generateText_rejectsSourcePartBeforeProviderCall() {
        var chatModel = mock(ChatModel.class);
        var model = new LanguageModelImpl(chatModel, "openai");
        var sourcePart = new ModelMessagePart();
        sourcePart.setType(PartType.SOURCE);

        StepVerifier.create(model.generateText(GenerateTextRequest.builder()
                        .messages(List.of(new ModelMessage(ModelMessageRole.USER, List.of(sourcePart))))
                        .build()))
                .expectErrorMessage("unsupported content part type: source")
                .verify();

        verify(chatModel, times(0)).call(any(Prompt.class));
    }

    @Test
    void generateText_rejectsUnknownImageCapabilityBeforeProviderCall() {
        var chatModel = mock(ChatModel.class);
        var model = new LanguageModelImpl(chatModel, "openai");

        StepVerifier.create(model.generateText(GenerateTextRequest.builder()
                        .messages(List.of(new ModelMessage(
                                ModelMessageRole.USER,
                                List.of(ModelMessagePart.image(DataContent.data(new byte[] {1}, "image/png"))))))
                        .build()))
                .expectErrorSatisfies(error -> {
                    assertThat(error).isInstanceOf(UnsupportedModelCapabilityException.class);
                    var capabilityError = (UnsupportedModelCapabilityException) error;
                    assertThat(capabilityError.getCapabilityPath()).isEqualTo("language.imageInput");
                    assertThat(capabilityError.getExpectedValue()).isEqualTo(Boolean.TRUE);
                    assertThat(capabilityError.getActualValue()).isNull();
                    assertThat(capabilityError.getMessageIndex()).isZero();
                    assertThat(capabilityError.getPartIndex()).isZero();
                })
                .verify();

        verify(chatModel, times(0)).call(any(Prompt.class));
    }

    @Test
    void generateText_rejectsUnsupportedUrlInputSourceBeforeProviderCall() {
        var chatModel = mock(ChatModel.class);
        var model = languageModelWithCapabilities(
                chatModel,
                LanguageCapability.builder()
                        .imageInput(true)
                        .inputMediaTypes(List.of("image/*"))
                        .inputSources(List.of(InputSource.DATA))
                        .build());

        StepVerifier.create(model.generateText(GenerateTextRequest.builder()
                        .messages(List.of(new ModelMessage(
                                ModelMessageRole.USER,
                                List.of(ModelMessagePart.image(
                                        DataContent.url("https://example.com/image.png", "image/png"))))))
                        .build()))
                .expectErrorSatisfies(error -> {
                    assertThat(error).isInstanceOf(UnsupportedModelCapabilityException.class);
                    var capabilityError = (UnsupportedModelCapabilityException) error;
                    assertThat(capabilityError.getCapabilityPath()).isEqualTo("language.inputSources");
                    assertThat(capabilityError.getExpectedValue()).isEqualTo(List.of(InputSource.URL));
                    assertThat(capabilityError.getActualValue()).isEqualTo(List.of(InputSource.DATA));
                })
                .verify();

        verify(chatModel, times(0)).call(any(Prompt.class));
    }

    @Test
    void generateText_retriesRetryableProviderFailures() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class)))
                .thenThrow(new IllegalStateException("temporary outage"))
                .thenReturn(chatResponse("Recovered", "stop", 1, 1));
        var model = new LanguageModelImpl(chatModel, "openai");

        StepVerifier.create(model.generateText(GenerateTextRequest.builder()
                        .prompt("Hello")
                        .maxRetries(1)
                        .build()))
                .assertNext(result -> assertThat(result.getText()).isEqualTo("Recovered"))
                .verifyComplete();

        verify(chatModel, times(2)).call(any(Prompt.class));
    }

    @Test
    void generateText_retriesRateLimitedProviderFailures() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class)))
                .thenThrow(new ProviderHttpException("tokenhub", "chat", 429, "{}"))
                .thenReturn(chatResponse("Recovered", "stop", 1, 1));
        var model = new LanguageModelImpl(chatModel, "openai");

        StepVerifier.create(model.generateText(GenerateTextRequest.builder()
                        .prompt("Hello")
                        .maxRetries(1)
                        .build()))
                .assertNext(result -> assertThat(result.getText()).isEqualTo("Recovered"))
                .verifyComplete();

        verify(chatModel, times(2)).call(any(Prompt.class));
    }

    @Test
    void generateText_doesNotRetryDeterministicProviderFailures() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenThrow(new ProviderHttpException("tokenhub", "chat", 400, "{}"));
        var model = new LanguageModelImpl(chatModel, "openai");

        StepVerifier.create(model.generateText(GenerateTextRequest.builder()
                        .prompt("Hello")
                        .maxRetries(2)
                        .build()))
                .expectErrorSatisfies(error -> assertThat(error).isInstanceOf(ProviderHttpException.class))
                .verify();

        verify(chatModel).call(any(Prompt.class));
    }

    @Test
    void generateText_doesNotRetryInBandErrorsReportedWithHttp200() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenThrow(new ProviderHttpException("tokenhub", "chat", 200, "{}"));
        var model = new LanguageModelImpl(chatModel, "openai");

        StepVerifier.create(model.generateText(GenerateTextRequest.builder()
                        .prompt("Hello")
                        .maxRetries(2)
                        .build()))
                .expectErrorSatisfies(error -> assertThat(error).isInstanceOf(ProviderHttpException.class))
                .verify();

        verify(chatModel).call(any(Prompt.class));
    }

    @Test
    void generateText_disablesRetriesWhenMaxRetriesIsZero() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenThrow(new IllegalStateException("temporary outage"));
        var model = new LanguageModelImpl(chatModel, "openai");

        StepVerifier.create(model.generateText(GenerateTextRequest.builder()
                        .prompt("Hello")
                        .maxRetries(0)
                        .build()))
                .expectErrorMessage("temporary outage")
                .verify();

        verify(chatModel).call(any(Prompt.class));
    }

    @Test
    void generateText_rejectsNegativeMaxRetries() {
        var model = new LanguageModelImpl(mock(ChatModel.class), "openai");

        StepVerifier.create(model.generateText(GenerateTextRequest.builder()
                        .prompt("Hello")
                        .maxRetries(-1)
                        .build()))
                .expectErrorMessage("maxRetries must not be negative")
                .verify();
    }

    @Test
    void generateText_rejectsSeedWhenProviderCannotMapIt() {
        var model = new LanguageModelImpl(mock(ChatModel.class), "simple");

        StepVerifier.create(model.generateText(
                        GenerateTextRequest.builder().prompt("Hello").seed(42).build()))
                .expectErrorMessage("seed is not supported by provider type: simple")
                .verify();
    }

    @Test
    void generateText_rejectsSeedWhenDeepSeekDedicatedProviderCannotMapIt() {
        var model = new LanguageModelImpl(
                mock(ChatModel.class), "deepseek", new DeepSeekProvider().languageModelProviderOptions());

        StepVerifier.create(model.generateText(
                        GenerateTextRequest.builder().prompt("Hello").seed(42).build()))
                .expectErrorMessage("seed is not supported by provider type: deepseek")
                .verify();
    }

    @Test
    void generateText_mapsHeadersWithDeepSeekOpenAiCompatibleAdapter() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("Done", "stop", 1, 1));
        var model = new LanguageModelImpl(chatModel, "deepseek", new DeepSeekProvider().languageModelProviderOptions());

        StepVerifier.create(model.generateText(GenerateTextRequest.builder()
                        .prompt("Hello")
                        .headers(Map.of("X-Trace-Id", "trace-1"))
                        .build()))
                .expectNextCount(1)
                .verifyComplete();

        var captor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(captor.capture());
        assertThat(((ChatCompletionsOptions) captor.getValue().getOptions()).getCustomHeaders())
                .containsEntry("X-Trace-Id", "trace-1");
    }

    @Test
    void generateText_prepareStepCanOverrideSeedAndRetryBudget() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("Done", "stop", 1, 1));
        var providerOptions = LanguageModelProviderOptions.builder()
                .requestHeadersSupported(true)
                .seedSupported(true)
                .chatOptionsFactory(request -> ChatCompletionsOptions.builder()
                        .temperature(request.getTemperature())
                        .maxTokens(request.getMaxOutputTokens())
                        .seed(request.getSeed())
                        .build())
                .build();
        var model = new LanguageModelImpl(chatModel, "openai", providerOptions);

        StepVerifier.create(model.generateText(GenerateTextRequest.builder()
                        .prompt("Hello")
                        .seed(1)
                        .maxRetries(2)
                        .prepareStep(context -> {
                            assertThat(context.getSeed()).isEqualTo(1);
                            assertThat(context.getMaxRetries()).isEqualTo(2);
                            return PreparedStep.builder().seed(42).maxRetries(0).build();
                        })
                        .build()))
                .assertNext(result -> assertThat(result.getText()).isEqualTo("Done"))
                .verifyComplete();

        var captor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(captor.capture());
        assertThat(((ChatCompletionsOptions) captor.getValue().getOptions()).getSeed())
                .isEqualTo(42);
    }

    @Test
    void generateText_prepareStepExposesAndOverridesExpandedTypedSettings() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("Done", "stop", 1, 1));
        var seenRequest = new java.util.concurrent.atomic.AtomicReference<GenerateTextRequest>();
        var providerOptions = LanguageModelProviderOptions.builder()
                .chatOptionsFactory(request -> {
                    seenRequest.set(request);
                    return ChatCompletionsOptions.builder().build();
                })
                .build();
        var model = new LanguageModelImpl(chatModel, "openai", providerOptions);

        StepVerifier.create(model.generateText(GenerateTextRequest.builder()
                        .prompt("Hello")
                        .minP(0.1)
                        .repetitionPenalty(1.1)
                        .topLogprobs(2)
                        .parallelToolCalls(true)
                        .prepareStep(context -> {
                            assertThat(context.getMinP()).isEqualTo(0.1);
                            assertThat(context.getRepetitionPenalty()).isEqualTo(1.1);
                            assertThat(context.getLogprobs()).isTrue();
                            assertThat(context.getTopLogprobs()).isEqualTo(2);
                            assertThat(context.getParallelToolCalls()).isTrue();
                            return PreparedStep.builder()
                                    .minP(0.2)
                                    .repetitionPenalty(1.3)
                                    .topLogprobs(4)
                                    .parallelToolCalls(false)
                                    .build();
                        })
                        .build()))
                .expectNextCount(1)
                .verifyComplete();

        assertThat(seenRequest.get().getMinP()).isEqualTo(0.2);
        assertThat(seenRequest.get().getRepetitionPenalty()).isEqualTo(1.3);
        assertThat(seenRequest.get().getLogprobs()).isTrue();
        assertThat(seenRequest.get().getTopLogprobs()).isEqualTo(4);
        assertThat(seenRequest.get().getParallelToolCalls()).isFalse();
    }

    @Test
    void stopConditionsReceivePreparedTypedSettingsForStreamingAndNonStreaming() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("Done", "stop", 1, 1));
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(Flux.just(toolCallResponse("call_1", "weather", "{}", 1, 1)));
        var providerOptions = LanguageModelProviderOptions.builder()
                .seedSupported(true)
                .chatOptionsFactory(request -> ChatCompletionsOptions.builder().build())
                .toolCallingChatOptionsFactory((request, toolCallbacks, toolNames) -> ChatCompletionsOptions.builder()
                        .toolCallbacks(toolCallbacks)
                        .build())
                .build();
        var model = new LanguageModelImpl(chatModel, "openai", providerOptions);
        var nonStreamingContext = new AtomicReference<StepContext>();
        var streamingContext = new AtomicReference<StepContext>();

        StepVerifier.create(model.generateText(requestWithPreparedSettings(context -> {
                    nonStreamingContext.set(context);
                    return false;
                })))
                .expectNextCount(1)
                .verifyComplete();
        StepVerifier.create(model.streamText(requestWithPreparedSettings(context -> {
                            streamingContext.set(context);
                            return false;
                        }))
                        .result())
                .expectNextCount(1)
                .verifyComplete();

        assertPreparedSettings(nonStreamingContext.get());
        assertPreparedSettings(streamingContext.get());
    }

    @Test
    void generateText_validatesTopLogprobsBeforeProviderInvocation() {
        var model = new LanguageModelImpl(mock(ChatModel.class), "openai");

        StepVerifier.create(model.generateText(GenerateTextRequest.builder()
                        .prompt("Hello")
                        .topLogprobs(-1)
                        .build()))
                .expectErrorMessage("topLogprobs must not be negative")
                .verify();

        StepVerifier.create(model.generateText(GenerateTextRequest.builder()
                        .prompt("Hello")
                        .logprobs(false)
                        .topLogprobs(1)
                        .build()))
                .expectErrorMessage("topLogprobs cannot be set when logprobs is false")
                .verify();
    }

    @Test
    void generateText_appliesEffectiveOpenAiMaxCompletionTokenMapping() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("Done", "stop", 1, 1));
        var mappings = new run.halo.aifoundation.provider.mapping.EffectiveParameterMappings(Map.of(
                run.halo.aifoundation.provider.mapping.ModelParameter.MAX_OUTPUT_TOKENS,
                new run.halo.aifoundation.provider.mapping.EffectiveParameterMappings.EffectiveMapping(
                        run.halo.aifoundation.extension.ModelParameterMappings.Mode.TEMPLATE,
                        "openai.max-completion-tokens",
                        null,
                        run.halo.aifoundation.provider.mapping.EffectiveParameterMappings.Source.MODEL)));
        var composition = LanguageModelRuntimeComposition.create(
                "openai",
                "gpt-5",
                LanguageModelProviderOptions.builder()
                        .chatOptionsFactory(request -> ChatCompletionsOptions.builder()
                                .maxTokens(request.getMaxOutputTokens())
                                .build())
                        .build(),
                new LanguageModelRuntimeSupport());
        var model = new LanguageModelImpl(chatModel, composition, mappings);

        StepVerifier.create(model.generateText(GenerateTextRequest.builder()
                        .prompt("Hello")
                        .maxOutputTokens(256)
                        .build()))
                .expectNextCount(1)
                .verifyComplete();

        var captor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(captor.capture());
        var options = (ChatCompletionsOptions) captor.getValue().getOptions();
        assertThat(options.getMaxTokens()).isNull();
        assertThat(options.getMaxCompletionTokens()).isEqualTo(256);
    }

    @Test
    void generateText_serializesAdministratorCustomScalarFieldWithoutLegacyField() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("Done", "stop", 1, 1));
        var mappings = new run.halo.aifoundation.provider.mapping.EffectiveParameterMappings(Map.of(
                run.halo.aifoundation.provider.mapping.ModelParameter.MAX_OUTPUT_TOKENS,
                new run.halo.aifoundation.provider.mapping.EffectiveParameterMappings.EffectiveMapping(
                        run.halo.aifoundation.extension.ModelParameterMappings.Mode.TEMPLATE,
                        "openai.max-tokens",
                        "output_limit",
                        null,
                        run.halo.aifoundation.provider.mapping.EffectiveParameterMappings.Source.MODEL)));
        var composition = LanguageModelRuntimeComposition.create(
                "openai",
                "custom-model",
                LanguageModelProviderOptions.builder()
                        .chatOptionsFactory(request -> ChatCompletionsOptions.builder()
                                .maxTokens(request.getMaxOutputTokens())
                                .build())
                        .build(),
                new LanguageModelRuntimeSupport());
        var model = new LanguageModelImpl(chatModel, composition, mappings);

        StepVerifier.create(model.generateText(GenerateTextRequest.builder()
                        .prompt("Hello")
                        .maxOutputTokens(256)
                        .build()))
                .expectNextCount(1)
                .verifyComplete();

        var captor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(captor.capture());
        var options = (ChatCompletionsOptions) captor.getValue().getOptions();
        assertThat(options.getMaxTokens()).isNull();
        assertThat(options.getMaxCompletionTokens()).isNull();
        assertThat(options.getExtraBody()).containsEntry("output_limit", 256);
    }

    @Test
    void generateText_mapsDeepSeekDisabledReasoningToThinkingType() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("Done", "stop", 1, 1));
        var mappings = new run.halo.aifoundation.provider.mapping.EffectiveParameterMappings(Map.of(
                run.halo.aifoundation.provider.mapping.ModelParameter.REASONING,
                new run.halo.aifoundation.provider.mapping.EffectiveParameterMappings.EffectiveMapping(
                        run.halo.aifoundation.extension.ModelParameterMappings.Mode.TEMPLATE,
                        "reasoning.deepseek",
                        null,
                        run.halo.aifoundation.provider.mapping.EffectiveParameterMappings.Source.BUILT_IN)));
        var composition = LanguageModelRuntimeComposition.create(
                "deepseek",
                "deepseek-v4-flash",
                new DeepSeekProvider().languageModelProviderOptions(),
                new LanguageModelRuntimeSupport());
        var model = new LanguageModelImpl(chatModel, composition, mappings);

        StepVerifier.create(model.generateText(GenerateTextRequest.builder()
                        .prompt("Answer directly")
                        .reasoning(ReasoningOptions.disabled())
                        .build()))
                .expectNextCount(1)
                .verifyComplete();

        var captor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(captor.capture());
        var options = (ChatCompletionsOptions) captor.getValue().getOptions();
        assertThat(options.getExtraBody()).containsKey("thinking");
        assertThat((Map<String, Object>) options.getExtraBody().get("thinking")).containsEntry("type", "disabled");
    }

    @Test
    @SuppressWarnings("unchecked")
    void generateText_preservesNativeReasoningFieldsWhenApplyingMappedEffort() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("Done", "stop", 1, 1));
        var composition = LanguageModelRuntimeComposition.create(
                "openai",
                "reasoning-model",
                LanguageModelProviderOptions.builder()
                        .chatOptionsFactory(request -> ChatCompletionsOptions.builder()
                                .extraBody(Map.of("reasoning", Map.of("summary", "auto")))
                                .build())
                        .build(),
                new LanguageModelRuntimeSupport());
        var model =
                new LanguageModelImpl(chatModel, composition, builtInReasoningMapping("reasoning.responses-effort"));

        StepVerifier.create(model.generateText(GenerateTextRequest.builder()
                        .prompt("Think")
                        .reasoning(ReasoningOptions.effort(ReasoningOptions.Effort.HIGH))
                        .build()))
                .expectNextCount(1)
                .verifyComplete();

        var captor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(captor.capture());
        var options = (ChatCompletionsOptions) captor.getValue().getOptions();
        assertThat((Map<String, Object>) options.getExtraBody().get("reasoning"))
                .containsEntry("summary", "auto")
                .containsEntry("effort", "high");
    }

    @Test
    void generateText_appliesExplicitReasoningMappingsWithoutModelInspection() {
        var kimi = builtInReasoningOptions(
                "kimi",
                "kimi-k3",
                new KimiProvider().languageModelProviderOptions(),
                "reasoning.kimi",
                ReasoningOptions.enabled());
        assertThat(kimi.options().getExtraBody())
                .containsEntry("reasoning_effort", "max")
                .doesNotContainKey("thinking");
        assertThat(kimi.warnings()).noneMatch(this::isMappedParameterWarning);

        var mimo = builtInReasoningOptions(
                "mimo",
                "mimo-v2.5-pro",
                new MiMoProvider().languageModelProviderOptions(),
                "reasoning.effort",
                ReasoningOptions.effort(ReasoningOptions.Effort.MEDIUM));
        assertThat(mimo.options().getExtraBody()).containsEntry("reasoning_effort", "medium");
        assertThat(mimo.warnings()).noneMatch(this::isMappedParameterWarning);

        var zhipu = builtInReasoningOptions(
                "zhipuai",
                "glm-5.2",
                new ZhiPuProvider().languageModelProviderOptions(),
                "reasoning.thinking-type",
                ReasoningOptions.disabled());
        assertThat(zhipu.options().getExtraBody())
                .containsEntry("thinking", Map.of("type", "disabled"))
                .doesNotContainKey("reasoning_effort");
        assertThat(zhipu.warnings()).noneMatch(this::isMappedParameterWarning);
    }

    @Test
    void generateText_delegatesBuiltInReasoningToOllamaOptions() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("Done", "stop", 1, 1));
        var mappings = builtInReasoningMapping("reasoning.ollama-think");
        var provider = new run.halo.aifoundation.provider.ollama.OllamaProvider();
        var composition = LanguageModelRuntimeComposition.create(
                "ollama", "qwen3", provider.languageModelProviderOptions(), new LanguageModelRuntimeSupport());
        var model = new LanguageModelImpl(chatModel, composition, mappings);

        StepVerifier.create(model.generateText(GenerateTextRequest.builder()
                        .prompt("Think")
                        .reasoning(ReasoningOptions.effort(ReasoningOptions.Effort.MEDIUM))
                        .build()))
                .expectNextCount(1)
                .verifyComplete();

        var captor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(captor.capture());
        var options = (OllamaChatOptions) captor.getValue().getOptions();
        assertThat(options.getThink()).isEqualTo("medium");
    }

    private BuiltInReasoningResult builtInReasoningOptions(
            String providerType,
            String modelId,
            LanguageModelProviderOptions providerOptions,
            String template,
            ReasoningOptions reasoning) {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("Done", "stop", 1, 1));
        var composition = LanguageModelRuntimeComposition.create(
                providerType, modelId, providerOptions, new LanguageModelRuntimeSupport());
        var model = new LanguageModelImpl(chatModel, composition, builtInReasoningMapping(template));
        var warnings = new AtomicReference<List<run.halo.aifoundation.chat.GenerationWarning>>();

        StepVerifier.create(model.generateText(GenerateTextRequest.builder()
                        .prompt("Think")
                        .reasoning(reasoning)
                        .build()))
                .assertNext(result -> warnings.set(result.getWarnings()))
                .verifyComplete();

        var captor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(captor.capture());
        return new BuiltInReasoningResult(
                (ChatCompletionsOptions) captor.getValue().getOptions(), warnings.get());
    }

    private run.halo.aifoundation.provider.mapping.EffectiveParameterMappings builtInReasoningMapping(String template) {
        return new run.halo.aifoundation.provider.mapping.EffectiveParameterMappings(Map.of(
                run.halo.aifoundation.provider.mapping.ModelParameter.REASONING,
                new run.halo.aifoundation.provider.mapping.EffectiveParameterMappings.EffectiveMapping(
                        run.halo.aifoundation.extension.ModelParameterMappings.Mode.TEMPLATE,
                        template,
                        null,
                        run.halo.aifoundation.provider.mapping.EffectiveParameterMappings.Source.BUILT_IN)));
    }

    private boolean isMappedParameterWarning(run.halo.aifoundation.chat.GenerationWarning warning) {
        return "mapped-parameter-unsupported".equals(warning.getCode());
    }

    private record BuiltInReasoningResult(
            ChatCompletionsOptions options, List<run.halo.aifoundation.chat.GenerationWarning> warnings) {}

    @Test
    void generateText_preservesAdministratorOllamaOptionThroughOptionMerge() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("Done", "stop", 1, 1));
        var mappings = new run.halo.aifoundation.provider.mapping.EffectiveParameterMappings(Map.of(
                run.halo.aifoundation.provider.mapping.ModelParameter.MAX_OUTPUT_TOKENS,
                new run.halo.aifoundation.provider.mapping.EffectiveParameterMappings.EffectiveMapping(
                        run.halo.aifoundation.extension.ModelParameterMappings.Mode.TEMPLATE,
                        "ollama.num-predict",
                        "output_limit",
                        null,
                        run.halo.aifoundation.provider.mapping.EffectiveParameterMappings.Source.MODEL)));
        var composition = LanguageModelRuntimeComposition.create(
                "ollama",
                "local-model",
                new run.halo.aifoundation.provider.ollama.OllamaProvider().languageModelProviderOptions(),
                new LanguageModelRuntimeSupport());
        var model = new LanguageModelImpl(chatModel, composition, mappings);

        StepVerifier.create(model.generateText(GenerateTextRequest.builder()
                        .prompt("Hello")
                        .maxOutputTokens(128)
                        .build()))
                .expectNextCount(1)
                .verifyComplete();

        var captor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(captor.capture());
        var options = (OllamaChatOptions) captor.getValue().getOptions();
        assertThat(options.toMap()).containsEntry("output_limit", 128).doesNotContainKey("num_predict");
        assertThat(options.mutate().build().toMap()).containsEntry("output_limit", 128);
    }

    @Test
    void generateText_omitsUnsupportedMappedParameterAndPropagatesWarning() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("Done", "stop", 1, 1));
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.just(chatResponse("Done", "stop", 1, 1)));
        var mappings = new run.halo.aifoundation.provider.mapping.EffectiveParameterMappings(Map.of(
                run.halo.aifoundation.provider.mapping.ModelParameter.TEMPERATURE,
                new run.halo.aifoundation.provider.mapping.EffectiveParameterMappings.EffectiveMapping(
                        run.halo.aifoundation.extension.ModelParameterMappings.Mode.UNSUPPORTED,
                        null,
                        null,
                        run.halo.aifoundation.provider.mapping.EffectiveParameterMappings.Source.MODEL)));
        var composition = LanguageModelRuntimeComposition.create(
                "openai",
                "gpt-4o",
                LanguageModelProviderOptions.builder()
                        .chatOptionsFactory(request -> ChatCompletionsOptions.builder()
                                .temperature(request.getTemperature())
                                .build())
                        .build(),
                new LanguageModelRuntimeSupport());
        var model = new LanguageModelImpl(chatModel, composition, mappings, "language-model", "openai-provider");
        var request =
                GenerateTextRequest.builder().prompt("Hello").temperature(0.7).build();

        StepVerifier.create(model.generateText(request))
                .assertNext(result -> assertMappedTemperatureWarning(result.getWarnings()))
                .verifyComplete();
        StepVerifier.create(model.streamText(request).result())
                .assertNext(result -> assertMappedTemperatureWarning(result.getWarnings()))
                .verifyComplete();

        var captor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(captor.capture());
        assertThat(((ChatCompletionsOptions) captor.getValue().getOptions()).getTemperature())
                .isNull();
    }

    @Test
    void generateText_appliesAdministratorReasoningIntentValueMapping() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("Done", "stop", 1, 1));
        var medium = new run.halo.aifoundation.extension.ModelParameterMappings.ReasoningValueMapping();
        medium.setField("thinking_budget");
        medium.setValueType(run.halo.aifoundation.extension.ModelParameterMappings.ValueType.INTEGER);
        medium.setValue("512");
        var reasoning = new run.halo.aifoundation.extension.ModelParameterMappings.ReasoningMapping();
        reasoning.setMedium(medium);
        var mappings = new run.halo.aifoundation.provider.mapping.EffectiveParameterMappings(Map.of(
                run.halo.aifoundation.provider.mapping.ModelParameter.REASONING,
                new run.halo.aifoundation.provider.mapping.EffectiveParameterMappings.EffectiveMapping(
                        run.halo.aifoundation.extension.ModelParameterMappings.Mode.TEMPLATE,
                        "reasoning.thinking-budget",
                        reasoning,
                        run.halo.aifoundation.provider.mapping.EffectiveParameterMappings.Source.MODEL)));
        var composition = LanguageModelRuntimeComposition.create(
                "openai",
                "reasoning-model",
                LanguageModelProviderOptions.builder()
                        .chatOptionsFactory(
                                request -> ChatCompletionsOptions.builder().build())
                        .build(),
                new LanguageModelRuntimeSupport());
        var model = new LanguageModelImpl(chatModel, composition, mappings, "reasoning-model", "provider-a");

        StepVerifier.create(model.generateText(GenerateTextRequest.builder()
                        .prompt("Think")
                        .reasoning(ReasoningOptions.effort(ReasoningOptions.Effort.MEDIUM))
                        .build()))
                .assertNext(result -> assertThat(result.getWarnings())
                        .noneMatch(warning -> "mapped-parameter-unsupported".equals(warning.getCode())))
                .verifyComplete();

        var captor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(captor.capture());
        var options = (ChatCompletionsOptions) captor.getValue().getOptions();
        assertThat(options.getExtraBody()).containsEntry("thinking_budget", 512);
    }

    @Test
    void generateText_warnsWhenReasoningTemplateCannotExpressIntent() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("Done", "stop", 1, 1));
        var mappings = new run.halo.aifoundation.provider.mapping.EffectiveParameterMappings(Map.of(
                run.halo.aifoundation.provider.mapping.ModelParameter.REASONING,
                new run.halo.aifoundation.provider.mapping.EffectiveParameterMappings.EffectiveMapping(
                        run.halo.aifoundation.extension.ModelParameterMappings.Mode.TEMPLATE,
                        "reasoning.enable-thinking",
                        null,
                        run.halo.aifoundation.provider.mapping.EffectiveParameterMappings.Source.MODEL)));
        var composition = LanguageModelRuntimeComposition.create(
                "openai",
                "reasoning-model",
                LanguageModelProviderOptions.builder()
                        .chatOptionsFactory(
                                request -> ChatCompletionsOptions.builder().build())
                        .build(),
                new LanguageModelRuntimeSupport());
        var model = new LanguageModelImpl(chatModel, composition, mappings, "reasoning-model", "provider-a");

        StepVerifier.create(model.generateText(GenerateTextRequest.builder()
                        .prompt("Think")
                        .reasoning(ReasoningOptions.effort(ReasoningOptions.Effort.HIGH))
                        .build()))
                .assertNext(result -> assertThat(result.getWarnings()).anySatisfy(warning -> {
                    assertThat(warning.getCode()).isEqualTo("mapped-parameter-unsupported");
                    assertThat(warning.getProviderMetadata()).containsEntry("parameter", "REASONING");
                }))
                .verifyComplete();
    }

    private void assertMappedTemperatureWarning(List<run.halo.aifoundation.chat.GenerationWarning> warnings) {
        assertThat(warnings).anySatisfy(warning -> {
            assertThat(warning.getCode()).isEqualTo("mapped-parameter-unsupported");
            assertThat(warning.getProviderMetadata())
                    .containsEntry("parameter", "TEMPERATURE")
                    .containsEntry("modelName", "language-model")
                    .containsEntry("providerName", "openai-provider");
        });
    }

    @Test
    void generateText_rejectsPromptAndMessagesTogether() {
        var model = new LanguageModelImpl(mock(ChatModel.class), "openai");
        var request = GenerateTextRequest.builder()
                .prompt("Hello")
                .messages(List.of(ModelMessage.user("Hi")))
                .build();

        StepVerifier.create(model.generateText(request))
                .expectErrorMessage("exactly one of prompt or messages must be provided")
                .verify();
    }

    @Test
    void generateText_rejectsUnsupportedContentPart() {
        assertThatThrownBy(() -> ModelMessagePart.builder().type("unsupported").build())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("unsupported message part type: unsupported");
    }

    @Test
    void generateText_rejectsReasoningHistoryWhenProviderUnsupported() {
        var model = new LanguageModelImpl(mock(ChatModel.class), "ollama");
        var request = GenerateTextRequest.builder()
                .messages(List.of(ModelMessage.assistant(List.of(ModelMessagePart.reasoning("thinking")))))
                .build();

        StepVerifier.create(model.generateText(request))
                .expectErrorMessage("assistant reasoning history is not supported by the resolved model")
                .verify();
    }

    @Test
    void generateText_modelCapabilityCanEnableReasoningHistory() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("Done", "stop", 3, 5));
        var model = languageModelWithCapabilities(
                chatModel,
                "deepseek",
                LanguageModelProviderOptions.defaults(),
                LanguageCapability.builder().reasoningHistory(true).build());

        StepVerifier.create(model.generateText(GenerateTextRequest.builder()
                        .messages(List.of(
                                ModelMessage.assistant(List.of(ModelMessagePart.reasoning("thinking"))),
                                ModelMessage.user("Continue")))
                        .build()))
                .assertNext(result -> assertThat(result.getText()).isEqualTo("Done"))
                .verifyComplete();

        assertThat(model.capabilities().reasoningHistorySupported()).isTrue();
        var captor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(captor.capture());
        assertThat(captor.getValue().getInstructions().getFirst().getMetadata())
                .containsEntry("reasoningContent", "thinking");
    }

    @Test
    void generateText_modelCapabilityCanDisableProviderReasoningHistory() {
        var chatModel = mock(ChatModel.class);
        var model = languageModelWithCapabilities(
                chatModel,
                "deepseek",
                new DeepSeekProvider().languageModelProviderOptions(),
                LanguageCapability.builder().reasoningHistory(false).build());

        StepVerifier.create(model.generateText(GenerateTextRequest.builder()
                        .messages(List.of(
                                ModelMessage.assistant(List.of(ModelMessagePart.reasoning("thinking"))),
                                ModelMessage.user("Continue")))
                        .build()))
                .expectErrorMessage("assistant reasoning history is not supported by the resolved model")
                .verify();

        assertThat(model.capabilities().reasoningHistorySupported()).isFalse();
        verify(chatModel, times(0)).call(any(Prompt.class));
    }

    @Test
    void generateText_mapsReasoningAndReasoningTokens() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(reasoningResponse("Think first.", "Answer.", "stop", 3, 5, 2));
        var model = new LanguageModelImpl(chatModel, "openai");

        StepVerifier.create(model.generateText(
                        GenerateTextRequest.builder().prompt("Hi").build()))
                .assertNext(result -> {
                    assertThat(result.getText()).isEqualTo("Answer.");
                    assertThat(result.getReasoningText()).isEqualTo("Think first.");
                    assertThat(result.getReasoning()).singleElement().satisfies(reasoning -> {
                        assertThat(reasoning.getText()).isEqualTo("Think first.");
                        assertThat(reasoning.getProviderMetadata()).isEmpty();
                    });
                    assertThat(result.getContent())
                            .extracting("type")
                            .containsExactly(PartType.REASONING, PartType.TEXT);
                    assertThat(result.getUsage().getReasoningTokens()).isEqualTo(2);
                    assertThat(result.getTotalUsage().getReasoningTokens()).isEqualTo(2);
                    assertThat(result.getSteps().get(0).getReasoningText()).isEqualTo("Think first.");
                })
                .verifyComplete();
    }

    @Test
    void generateText_extractsDeepSeekReasoningContent() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(deepSeekReasoningResponse("Think through DeepSeek.", "Answer.", "stop"));
        var model = new LanguageModelImpl(chatModel, "deepseek", new DeepSeekProvider().languageModelProviderOptions());

        StepVerifier.create(model.generateText(
                        GenerateTextRequest.builder().prompt("Hi").build()))
                .assertNext(result -> {
                    assertThat(result.getText()).isEqualTo("Answer.");
                    assertThat(result.getReasoningText()).isEqualTo("Think through DeepSeek.");
                    assertThat(result.getContent())
                            .extracting("type")
                            .containsExactly(PartType.REASONING, PartType.TEXT);
                })
                .verifyComplete();
    }

    @Test
    void generateText_omitsReasoningFromResponseMessagesWhenProviderUnsupported() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(
                        reasoningToolCallResponse("call_1", "weather", "{\"location\":\"SF\"}", "Think first.", 3, 5));
        var model = new LanguageModelImpl(chatModel, "mimo");

        var request = GenerateTextRequest.builder()
                .prompt("Weather in SF?")
                .tools(List.of(ToolDefinition.builder().name("weather").build()))
                .stopWhen(StopCondition.stepCountIs(2))
                .build();

        StepVerifier.create(model.generateText(request))
                .assertNext(result -> {
                    assertThat(result.getReasoningText()).isEqualTo("Think first.");
                    assertThat(result.getContent())
                            .extracting("type")
                            .containsExactly(PartType.REASONING, PartType.TOOL_CALL);
                    assertThat(result.getResponseMessages())
                            .singleElement()
                            .satisfies(message -> assertThat(message.getContent())
                                    .extracting(ModelMessagePart::getType)
                                    .containsExactly(PartType.TOOL_CALL));
                })
                .verifyComplete();
    }

    @Test
    void generateText_extractsTaggedReasoningFromNonStreamingText() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(chatResponse("<think>Think first.</think>Answer.", "stop", 3, 5));
        var model = new LanguageModelImpl(chatModel, "openai");

        StepVerifier.create(model.generateText(
                        GenerateTextRequest.builder().prompt("Hi").build()))
                .assertNext(result -> {
                    assertThat(result.getText()).isEqualTo("Answer.");
                    assertThat(result.getReasoningText()).isEqualTo("Think first.");
                    assertThat(result.getReasoning())
                            .singleElement()
                            .satisfies(
                                    reasoning -> assertThat(reasoning.getText()).isEqualTo("Think first."));
                    assertThat(result.getContent())
                            .extracting("type")
                            .containsExactly(PartType.REASONING, PartType.TEXT);
                })
                .verifyComplete();
    }

    @Test
    void generateText_keepsUnbalancedReasoningTagAsAnswerText() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("<think>still open Answer.", "stop", 3, 5));
        var model = new LanguageModelImpl(chatModel, "openai");

        StepVerifier.create(model.generateText(
                        GenerateTextRequest.builder().prompt("Hi").build()))
                .assertNext(result -> {
                    assertThat(result.getText()).isEqualTo("<think>still open Answer.");
                    assertThat(result.getReasoningText()).isNull();
                    assertThat(result.getReasoning()).isEmpty();
                })
                .verifyComplete();
    }

    @Test
    void generateText_prefersMetadataReasoningAndStripsTaggedText() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(assistantResponse(
                        "<think>tagged reasoning</think>Answer.",
                        Map.of("reasoningContent", "metadata reasoning"),
                        "stop",
                        3,
                        5));
        var model = new LanguageModelImpl(chatModel, "openai");

        StepVerifier.create(model.generateText(
                        GenerateTextRequest.builder().prompt("Hi").build()))
                .assertNext(result -> {
                    assertThat(result.getText()).isEqualTo("Answer.");
                    assertThat(result.getReasoningText()).isEqualTo("metadata reasoning");
                })
                .verifyComplete();
    }

    @Test
    void generateText_warnsForUnsupportedExplicitReasoning() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("Done", "stop", 1, 1));
        var model = new LanguageModelImpl(chatModel, "ollama");
        var request = GenerateTextRequest.builder()
                .prompt("Fast")
                .reasoning(ReasoningOptions.disabled())
                .build();

        StepVerifier.create(model.generateText(request))
                .assertNext(result -> assertThat(result.getWarnings()).anyMatch(this::isMappedParameterWarning))
                .verifyComplete();
    }

    @Test
    void generateText_ignoresUnmappedDisabledReasoningWithReasoningHistory() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("Done", "stop", 1, 1));
        var model = new LanguageModelImpl(
                chatModel,
                "thinking-provider",
                LanguageModelProviderOptions.builder()
                        .reasoningHistorySupported(true)
                        .streamToolCallsForReasoning(true)
                        .requestHeadersSupported(true)
                        .seedSupported(true)
                        .reasoningControlOptions(ReasoningControlOptions.unsupported())
                        .build());
        var request = GenerateTextRequest.builder()
                .messages(List.of(
                        ModelMessage.assistant(List.of(ModelMessagePart.reasoning("thinking"))),
                        ModelMessage.user("Continue")))
                .reasoning(ReasoningOptions.disabled())
                .build();

        StepVerifier.create(model.generateText(request))
                .assertNext(result -> assertThat(result.getWarnings()).anyMatch(this::isMappedParameterWarning))
                .verifyComplete();
    }

    @Test
    void generateText_warnsWhenReasoningReturnsAfterDisabledRequest() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(reasoningResponse("Still thinking.", "Answer.", "stop", 3, 5, 2));
        var model = new LanguageModelImpl(
                chatModel,
                "thinking-provider",
                LanguageModelProviderOptions.builder()
                        .reasoningHistorySupported(true)
                        .streamToolCallsForReasoning(true)
                        .requestHeadersSupported(true)
                        .seedSupported(true)
                        .reasoningControlOptions(ReasoningControlOptions.unsupported())
                        .build());

        StepVerifier.create(model.generateText(GenerateTextRequest.builder()
                        .prompt("Fast")
                        .reasoning(ReasoningOptions.disabled())
                        .build()))
                .assertNext(result -> {
                    assertThat(result.getReasoningText()).isEqualTo("Still thinking.");
                    assertThat(result.getWarnings()).extracting("code").contains("reasoning-returned-while-disabled");
                })
                .verifyComplete();
    }

    @Test
    void generateText_missingOrFailedRepairPreservesValidationToolError() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(
                        toolCallResponse("call_1", "weather", "{\"city\":\"SF\"}", 2, 3),
                        chatResponse("Recovered without repair.", "stop", 4, 5),
                        toolCallResponse("call_2", "weather", "{\"city\":\"NYC\"}", 2, 3),
                        chatResponse("Recovered after failed repair.", "stop", 4, 5));
        var model = new LanguageModelImpl(chatModel, "openai");

        var requestWithoutRepair = GenerateTextRequest.builder()
                .prompt("Weather")
                .tools(List.of(repairableWeatherTool(context -> Mono.just(Map.of()))))
                .stopWhen(StopCondition.stepCountIs(2))
                .build();
        StepVerifier.create(model.generateText(requestWithoutRepair))
                .assertNext(result -> {
                    assertThat(result.getToolErrors())
                            .singleElement()
                            .satisfies(error -> assertThat(error.getErrorText()).contains("location"));
                    assertThat(result.getWarnings()).extracting("code").doesNotContain("tool-call-repair-failed");
                })
                .verifyComplete();

        var requestWithFailedRepair = GenerateTextRequest.builder()
                .prompt("Weather")
                .tools(List.of(repairableWeatherTool(context -> Mono.just(Map.of()))))
                .toolCallRepair(context -> Mono.just(ToolCallRepairResult.unrepaired()))
                .stopWhen(StopCondition.stepCountIs(2))
                .build();
        StepVerifier.create(model.generateText(requestWithFailedRepair))
                .assertNext(result -> {
                    assertThat(result.getToolErrors())
                            .singleElement()
                            .satisfies(error -> assertThat(error.getErrorText()).contains("location"));
                    assertThat(result.getWarnings()).extracting("code").contains("tool-call-repair-failed");
                })
                .verifyComplete();
    }

    @Test
    void generateText_doesNotRepairUnknownToolOrOutputSchemaFailure() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(
                        toolCallResponse("call_1", "unknown", "{}", 2, 3),
                        chatResponse("Recovered from the unknown tool.", "stop", 4, 5),
                        toolCallResponse("call_2", "weather", "{\"location\":\"SF\"}", 2, 3),
                        chatResponse("Recovered from the invalid output.", "stop", 4, 5));
        var model = new LanguageModelImpl(chatModel, "openai");
        var repairCalls = new AtomicInteger();

        var unknownRequest = GenerateTextRequest.builder()
                .prompt("Use tool")
                .tools(List.of(repairableWeatherTool(context -> Mono.just(Map.of()))))
                .toolCallRepair(context -> {
                    repairCalls.incrementAndGet();
                    return Mono.just(ToolCallRepairResult.unrepaired());
                })
                .stopWhen(StopCondition.stepCountIs(2))
                .build();
        StepVerifier.create(model.generateText(unknownRequest))
                .assertNext(result -> assertThat(result.getToolErrors())
                        .singleElement()
                        .satisfies(error -> assertThat(error.getErrorText()).contains("Unknown tool")))
                .verifyComplete();

        var outputFailureRequest = GenerateTextRequest.builder()
                .prompt("Use tool")
                .tools(List.of(ToolDefinition.builder()
                        .name("weather")
                        .inputSchema(weatherInputSchema())
                        .outputSchema(Map.of(
                                "type", "object",
                                "properties", Map.of("temperature", Map.of("type", "integer")),
                                "required", List.of("temperature")))
                        .executor(context -> Mono.just(Map.of("temperature", "hot")))
                        .build()))
                .toolCallRepair(context -> {
                    repairCalls.incrementAndGet();
                    return Mono.just(ToolCallRepairResult.unrepaired());
                })
                .stopWhen(StopCondition.stepCountIs(2))
                .build();
        StepVerifier.create(model.generateText(outputFailureRequest))
                .assertNext(result -> assertThat(result.getToolErrors())
                        .singleElement()
                        .satisfies(error -> assertThat(error.getErrorText()).contains("temperature")))
                .verifyComplete();

        assertThat(repairCalls).hasValue(0);
    }

    @Test
    void generateText_turnsDeniedApprovalIntoToolErrorWithoutExecuting() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("I will not remove it.", "stop", 4, 5));
        var model = new LanguageModelImpl(chatModel, "openai");
        var executions = new AtomicInteger();

        var request = GenerateTextRequest.builder()
                .messages(approvalMessages(false, "Too destructive"))
                .tools(List.of(ToolDefinition.builder()
                        .name("run")
                        .needsApproval(true)
                        .executor(context -> {
                            executions.incrementAndGet();
                            return Mono.just(Map.of("ok", true));
                        })
                        .build()))
                .build();

        StepVerifier.create(model.generateText(request))
                .assertNext(result -> {
                    assertThat(result.getToolResults()).isEmpty();
                    assertThat(result.getToolErrors())
                            .singleElement()
                            .satisfies(error -> assertThat(error.getErrorText())
                                    .isEqualTo("Tool execution denied: Too destructive"));
                    assertThat(result.getResponseMessages())
                            .extracting(ModelMessage::getRole)
                            .containsExactly(ModelMessageRole.TOOL, ModelMessageRole.ASSISTANT);
                    assertThat(result.getResponseMessages().get(0).getContent().getFirst())
                            .satisfies(part -> {
                                assertThat(part.getType()).isEqualTo(PartType.TOOL_ERROR);
                                assertThat(part.getErrorText()).isEqualTo("Tool execution denied: Too destructive");
                            });
                })
                .verifyComplete();

        assertThat(executions).hasValue(0);
        verify(chatModel).call(any(Prompt.class));
    }

    @Test
    void generateText_doesNotRequestApprovalWhenToolInputIsInvalid() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(toolCallResponse("call_1", "weather", "{\"location\":12}", 2, 3));
        var model = new LanguageModelImpl(chatModel, "openai");

        var request = GenerateTextRequest.builder()
                .prompt("Weather")
                .tools(List.of(ToolDefinition.builder()
                        .name("weather")
                        .inputSchema(Map.of(
                                "type",
                                "object",
                                "properties",
                                Map.of("location", Map.of("type", "string")),
                                "required",
                                List.of("location")))
                        .needsApproval(true)
                        .executor(context -> Mono.just(Map.of()))
                        .build()))
                .stopWhen(StopCondition.stepCountIs(2))
                .build();

        StepVerifier.create(model.generateText(request))
                .assertNext(result -> {
                    assertThat(result.getToolApprovalRequests()).isEmpty();
                    assertThat(result.getToolErrors()).isNotEmpty();
                })
                .verifyComplete();
    }

    @Test
    void generateText_rejectsUnknownApprovalResponseBeforeProviderCall() {
        var chatModel = mock(ChatModel.class);
        var model = new LanguageModelImpl(chatModel, "openai");
        var request = GenerateTextRequest.builder()
                .messages(List.of(
                        ModelMessage.user("Run"),
                        ModelMessage.tool(List.of(ModelMessagePart.toolApprovalResponse(ToolApprovalResponse.builder()
                                .approvalId("missing")
                                .approved(true)
                                .build())))))
                .tools(List.of(ToolDefinition.builder().name("run").build()))
                .build();

        StepVerifier.create(model.generateText(request))
                .expectErrorMessage("tool approval response references unknown approval: missing")
                .verify();

        verify(chatModel, times(0)).call(any(Prompt.class));
    }

    @Test
    void generateText_doesNotReplayConsumedApprovalResponse() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("Already done", "stop", 4, 5));
        var model = new LanguageModelImpl(chatModel, "openai");
        var executions = new AtomicInteger();
        var messages = new ArrayList<>(approvalMessages(true, "done"));
        messages.add(
                ModelMessage.tool(List.of(ModelMessagePart.toolResult(run.halo.aifoundation.tool.ToolResult.builder()
                        .toolCallId("call_1")
                        .toolName("run")
                        .result(Map.of("ok", true))
                        .build()))));

        var request = GenerateTextRequest.builder()
                .messages(messages)
                .tools(List.of(ToolDefinition.builder()
                        .name("run")
                        .executor(context -> {
                            executions.incrementAndGet();
                            return Mono.just(Map.of("ok", true));
                        })
                        .build()))
                .build();

        StepVerifier.create(model.generateText(request))
                .assertNext(result -> assertThat(result.getResponseMessages())
                        .singleElement()
                        .satisfies(message -> {
                            assertThat(message.getRole()).isEqualTo(ModelMessageRole.ASSISTANT);
                            assertThat(message.getContent().getFirst().getText())
                                    .isEqualTo("Already done");
                        }))
                .verifyComplete();

        assertThat(executions).hasValue(0);
        verify(chatModel).call(any(Prompt.class));
    }

    @Test
    void generateText_doesNotReplayApprovalResponseCompletedByAssistantContinuation() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("Next answer", "stop", 4, 5));
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.just(chatResponse("Next answer", "stop", 4, 5)));
        var model = new LanguageModelImpl(chatModel, "deepseek", new DeepSeekProvider().languageModelProviderOptions());
        var executions = new AtomicInteger();
        var messages = new ArrayList<>(approvalMessages(true, "done"));
        messages.add(ModelMessage.assistant("Tool was already executed."));
        messages.add(ModelMessage.user("Continue with another question"));

        var request = GenerateTextRequest.builder()
                .messages(messages)
                .tools(List.of(ToolDefinition.builder()
                        .name("run")
                        .executor(context -> {
                            executions.incrementAndGet();
                            return Mono.just(Map.of("ok", true));
                        })
                        .build()))
                .build();

        StepVerifier.create(model.generateText(request))
                .assertNext(result -> assertThat(result.getText()).isEqualTo("Next answer"))
                .verifyComplete();

        assertThat(executions).hasValue(0);
        var captor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).stream(captor.capture());
        assertThat(captor.getValue().getInstructions())
                .extracting(message -> message.getMessageType().getValue())
                .containsExactly("user", "assistant", "user");
        assertThat(captor.getValue().getInstructions().stream()
                        .filter(AssistantMessage.class::isInstance)
                        .map(AssistantMessage.class::cast)
                        .flatMap(message -> message.getToolCalls().stream()))
                .isEmpty();
    }

    @Test
    void generateText_preservesReasoningWhenContinuingAfterToolCall() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(
                        Flux.just(reasoningToolCallResponse(
                                "call_1", "weather", "{\"location\":\"SF\"}", "Need weather data.", 2, 3)),
                        Flux.just(chatResponse("It is 22C.", "stop", 4, 5)));
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("It is 22C.", "stop", 4, 5));
        var model = new LanguageModelImpl(chatModel, "deepseek", reasoningToolProviderOptions());

        var request = GenerateTextRequest.builder()
                .prompt("Weather in SF?")
                .tools(List.of(ToolDefinition.builder()
                        .name("weather")
                        .executor(context -> reactor.core.publisher.Mono.just(Map.of("temperature", 22)))
                        .build()))
                .stopWhen(StopCondition.stepCountIs(2))
                .build();

        StepVerifier.create(model.generateText(request))
                .assertNext(result -> {
                    assertThat(result.getSteps()).hasSize(2);
                    assertThat(result.getSteps().get(0).getReasoningText()).isEqualTo("Need weather data.");
                })
                .verifyComplete();

        var captor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel, times(2)).stream(captor.capture());
        assertThat(captor.getAllValues().get(1).getInstructions())
                .filteredOn(
                        message -> "assistant".equals(message.getMessageType().getValue()))
                .singleElement()
                .satisfies(message ->
                        assertThat(message.getMetadata()).containsEntry("reasoningContent", "Need weather data."));
    }

    @Test
    void generateText_deepSeekToolRequestsDoNotDisableThinkingModeByDefault() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(Flux.just(toolCallResponse("call_1", "weather", "{\"location\":\"SF\"}", 2, 3)));
        var model = new LanguageModelImpl(chatModel, "deepseek", reasoningToolProviderOptions());

        var request = GenerateTextRequest.builder()
                .prompt("Weather in SF?")
                .tools(List.of(ToolDefinition.builder()
                        .name("weather")
                        .executor(context -> reactor.core.publisher.Mono.just(Map.of("temperature", 22)))
                        .build()))
                .stopWhen(StopCondition.stepCountIs(1))
                .build();

        StepVerifier.create(model.generateText(request)).expectNextCount(1).verifyComplete();

        var captor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).stream(captor.capture());
        assertThat(captor.getValue().getOptions()).isInstanceOf(ChatCompletionsOptions.class);
        var options = (ChatCompletionsOptions) captor.getValue().getOptions();
        assertThat(options.getExtraBody()).isNullOrEmpty();
    }

    @Test
    void generateText_defaultMaxStepsDoesNotExecuteTool() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(toolCallResponse("call_1", "weather", "{\"location\":\"SF\"}", 2, 3));
        var model = new LanguageModelImpl(chatModel, "openai");

        var request = GenerateTextRequest.builder()
                .prompt("Weather in SF?")
                .tools(List.of(ToolDefinition.builder()
                        .name("weather")
                        .executor(context -> reactor.core.publisher.Mono.just(Map.of("temperature", 22)))
                        .build()))
                .build();

        StepVerifier.create(model.generateText(request))
                .assertNext(result -> {
                    assertThat(result.getSteps()).hasSize(1);
                    assertThat(result.getSteps().get(0).getToolResults()).isEmpty();
                    assertThat(result.getWarnings()).extracting("code").contains("stop-condition-reached");
                })
                .verifyComplete();

        verify(chatModel).call(any(Prompt.class));
    }

    @Test
    void generateText_stopWhenControlsToolLoopWithoutMaxSteps() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(
                        toolCallResponse("call_1", "weather", "{\"location\":\"SF\"}", 2, 3),
                        chatResponse("It is 22C.", "stop", 4, 5));
        var model = new LanguageModelImpl(chatModel, "openai");

        var request = GenerateTextRequest.builder()
                .prompt("Weather in SF?")
                .tools(List.of(ToolDefinition.builder()
                        .name("weather")
                        .executor(context -> reactor.core.publisher.Mono.just(Map.of("temperature", 22)))
                        .build()))
                .stopWhen(StopCondition.stepCountIs(2))
                .build();

        StepVerifier.create(model.generateText(request))
                .assertNext(result -> {
                    assertThat(result.getSteps()).hasSize(2);
                    assertThat(result.getText()).isEqualTo("It is 22C.");
                    assertThat(result.getToolResults()).hasSize(1);
                    assertThat(result.getResponseMessages())
                            .extracting(ModelMessage::getRole)
                            .containsExactly(
                                    ModelMessageRole.ASSISTANT, ModelMessageRole.TOOL, ModelMessageRole.ASSISTANT);
                    assertThat(result.getResponseMessages().get(0).getContent())
                            .extracting(ModelMessagePart::getType)
                            .containsExactly(PartType.TOOL_CALL);
                    assertThat(result.getResponseMessages()
                                    .get(1)
                                    .getContent()
                                    .getFirst()
                                    .getType())
                            .isEqualTo(PartType.TOOL_RESULT);
                    assertThat(result.getResponseMessages()
                                    .get(2)
                                    .getContent()
                                    .getFirst()
                                    .getText())
                            .isEqualTo("It is 22C.");
                })
                .verifyComplete();

        verify(chatModel, times(2)).call(any(Prompt.class));
    }

    @Test
    void generateText_prepareStepLimitsActiveTools() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(toolCallResponse("call_1", "weather", "{\"location\":\"SF\"}", 2, 3));
        var model = new LanguageModelImpl(chatModel, "openai");

        var request = GenerateTextRequest.builder()
                .prompt("Weather in SF?")
                .tools(List.of(
                        ToolDefinition.builder()
                                .name("weather")
                                .executor(context -> reactor.core.publisher.Mono.just(Map.of()))
                                .build(),
                        ToolDefinition.builder()
                                .name("search")
                                .executor(context -> reactor.core.publisher.Mono.just(Map.of()))
                                .build()))
                .prepareStep(context ->
                        PreparedStep.builder().activeTools(List.of("search")).build())
                .stopWhen(StopCondition.stepCountIs(2))
                .build();

        StepVerifier.create(model.generateText(request))
                .assertNext(result -> assertThat(result.getSteps().get(0).getToolErrors())
                        .singleElement()
                        .satisfies(error -> assertThat(error.getErrorText()).contains("Unknown tool")))
                .verifyComplete();
    }

    @Test
    void generateText_rejectsUnknownPreparedActiveTool() {
        var model = new LanguageModelImpl(mock(ChatModel.class), "openai");
        var request = GenerateTextRequest.builder()
                .prompt("Use tool")
                .tools(List.of(ToolDefinition.builder().name("weather").build()))
                .prepareStep(context ->
                        PreparedStep.builder().activeTools(List.of("missing")).build())
                .stopWhen(StopCondition.stepCountIs(2))
                .build();

        StepVerifier.create(model.generateText(request))
                .expectErrorMessage("prepareStep activeTools references unknown tool: missing")
                .verify();
    }

    @Test
    void generateText_recordsToolErrorForUnknownTool() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(toolCallResponse("call_1", "unknown", "{}", 2, 3));
        var model = new LanguageModelImpl(chatModel, "openai");

        var request = GenerateTextRequest.builder()
                .prompt("Use tool")
                .tools(List.of(ToolDefinition.builder()
                        .name("weather")
                        .executor(context -> reactor.core.publisher.Mono.just(Map.of()))
                        .build()))
                .stopWhen(StopCondition.stepCountIs(2))
                .build();

        StepVerifier.create(model.generateText(request))
                .assertNext(result -> assertThat(result.getSteps().get(0).getToolErrors())
                        .singleElement()
                        .satisfies(error -> assertThat(error.getErrorText()).contains("Unknown tool")))
                .verifyComplete();
    }

    @Test
    void generateText_continuesFromExternalToolError() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("I could not get the weather.", "stop", 4, 5));
        var model = new LanguageModelImpl(chatModel, "openai");

        var request = GenerateTextRequest.builder()
                .messages(List.of(
                        ModelMessage.user("Weather in SF?"),
                        externalToolCallMessage("call_1", "weather", Map.of("location", "SF")),
                        ModelMessage.tool(List.of(ModelMessagePart.toolError(ToolError.builder()
                                .toolCallId("call_1")
                                .toolName("weather")
                                .errorText("weather service unavailable")
                                .build())))))
                .tools(List.of(ToolDefinition.builder().name("weather").build()))
                .stopWhen(StopCondition.stepCountIs(2))
                .build();

        StepVerifier.create(model.generateText(request))
                .assertNext(result -> {
                    assertThat(result.getText()).isEqualTo("I could not get the weather.");
                    assertThat(result.getResponseMessages())
                            .extracting(ModelMessage::getRole)
                            .containsExactly(ModelMessageRole.ASSISTANT);
                })
                .verifyComplete();

        verify(chatModel).call(any(Prompt.class));
    }

    @Test
    void generateText_rejectsExternalToolResultWithoutPriorToolCall() {
        var model = new LanguageModelImpl(mock(ChatModel.class), "openai");

        var request = GenerateTextRequest.builder()
                .messages(List.of(
                        ModelMessage.user("Weather in SF?"),
                        ModelMessage.tool(List.of(ModelMessagePart.toolResult(ToolResult.builder()
                                .toolCallId("call_1")
                                .toolName("weather")
                                .result(Map.of("temperature", 22))
                                .build())))))
                .tools(List.of(ToolDefinition.builder().name("weather").build()))
                .build();

        StepVerifier.create(model.generateText(request))
                .expectErrorMessage("tool response references unknown tool call: call_1")
                .verify();
    }

    @Test
    void generateText_rejectsExternalToolErrorWithMismatchedToolName() {
        var model = new LanguageModelImpl(mock(ChatModel.class), "openai");

        var request = GenerateTextRequest.builder()
                .messages(List.of(
                        ModelMessage.user("Weather in SF?"),
                        externalToolCallMessage("call_1", "weather", Map.of("location", "SF")),
                        ModelMessage.tool(List.of(ModelMessagePart.toolError(ToolError.builder()
                                .toolCallId("call_1")
                                .toolName("search")
                                .errorText("failed")
                                .build())))))
                .tools(List.of(ToolDefinition.builder().name("weather").build()))
                .build();

        StepVerifier.create(model.generateText(request))
                .expectErrorMessage(
                        "tool response toolName mismatch for tool call call_1: expected weather but got search")
                .verify();
    }

    @Test
    void generateText_recordsToolErrorWhenExecutorFails() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(
                        toolCallResponse("call_1", "weather", "{}", 2, 3), chatResponse("Recovered.", "stop", 4, 5));
        var model = new LanguageModelImpl(chatModel, "openai");

        var request = GenerateTextRequest.builder()
                .prompt("Use tool")
                .tools(List.of(ToolDefinition.builder()
                        .name("weather")
                        .executor(
                                context -> reactor.core.publisher.Mono.error(new IllegalStateException("tool failed")))
                        .build()))
                .stopWhen(StopCondition.stepCountIs(2))
                .build();

        StepVerifier.create(model.generateText(request))
                .assertNext(result -> {
                    assertThat(result.getSteps().get(0).getToolErrors())
                            .singleElement()
                            .satisfies(error -> assertThat(error.getErrorText()).isEqualTo("tool failed"));
                    assertThat(result.getResponseMessages())
                            .extracting(ModelMessage::getRole)
                            .containsExactly(
                                    ModelMessageRole.ASSISTANT, ModelMessageRole.TOOL, ModelMessageRole.ASSISTANT);
                    assertThat(result.getResponseMessages().get(1).getContent().getFirst())
                            .satisfies(part -> {
                                assertThat(part.getType()).isEqualTo(PartType.TOOL_ERROR);
                                assertThat(part.getErrorText()).isEqualTo("tool failed");
                            });
                })
                .verifyComplete();
    }

    @Test
    void generateText_rejectsInvalidToolOptions() {
        var model = new LanguageModelImpl(mock(ChatModel.class), "openai");
        var request = GenerateTextRequest.builder()
                .prompt("Hello")
                .tools(List.of(ToolDefinition.builder().name("bad name").build()))
                .build();

        StepVerifier.create(model.generateText(request))
                .expectErrorMessage("tool name must contain only letters, numbers, '_' or '-'")
                .verify();
    }

    @Test
    void generateText_rejectsToolRequestsWhenProviderDoesNotSupportTools() {
        var model = new LanguageModelImpl(mock(ChatModel.class), "simple") {
            @Override
            protected boolean supportsToolCalling() {
                return false;
            }
        };
        var request = GenerateTextRequest.builder()
                .prompt("Hello")
                .tools(List.of(ToolDefinition.builder().name("weather").build()))
                .build();

        StepVerifier.create(model.generateText(request))
                .expectErrorMessage("Tool calling is not supported by provider type: simple")
                .verify();
    }

    @Test
    void streamText_emitsHaloTextStreamParts() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(Flux.just(
                        chatResponse("Hel", null, null, null),
                        chatResponse("lo", null, null, null),
                        chatResponse("", "stop", 2, 4)));
        var model = new LanguageModelImpl(chatModel, "openai");

        StepVerifier.create(model.streamText(
                                GenerateTextRequest.builder().prompt("Hi").build())
                        .fullStream())
                .assertNext(part -> assertThat(part.getType()).isEqualTo(PartType.START))
                .assertNext(part -> {
                    assertThat(part.getType()).isEqualTo(PartType.START_STEP);
                    assertThat(part.getStepIndex()).isZero();
                })
                .assertNext(part -> assertThat(part.getType()).isEqualTo(PartType.TEXT_START))
                .assertNext(part -> {
                    assertThat(part.getType()).isEqualTo(PartType.TEXT_DELTA);
                    assertThat(part.getDelta()).isEqualTo("Hel");
                })
                .assertNext(part -> {
                    assertThat(part.getType()).isEqualTo(PartType.TEXT_DELTA);
                    assertThat(part.getDelta()).isEqualTo("lo");
                })
                .assertNext(part -> assertThat(part.getType()).isEqualTo(PartType.TEXT_END))
                .assertNext(part -> {
                    assertThat(part.getType()).isEqualTo(PartType.FINISH_STEP);
                    assertThat(part.getStepIndex()).isZero();
                    assertThat(part.getFinishReason()).isEqualTo(FinishReason.STOP);
                    assertThat(part.getUsage().getInputTokens()).isEqualTo(2);
                    assertThat(part.getUsage().getOutputTokens()).isEqualTo(4);
                })
                .assertNext(part -> {
                    assertThat(part.getType()).isEqualTo(PartType.FINISH);
                    assertThat(part.getFinishReason()).isEqualTo(FinishReason.STOP);
                    assertThat(part.getUsage().getInputTokens()).isEqualTo(2);
                    assertThat(part.getUsage().getOutputTokens()).isEqualTo(4);
                })
                .verifyComplete();
    }

    @Test
    void streamText_preservesWhitespaceOnlyTextDeltas() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(Flux.just(
                        chatResponse("Hello", null, null, null),
                        chatResponse("\n\n", null, null, null),
                        chatResponse("World", "stop", 2, 4)));
        var model = new LanguageModelImpl(chatModel, "openai");

        var result = model.streamText(GenerateTextRequest.builder().prompt("Hi").build());

        StepVerifier.create(result.textStream())
                .expectNext("Hello", "\n\n", "World")
                .verifyComplete();
        StepVerifier.create(result.fullStream()
                        .filter(part -> PartType.TEXT_DELTA.equals(part.getType()))
                        .map(TextStreamPart::getDelta)
                        .collectList())
                .assertNext(deltas -> assertThat(deltas).containsExactly("Hello", "\n\n", "World"))
                .verifyComplete();
        StepVerifier.create(result.result())
                .assertNext(finalResult -> {
                    assertThat(finalResult.getText()).isEqualTo("Hello\n\nWorld");
                    assertThat(finalResult.getResponseMessages())
                            .singleElement()
                            .satisfies(message -> assertThat(
                                            message.getContent().getFirst().getText())
                                    .isEqualTo("Hello\n\nWorld"));
                })
                .verifyComplete();
    }

    @Test
    void streamText_ignoresNullAssistantMetadataValues() {
        var chatModel = mock(ChatModel.class);
        var properties = new LinkedHashMap<String, Object>();
        properties.put("id", "resp_1");
        properties.put("finishReason", null);
        properties.put("reasoningContent", "thinking");
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(Flux.just(
                        assistantResponse("", properties, null, null, null), chatResponse("Done", "stop", 2, 4)));
        var model = new LanguageModelImpl(chatModel, "mimo");

        StepVerifier.create(model.streamText(
                                GenerateTextRequest.builder().prompt("Hi").build())
                        .fullStream())
                .expectNextMatches(part -> PartType.START.equals(part.getType()))
                .expectNextMatches(part -> PartType.START_STEP.equals(part.getType()))
                .expectNextMatches(part -> PartType.REASONING_START.equals(part.getType()))
                .assertNext(part -> {
                    assertThat(part.getType()).isEqualTo(PartType.REASONING_DELTA);
                    assertThat(part.getDelta()).isEqualTo("thinking");
                })
                .expectNextMatches(part -> PartType.REASONING_END.equals(part.getType()))
                .expectNextMatches(part -> PartType.TEXT_START.equals(part.getType()))
                .assertNext(part -> {
                    assertThat(part.getType()).isEqualTo(PartType.TEXT_DELTA);
                    assertThat(part.getDelta()).isEqualTo("Done");
                })
                .thenConsumeWhile(part -> !PartType.FINISH.equals(part.getType()))
                .assertNext(part -> assertThat(part.getFinishReason()).isEqualTo(FinishReason.STOP))
                .verifyComplete();
    }

    @Test
    void streamText_resultViewsShareSingleExecution() {
        var calls = new AtomicInteger();
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenAnswer(invocation -> Flux.defer(() -> {
                    calls.incrementAndGet();
                    return Flux.just(chatResponse("Hel", null, null, null), chatResponse("lo", "stop", 2, 4));
                }));
        var model = new LanguageModelImpl(chatModel, "openai");

        var result = model.streamText(GenerateTextRequest.builder().prompt("Hi").build());

        StepVerifier.create(result.textStream()).expectNext("Hel", "lo").verifyComplete();
        StepVerifier.create(result.result())
                .assertNext(finalResult -> assertThat(finalResult.getText()).isEqualTo("Hello"))
                .verifyComplete();
        StepVerifier.create(result.fullStream().filter(part -> PartType.FINISH.equals(part.getType())))
                .expectNextCount(1)
                .verifyComplete();

        assertThat(calls).hasValue(1);
    }

    @Test
    void streamText_exposesConvenienceResultProjections() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.just(chatResponse("Hello", "stop", 2, 4)));
        var model = new LanguageModelImpl(chatModel, "openai");

        var result = model.streamText(GenerateTextRequest.builder().prompt("Hi").build());

        StepVerifier.create(result.text()).expectNext("Hello").verifyComplete();
        StepVerifier.create(result.finishReason()).expectNext(FinishReason.STOP).verifyComplete();
        StepVerifier.create(result.totalUsage())
                .assertNext(usage -> assertThat(usage.getTotalTokens()).isEqualTo(6))
                .verifyComplete();
        StepVerifier.create(result.steps())
                .assertNext(steps -> assertThat(steps).hasSize(1))
                .verifyComplete();

        verify(chatModel).stream(any(Prompt.class));
    }

    @Test
    void streamText_mapsSourceAndFileMetadataParts() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(Flux.just(chatResponse(
                        "See source",
                        "stop",
                        2,
                        4,
                        Map.of(
                                "sources",
                                        List.of(Map.of(
                                                "id", "src_1", "url", "https://example.com", "title", "Example")),
                                "files",
                                        List.of(Map.of(
                                                "id",
                                                "file_1",
                                                "filename",
                                                "answer.txt",
                                                "mediaType",
                                                "text/plain",
                                                "data",
                                                "SGVsbG8="))))));
        var model = new LanguageModelImpl(chatModel, "openai");

        var result = model.streamText(GenerateTextRequest.builder().prompt("Hi").build());

        StepVerifier.create(result.fullStream()
                        .filter(part -> PartType.SOURCE.equals(part.getType()) || PartType.FILE.equals(part.getType())))
                .assertNext(part -> {
                    assertThat(part.getType()).isEqualTo(PartType.SOURCE);
                    assertThat(part.getUrl()).isEqualTo("https://example.com");
                    assertThat(part.getTitle()).isEqualTo("Example");
                })
                .assertNext(part -> {
                    assertThat(part.getType()).isEqualTo(PartType.FILE);
                    assertThat(part.getTitle()).isEqualTo("answer.txt");
                    assertThat(part.getMediaType()).isEqualTo("text/plain");
                    assertThat(part.getData()).isEqualTo("SGVsbG8=");
                })
                .verifyComplete();
    }

    @Test
    void streamText_exposesPartialOutputStreamForObject() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(Flux.just(chatResponse("{\"name\":\"Halo\"}", "stop", 2, 4)));
        var model = new LanguageModelImpl(chatModel, "openai");
        var request = GenerateTextRequest.builder()
                .prompt("Generate project")
                .output(OutputSpec.object(Map.of(
                        "type", "object",
                        "properties", Map.of("name", Map.of("type", "string")),
                        "required", List.of("name"))))
                .build();

        var result = model.streamText(request);

        StepVerifier.create(result.partialOutputStream())
                .expectNext(Map.of("name", "Halo"))
                .verifyComplete();
        StepVerifier.create(result.output()).expectNext(Map.of("name", "Halo")).verifyComplete();
    }

    @Test
    void streamTextObservesStructuredProviderExecution() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(Flux.just(chatResponse("{\"name\":\"Halo\"}", "stop", 2, 4)));
        var observed = new AtomicBoolean();
        var observer = new UsageExecutionObserver() {
            @Override
            public <T> Flux<T> observeFlux(
                    UsageUnitKind kind,
                    int unitIndex,
                    Supplier<Flux<T>> invocation,
                    Function<T, NormalizedUsage> usage,
                    Function<T, String> responseModel) {
                observed.set(true);
                return invocation.get();
            }
        };
        var composition = LanguageModelRuntimeComposition.create(
                "openai", LanguageModelProviderOptions.defaults(), new LanguageModelRuntimeSupport());
        var model =
                new LanguageModelImpl(chatModel, composition, ModelRuntimeContext.unresolved("openai"), 1, observer);
        var request = GenerateTextRequest.builder()
                .prompt("Generate project")
                .output(OutputSpec.object(Map.of(
                        "type", "object",
                        "properties", Map.of("name", Map.of("type", "string")),
                        "required", List.of("name"))))
                .build();

        StepVerifier.create(model.streamText(request).fullStream())
                .thenConsumeWhile(part -> true)
                .verifyComplete();

        assertThat(observed).isTrue();
    }

    @Test
    void streamText_exposesValidatedElementStreamForArray() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(Flux.just(
                        chatResponse("[", null, null, null),
                        chatResponse("{\"name\":\"Halo\"},", null, null, null),
                        chatResponse("{\"name\":\"CMS\"}]", "stop", 2, 4)));
        var model = new LanguageModelImpl(chatModel, "openai");
        var request = GenerateTextRequest.builder()
                .prompt("Generate projects")
                .output(OutputSpec.array(Map.of(
                        "type", "object",
                        "properties", Map.of("name", Map.of("type", "string")),
                        "required", List.of("name"))))
                .build();

        var result = model.streamText(request);

        StepVerifier.create(result.elementStream())
                .expectNext(Map.of("name", "Halo"))
                .expectNext(Map.of("name", "CMS"))
                .verifyComplete();
        StepVerifier.create(result.output())
                .expectNext(List.of(Map.of("name", "Halo"), Map.of("name", "CMS")))
                .verifyComplete();
    }

    @Test
    void generateText_warnsWhenStructuredOutputFallsBackToPromptGuidance() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("{\"name\":\"Halo\"}", "stop", 2, 4));
        var model = new LanguageModelImpl(chatModel, "generic");
        var request = GenerateTextRequest.builder()
                .prompt("Generate project")
                .output(OutputSpec.builder()
                        .type(run.halo.aifoundation.schema.OutputType.OBJECT)
                        .schema(Map.of(
                                "type", "object",
                                "properties", Map.of("name", Map.of("type", "string")),
                                "required", List.of("name")))
                        .strict(true)
                        .build())
                .build();

        StepVerifier.create(model.generateText(request))
                .assertNext(result -> assertThat(result.getWarnings())
                        .extracting("code")
                        .contains("structured-output-prompt-guidance", "structured-output-strict-not-guaranteed"))
                .verifyComplete();
    }

    @Test
    void generateText_reportsDeepSeekJsonObjectAndTopLevelArrayTruthfully() {
        var objectChatModel = mock(ChatModel.class);
        when(objectChatModel.call(any(Prompt.class))).thenReturn(chatResponse("{\"name\":\"Halo\"}", "stop", 2, 4));
        var providerOptions =
                new run.halo.aifoundation.provider.deepseek.DeepSeekProvider().languageModelProviderOptions();
        var objectModel = new LanguageModelImpl(objectChatModel, "deepseek", providerOptions);
        var strictObjectRequest = GenerateTextRequest.builder()
                .prompt("Generate project")
                .output(OutputSpec.builder()
                        .type(run.halo.aifoundation.schema.OutputType.OBJECT)
                        .schema(Map.of(
                                "type", "object",
                                "properties", Map.of("name", Map.of("type", "string")),
                                "required", List.of("name")))
                        .strict(true)
                        .build())
                .build();

        StepVerifier.create(objectModel.generateText(strictObjectRequest))
                .assertNext(result -> assertThat(result.getWarnings())
                        .extracting("code")
                        .contains("structured-output-strict-not-guaranteed")
                        .doesNotContain("structured-output-prompt-guidance"))
                .verifyComplete();

        var arrayChatModel = mock(ChatModel.class);
        when(arrayChatModel.call(any(Prompt.class))).thenReturn(chatResponse("[\"Halo\"]", "stop", 2, 4));
        var arrayModel = new LanguageModelImpl(arrayChatModel, "deepseek", providerOptions);
        var arrayRequest = GenerateTextRequest.builder()
                .prompt("Generate projects")
                .output(OutputSpec.array(Map.of("type", "string")))
                .build();

        StepVerifier.create(arrayModel.generateText(arrayRequest))
                .assertNext(result -> assertThat(result.getWarnings())
                        .extracting("code")
                        .contains("structured-output-prompt-guidance")
                        .doesNotContain("structured-output-strict-not-guaranteed"))
                .verifyComplete();
    }

    @Test
    void generateText_reportsOpenAiNonObjectRootFallbackWithoutWrapping() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("[\"Halo\"]", "stop", 2, 4));
        var model = new LanguageModelImpl(
                chatModel,
                "openai",
                new run.halo.aifoundation.provider.openai.OpenAiProvider().languageModelProviderOptions());
        var request = GenerateTextRequest.builder()
                .prompt("Generate projects")
                .output(OutputSpec.array(Map.of("type", "string")))
                .build();

        StepVerifier.create(model.generateText(request))
                .assertNext(result -> assertThat(result.getWarnings())
                        .extracting("code")
                        .contains("structured-output-prompt-guidance")
                        .doesNotContain("structured-output-strict-not-guaranteed"))
                .verifyComplete();

        var captor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(captor.capture());
        var options = (ChatCompletionsOptions) captor.getValue().getOptions();
        assertThat(options.getResponseFormat()).isNull();
    }

    @Test
    void generateText_usesOllamaNativeJsonSchemaWithoutFallbackWarnings() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("{\"name\":\"Halo\"}", "stop", 2, 4));
        var model = new LanguageModelImpl(
                chatModel,
                "ollama",
                new run.halo.aifoundation.provider.ollama.OllamaProvider().languageModelProviderOptions());
        var request = GenerateTextRequest.builder()
                .prompt("Generate project")
                .output(OutputSpec.builder()
                        .type(run.halo.aifoundation.schema.OutputType.OBJECT)
                        .schema(Map.of(
                                "type", "object",
                                "properties", Map.of("name", Map.of("type", "string")),
                                "required", List.of("name")))
                        .strict(true)
                        .build())
                .build();

        StepVerifier.create(model.generateText(request))
                .assertNext(result -> assertThat(result.getWarnings())
                        .extracting("code")
                        .doesNotContain("structured-output-prompt-guidance", "structured-output-strict-not-guaranteed"))
                .verifyComplete();

        var captor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(captor.capture());
        var options = (OllamaChatOptions) captor.getValue().getOptions();
        assertThat(options.getFormat()).isEqualTo(request.getOutput().getSchema());
    }

    @Test
    void generateText_rejectsInvalidStrictSchemaBeforeProviderInvocation() {
        var chatModel = mock(ChatModel.class);
        var model = new LanguageModelImpl(
                chatModel,
                "openai",
                new run.halo.aifoundation.provider.openai.OpenAiProvider().languageModelProviderOptions());
        var request = GenerateTextRequest.builder()
                .prompt("Generate project")
                .output(OutputSpec.builder()
                        .type(run.halo.aifoundation.schema.OutputType.OBJECT)
                        .schema(Map.of(
                                "type", "object",
                                "properties", Map.of("name", Map.of("type", "string")),
                                "required", List.of("name")))
                        .strict(true)
                        .build())
                .build();

        StepVerifier.create(model.generateText(request))
                .expectErrorSatisfies(error -> {
                    assertThat(error).isInstanceOf(StructuredOutputSchemaException.class);
                    assertThat(((StructuredOutputSchemaException) error).getValidationPath())
                            .isEqualTo("$.additionalProperties");
                })
                .verify();
        verify(chatModel, times(0)).call(any(Prompt.class));
    }

    @Test
    void generateText_keepsFinalLocalValidationForNonStrictSchema() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("{}", "stop", 2, 4));
        var model = new LanguageModelImpl(
                chatModel,
                "openai",
                new run.halo.aifoundation.provider.openai.OpenAiProvider().languageModelProviderOptions());
        var request = GenerateTextRequest.builder()
                .prompt("Generate project")
                .output(OutputSpec.object(Map.of(
                        "type", "object",
                        "properties", Map.of("name", Map.of("type", "string")),
                        "required", List.of("name"))))
                .build();

        StepVerifier.create(model.generateText(request))
                .expectErrorSatisfies(error -> {
                    assertThat(error).isInstanceOf(StructuredOutputValidationException.class);
                    assertThat(((StructuredOutputValidationException) error).getValidationPath())
                            .isEqualTo("$.name");
                })
                .verify();
        verify(chatModel).call(any(Prompt.class));
    }

    @Test
    void generateText_validatesPluginLinksStyleNullableOptionalFieldsLocally() {
        var schema = Map.<String, Object>of(
                "type", "object",
                "properties",
                        Map.of(
                                "isLinkApplication", Map.of("type", "boolean"),
                                "url", Map.of("anyOf", List.of(Map.of("type", "string"), Map.of("type", "null")))),
                "required", List.of("isLinkApplication"));
        var validChatModel = mock(ChatModel.class);
        when(validChatModel.call(any(Prompt.class)))
                .thenReturn(chatResponse("{\"isLinkApplication\":true,\"url\":null}", "stop", 2, 4));
        var validModel = new LanguageModelImpl(validChatModel, "generic");

        StepVerifier.create(validModel.generateText(GenerateTextRequest.builder()
                        .prompt("Recognize link")
                        .output(OutputSpec.object(schema))
                        .build()))
                .assertNext(result -> {
                    assertThat(result.getOutput()).isInstanceOf(Map.class);
                    var output = (Map<?, ?>) result.getOutput();
                    assertThat(output.get("isLinkApplication")).isEqualTo(true);
                    assertThat(output.get("url")).isNull();
                })
                .verifyComplete();
        var promptCaptor = ArgumentCaptor.forClass(Prompt.class);
        verify(validChatModel).call(promptCaptor.capture());
        assertThat(promptCaptor.getValue().getInstructions().getFirst().getText())
                .contains("Example:", "\"url\":\"\"");

        var invalidChatModel = mock(ChatModel.class);
        when(invalidChatModel.call(any(Prompt.class)))
                .thenReturn(chatResponse("{\"isLinkApplication\":true,\"url\":42}", "stop", 2, 4));
        var invalidModel = new LanguageModelImpl(invalidChatModel, "generic");

        StepVerifier.create(invalidModel.generateText(GenerateTextRequest.builder()
                        .prompt("Recognize link")
                        .output(OutputSpec.object(schema))
                        .build()))
                .expectErrorSatisfies(error -> {
                    assertThat(error).isInstanceOf(StructuredOutputValidationException.class);
                    assertThat(((StructuredOutputValidationException) error).getValidationPath())
                            .isEqualTo("$.url");
                })
                .verify();
    }

    @Test
    void generateText_mergesSystemPromptAndStructuredOutputInstructionIntoSingleSystemMessage() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("{\"name\":\"Halo\"}", "stop", 2, 4));
        var model = new LanguageModelImpl(chatModel, "openailike");
        var stepMessages = new AtomicReference<List<ModelMessage>>();

        StepVerifier.create(model.generateText(GenerateTextRequest.builder()
                        .system("  You are a strict JSON extractor.  ")
                        .prompt("Extract project")
                        .output(OutputSpec.object(Map.of(
                                "type", "object",
                                "properties", Map.of("name", Map.of("type", "string")),
                                "required", List.of("name"))))
                        .lifecycle(new GenerationLifecycle() {
                            @Override
                            public Mono<Void> onStepStart(GenerationStepStartEvent event) {
                                stepMessages.set(event.getMessages());
                                return Mono.empty();
                            }
                        })
                        .build()))
                .assertNext(result -> assertThat(result.getOutput()).isEqualTo(Map.of("name", "Halo")))
                .verifyComplete();

        var promptCaptor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(promptCaptor.capture());
        var instructions = promptCaptor.getValue().getInstructions();
        assertThat(instructions)
                .extracting(message -> message.getMessageType().getValue())
                .containsExactly("system", "user");
        var systemText = instructions.getFirst().getText();
        assertThat(systemText)
                .startsWith("You are a strict JSON extractor.\n\nReturn only the requested structured output.")
                .contains("Return a JSON object that matches this JSON Schema:");
        assertThat(stepMessages.get())
                .extracting(ModelMessage::getRole)
                .containsExactly(ModelMessageRole.SYSTEM, ModelMessageRole.USER);
        assertThat(stepMessages.get().getFirst().getContent())
                .singleElement()
                .extracting(ModelMessagePart::getText)
                .isEqualTo(systemText);
    }

    @Test
    void streamText_mergesSystemPromptAndStructuredOutputInstructionIntoSingleSystemMessage() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(Flux.just(chatResponse("{\"name\":\"Halo\"}", "stop", 2, 4)));
        var model = new LanguageModelImpl(chatModel, "openailike");
        var stepMessages = new AtomicReference<List<ModelMessage>>();

        var streamResult = model.streamText(GenerateTextRequest.builder()
                .system("You are a strict JSON extractor.")
                .prompt("Extract project")
                .output(OutputSpec.object(Map.of(
                        "type", "object",
                        "properties", Map.of("name", Map.of("type", "string")),
                        "required", List.of("name"))))
                .lifecycle(new GenerationLifecycle() {
                    @Override
                    public Mono<Void> onStepStart(GenerationStepStartEvent event) {
                        stepMessages.set(event.getMessages());
                        return Mono.empty();
                    }
                })
                .build());

        StepVerifier.create(streamResult.output())
                .expectNext(Map.of("name", "Halo"))
                .verifyComplete();

        var promptCaptor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).stream(promptCaptor.capture());
        var instructions = promptCaptor.getValue().getInstructions();
        assertThat(instructions)
                .extracting(message -> message.getMessageType().getValue())
                .containsExactly("system", "user");
        var systemText = instructions.getFirst().getText();
        assertThat(systemText)
                .startsWith("You are a strict JSON extractor.\n\nReturn only the requested structured output.");
        assertThat(stepMessages.get())
                .extracting(ModelMessage::getRole)
                .containsExactly(ModelMessageRole.SYSTEM, ModelMessageRole.USER);
        assertThat(stepMessages.get().getFirst().getContent())
                .singleElement()
                .extracting(ModelMessagePart::getText)
                .isEqualTo(systemText);
    }

    @Test
    void generateText_mergesLeadingSystemMessagesWithTopLevelSystemAndStructuredOutput() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("{\"name\":\"Halo\"}", "stop", 2, 4));
        var model = new LanguageModelImpl(chatModel, "openailike");
        var stepMessages = new AtomicReference<List<ModelMessage>>();

        StepVerifier.create(model.generateText(GenerateTextRequest.builder()
                        .system("Top system instruction.")
                        .messages(List.of(
                                ModelMessage.system("Conversation rule 1."),
                                ModelMessage.system("Conversation rule 2."),
                                ModelMessage.user("Extract project")))
                        .output(OutputSpec.object(Map.of(
                                "type", "object",
                                "properties", Map.of("name", Map.of("type", "string")),
                                "required", List.of("name"))))
                        .lifecycle(new GenerationLifecycle() {
                            @Override
                            public Mono<Void> onStepStart(GenerationStepStartEvent event) {
                                stepMessages.set(event.getMessages());
                                return Mono.empty();
                            }
                        })
                        .build()))
                .assertNext(result -> assertThat(result.getOutput()).isEqualTo(Map.of("name", "Halo")))
                .verifyComplete();

        var promptCaptor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(promptCaptor.capture());
        var instructions = promptCaptor.getValue().getInstructions();
        assertThat(instructions)
                .extracting(message -> message.getMessageType().getValue())
                .containsExactly("system", "user");
        var systemText = instructions.getFirst().getText();
        assertThat(systemText)
                .startsWith("Top system instruction.\n\nConversation rule 1.\n\nConversation rule 2."
                        + "\n\nReturn only the requested structured output.");
        assertThat(stepMessages.get())
                .extracting(ModelMessage::getRole)
                .containsExactly(ModelMessageRole.SYSTEM, ModelMessageRole.USER);
        assertThat(stepMessages.get().getFirst().getContent())
                .singleElement()
                .extracting(ModelMessagePart::getText)
                .isEqualTo(systemText);
    }

    @Test
    void generateText_prepareStepDoesNotDuplicateStructuredOutputInstructionOrSystemMessages() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("{\"name\":\"Halo\"}", "stop", 2, 4));
        var model = new LanguageModelImpl(chatModel, "openailike");
        var output = OutputSpec.object(Map.of(
                "type", "object",
                "properties", Map.of("name", Map.of("type", "string")),
                "required", List.of("name")));

        StepVerifier.create(model.generateText(GenerateTextRequest.builder()
                        .system("You are a strict JSON extractor.")
                        .prompt("Extract project")
                        .output(output)
                        .prepareStep(context -> {
                            var updated = new ArrayList<>(context.getMessages());
                            updated.add(ModelMessage.user("Double check field names."));
                            return PreparedStep.builder().messages(updated).build();
                        })
                        .build()))
                .assertNext(result -> assertThat(result.getOutput()).isEqualTo(Map.of("name", "Halo")))
                .verifyComplete();

        var promptCaptor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(promptCaptor.capture());
        var instructions = promptCaptor.getValue().getInstructions();
        assertThat(instructions)
                .extracting(message -> message.getMessageType().getValue())
                .containsExactly("system", "user", "user");
        var systemText = instructions.getFirst().getText();
        var marker = "Return only the requested structured output.";
        assertThat(systemText).startsWith("You are a strict JSON extractor.\n\n" + marker);
        assertThat(systemText.indexOf(marker)).isEqualTo(systemText.lastIndexOf(marker));

        var replacedChatModel = mock(ChatModel.class);
        when(replacedChatModel.call(any(Prompt.class))).thenReturn(chatResponse("{\"name\":\"Halo\"}", "stop", 2, 4));
        var replacedModel = new LanguageModelImpl(replacedChatModel, "openailike");
        var replacedStepMessages = new AtomicReference<List<ModelMessage>>();

        StepVerifier.create(replacedModel.generateText(GenerateTextRequest.builder()
                        .system("Original system.")
                        .prompt("Extract project")
                        .output(output)
                        .prepareStep(context -> PreparedStep.builder()
                                .messages(List.of(
                                        ModelMessage.system("Final formatter."), ModelMessage.user("Format now.")))
                                .build())
                        .lifecycle(new GenerationLifecycle() {
                            @Override
                            public Mono<Void> onStepStart(GenerationStepStartEvent event) {
                                replacedStepMessages.set(event.getMessages());
                                return Mono.empty();
                            }
                        })
                        .build()))
                .assertNext(result -> assertThat(result.getOutput()).isEqualTo(Map.of("name", "Halo")))
                .verifyComplete();

        var replacedCaptor = ArgumentCaptor.forClass(Prompt.class);
        verify(replacedChatModel).call(replacedCaptor.capture());
        var replacedInstructions = replacedCaptor.getValue().getInstructions();
        assertThat(replacedInstructions)
                .extracting(message -> message.getMessageType().getValue())
                .containsExactly("system", "user");
        var replacedSystemText = replacedInstructions.getFirst().getText();
        assertThat(replacedSystemText)
                .startsWith("Final formatter.\n\n" + marker)
                .doesNotContain("Original system.");
        assertThat(replacedStepMessages.get())
                .extracting(ModelMessage::getRole)
                .containsExactly(ModelMessageRole.SYSTEM, ModelMessageRole.USER);
        assertThat(replacedStepMessages.get().getFirst().getContent())
                .singleElement()
                .extracting(ModelMessagePart::getText)
                .isEqualTo(replacedSystemText);
    }

    @Test
    void generateText_warnsWhenStrictToolSchemaIsDowngraded() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("Done", "stop", 2, 4));
        var model = new LanguageModelImpl(chatModel, "openai");
        var request = GenerateTextRequest.builder()
                .prompt("Use weather")
                .tools(List.of(ToolDefinition.builder()
                        .name("weather")
                        .inputSchema(weatherInputSchema())
                        .strict(true)
                        .build()))
                .build();

        StepVerifier.create(model.generateText(request))
                .assertNext(result ->
                        assertThat(result.getWarnings()).extracting("code").contains("tool-strict-schema-downgraded"))
                .verifyComplete();
    }

    @Test
    void generateText_structuredValidationErrorContainsSafeContext() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("{}", "stop", 2, 4));
        var model = new LanguageModelImpl(chatModel, "openai");
        var request = GenerateTextRequest.builder()
                .prompt("Generate project")
                .output(OutputSpec.object(Map.of(
                        "type", "object",
                        "properties", Map.of("name", Map.of("type", "string")),
                        "required", List.of("name"))))
                .build();

        StepVerifier.create(model.generateText(request))
                .expectErrorSatisfies(error -> {
                    assertThat(error).isInstanceOf(StructuredOutputValidationException.class);
                    var validationError = (StructuredOutputValidationException) error;
                    assertThat(validationError.getOutputType())
                            .isEqualTo(run.halo.aifoundation.schema.OutputType.OBJECT);
                    assertThat(validationError.getOutputText()).isEqualTo("{}");
                    assertThat(validationError.getValidationPath()).isEqualTo("$.name");
                    assertThat(validationError.getStepIndex()).isZero();
                    assertThat(validationError.getUsage().getTotalTokens()).isEqualTo(6);
                    assertThat(validationError.getResponse()).isNotNull();
                })
                .verify();
    }

    @Test
    void streamText_emitsReasoningPartsSeparately() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(Flux.just(
                        reasoningResponse("Thinking", "", null, null, null, null),
                        chatResponse("Answer", null, null, null),
                        chatResponse("", "stop", 2, 4)));
        var model = new LanguageModelImpl(chatModel, "openai");

        var stream = model.streamText(GenerateTextRequest.builder().prompt("Hi").build());

        StepVerifier.create(stream.fullStream())
                .expectNextMatches(part -> PartType.START.equals(part.getType()))
                .expectNextMatches(part -> PartType.START_STEP.equals(part.getType()))
                .expectNextMatches(part -> PartType.REASONING_START.equals(part.getType()))
                .assertNext(part -> {
                    assertThat(part.getType()).isEqualTo(PartType.REASONING_DELTA);
                    assertThat(part.getDelta()).isEqualTo("Thinking");
                })
                .expectNextMatches(part -> PartType.REASONING_END.equals(part.getType()))
                .expectNextMatches(part -> PartType.TEXT_START.equals(part.getType()))
                .assertNext(part -> {
                    assertThat(part.getType()).isEqualTo(PartType.TEXT_DELTA);
                    assertThat(part.getDelta()).isEqualTo("Answer");
                })
                .expectNextMatches(part -> PartType.TEXT_END.equals(part.getType()))
                .expectNextMatches(part -> PartType.FINISH_STEP.equals(part.getType()))
                .expectNextMatches(part -> PartType.FINISH.equals(part.getType()))
                .verifyComplete();

        assertNoOverlappingStreamBlocks(stream.fullStream().collectList().block());
    }

    @Test
    @SuppressWarnings("unchecked")
    void streamText_preservesProviderReasoningMetadataInResponseMessages() {
        var chatModel = mock(ChatModel.class);
        var firstDetail = Map.<String, Object>of("type", "thinking", "content", "Inspecting ", "signature", "sig-1");
        var secondDetail = Map.<String, Object>of("type", "thinking", "content", "the request.", "signature", "sig-2");
        var details = List.of(firstDetail, secondDetail);
        var firstOutput = AssistantMessage.builder()
                .content("")
                .properties(Map.of("reasoningContent", "Inspecting ", "reasoningDetails", List.of(firstDetail)))
                .build();
        var secondOutput = AssistantMessage.builder()
                .content("")
                .properties(Map.of("reasoningContent", "the request.", "reasoningDetails", List.of(secondDetail)))
                .build();
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(Flux.just(
                        new ChatResponse(
                                List.of(new Generation(
                                        firstOutput,
                                        ChatGenerationMetadata.builder().build())),
                                ChatResponseMetadata.builder()
                                        .id("resp_stream")
                                        .model("test-model")
                                        .build()),
                        new ChatResponse(
                                List.of(new Generation(
                                        secondOutput,
                                        ChatGenerationMetadata.builder()
                                                .finishReason("stop")
                                                .build())),
                                ChatResponseMetadata.builder()
                                        .id("resp_stream")
                                        .model("test-model")
                                        .build())));
        var model = new LanguageModelImpl(
                chatModel,
                "tokenhub",
                LanguageModelProviderOptions.builder()
                        .reasoningHistorySupported(true)
                        .streamToolCallsForReasoning(true)
                        .build());

        var result = model.streamText(GenerateTextRequest.builder().prompt("Hi").build())
                .result()
                .block();

        assertThat(result.getReasoningText()).isEqualTo("Inspecting the request.");
        var reasoning = result.getResponseMessages().getFirst().getContent().stream()
                .filter(part -> PartType.isReasoning(part.getType()))
                .findFirst()
                .orElseThrow();
        assertThat(reasoning.getProviderMetadata()).containsEntry("tokenhub", Map.of("reasoningDetails", details));
    }

    @Test
    void streamText_warnsWhenReasoningReturnsAfterDisabledRequest() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(Flux.just(reasoningResponse("Thinking", "Answer", "stop", 2, 4, 1)));
        var model = new LanguageModelImpl(
                chatModel,
                "thinking-provider",
                LanguageModelProviderOptions.builder()
                        .reasoningHistorySupported(true)
                        .streamToolCallsForReasoning(true)
                        .requestHeadersSupported(true)
                        .seedSupported(true)
                        .reasoningControlOptions(ReasoningControlOptions.unsupported())
                        .build());

        var parts = model.streamText(GenerateTextRequest.builder()
                        .prompt("Fast")
                        .reasoning(ReasoningOptions.disabled())
                        .build())
                .fullStream()
                .collectList()
                .block();

        assertThat(parts)
                .filteredOn(part -> PartType.FINISH_STEP.equals(part.getType()))
                .singleElement()
                .satisfies(part -> assertThat(part.getWarnings())
                        .extracting("code")
                        .contains("reasoning-returned-while-disabled"));
    }

    @Test
    void streamText_extractsDeepSeekReasoningContent() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(Flux.just(deepSeekReasoningResponse("Stream thinking.", "Answer", "stop")));
        var model = new LanguageModelImpl(chatModel, "deepseek", new DeepSeekProvider().languageModelProviderOptions());

        var parts = model.streamText(GenerateTextRequest.builder().prompt("Hi").build())
                .fullStream()
                .collectList()
                .block();

        assertThat(parts).isNotNull();
        assertThat(parts).extracting(TextStreamPart::getType).contains(PartType.REASONING_DELTA, PartType.TEXT_DELTA);
        assertThat(parts.stream()
                        .filter(part -> PartType.REASONING_DELTA.equals(part.getType()))
                        .map(TextStreamPart::getDelta)
                        .collect(Collectors.joining()))
                .isEqualTo("Stream thinking.");
    }

    @Test
    void streamProtocolNormalizerClosesOverlappingBlocks() {
        var parts = StreamProtocolNormalizer.normalize(Flux.just(
                        TextStreamPart.textStart("txt_1"),
                        TextStreamPart.textDelta("txt_1", "Answer"),
                        TextStreamPart.reasoningStart("rsn_1"),
                        TextStreamPart.reasoningDelta("rsn_1", "Thinking", Map.of()),
                        TextStreamPart.finish(FinishReason.STOP, "stop", null)))
                .collectList()
                .block();

        assertThat(parts)
                .extracting(TextStreamPart::getType)
                .containsExactly(
                        PartType.TEXT_START,
                        PartType.TEXT_DELTA,
                        PartType.TEXT_END,
                        PartType.REASONING_START,
                        PartType.REASONING_DELTA,
                        PartType.REASONING_END,
                        PartType.FINISH);
        assertNoOverlappingStreamBlocks(parts);
    }

    @Test
    void streamText_emitsSanitizedRawDiagnosticPart() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(Flux.just(
                        chatResponse("Hi", null, null, null),
                        chatResponse(
                                "",
                                "stop",
                                1,
                                2,
                                Map.of(
                                        "rawResponse",
                                        Map.of(
                                                "apiKey",
                                                "secret-value",
                                                "nested",
                                                Map.of("authorization", "Bearer token", "safe", "ok"))))));
        var model = new LanguageModelImpl(chatModel, "openai");

        StepVerifier.create(model.streamText(
                                GenerateTextRequest.builder().prompt("Hi").build())
                        .fullStream())
                .expectNextMatches(part -> PartType.START.equals(part.getType()))
                .expectNextMatches(part -> PartType.START_STEP.equals(part.getType()))
                .expectNextMatches(part -> PartType.TEXT_START.equals(part.getType()))
                .expectNextMatches(part -> PartType.TEXT_DELTA.equals(part.getType()))
                .assertNext(part -> {
                    assertThat(part.getType()).isEqualTo(PartType.RAW);
                    assertThat(part.getMetadata()).containsKey("rawResponse");
                    assertThat(part.getMetadata().toString()).doesNotContain("secret-value");
                    assertThat(part.getMetadata().toString()).doesNotContain("Bearer token");
                    assertThat(part.getMetadata().toString()).contains("[REDACTED]");
                })
                .expectNextMatches(part -> PartType.TEXT_END.equals(part.getType()))
                .expectNextMatches(part -> PartType.FINISH_STEP.equals(part.getType()))
                .expectNextMatches(part -> PartType.FINISH.equals(part.getType()))
                .verifyComplete();
    }

    @Test
    void streamText_convertsUpstreamErrorToErrorPart() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.error(new IllegalStateException("upstream failed")));
        var model = new LanguageModelImpl(chatModel, "openai");

        StepVerifier.create(model.streamText(
                                GenerateTextRequest.builder().prompt("Hi").build())
                        .fullStream())
                .expectNextMatches(part -> PartType.START.equals(part.getType()))
                .expectNextMatches(part -> PartType.START_STEP.equals(part.getType()))
                .assertNext(part -> {
                    assertThat(part.getType()).isEqualTo(PartType.ERROR);
                    assertThat(part.getErrorText()).isEqualTo("upstream failed");
                })
                .verifyComplete();
    }

    @Test
    void streamText_emitsToolEventsForToolRequests() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(
                        Flux.just(
                                chatResponse("Let me check.", null, null, null),
                                toolCallResponse("call_1", "weather", "{\"location\":\"SF\"}", 2, 3)),
                        Flux.just(chatResponse("It is 22C.", "stop", 4, 5)));
        var model = new LanguageModelImpl(chatModel, "openai");

        var request = GenerateTextRequest.builder()
                .prompt("Weather in SF?")
                .tools(List.of(ToolDefinition.builder()
                        .name("weather")
                        .executor(context -> reactor.core.publisher.Mono.just(Map.of("temperature", 22)))
                        .build()))
                .stopWhen(StopCondition.stepCountIs(2))
                .build();

        StepVerifier.create(model.streamText(request).fullStream())
                .expectNextMatches(part -> PartType.START.equals(part.getType()))
                .expectNextMatches(part -> PartType.START_STEP.equals(part.getType()))
                .expectNextMatches(part -> PartType.TEXT_START.equals(part.getType()))
                .assertNext(part -> {
                    assertThat(part.getType()).isEqualTo(PartType.TEXT_DELTA);
                    assertThat(part.getDelta()).isEqualTo("Let me check.");
                })
                .expectNextMatches(part -> PartType.TEXT_END.equals(part.getType()))
                .expectNextMatches(part -> PartType.TOOL_CALL.equals(part.getType()))
                .expectNextMatches(part -> PartType.TOOL_RESULT.equals(part.getType()))
                .expectNextMatches(part -> PartType.FINISH_STEP.equals(part.getType()))
                .expectNextMatches(part -> PartType.START_STEP.equals(part.getType()))
                .expectNextMatches(part -> PartType.TEXT_START.equals(part.getType()))
                .assertNext(part -> {
                    assertThat(part.getType()).isEqualTo(PartType.TEXT_DELTA);
                    assertThat(part.getDelta()).isEqualTo("It is 22C.");
                })
                .expectNextMatches(part -> PartType.TEXT_END.equals(part.getType()))
                .expectNextMatches(part -> PartType.FINISH_STEP.equals(part.getType()))
                .expectNextMatches(part -> PartType.FINISH.equals(part.getType()))
                .verifyComplete();

        verify(chatModel, times(2)).stream(any(Prompt.class));
    }

    @Test
    void streamText_emitsApprovalRequestAndDoesNotExecuteTool() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(Flux.just(toolCallResponse("call_1", "run", "{\"command\":\"rm file\"}", 2, 3)));
        var model = new LanguageModelImpl(chatModel, "openai");
        var executions = new AtomicInteger();

        var request = GenerateTextRequest.builder()
                .prompt("Remove file")
                .tools(List.of(ToolDefinition.builder()
                        .name("run")
                        .needsApproval(true)
                        .executor(context -> {
                            executions.incrementAndGet();
                            return Mono.just(Map.of("ok", true));
                        })
                        .build()))
                .stopWhen(StopCondition.stepCountIs(2))
                .build();
        var result = model.streamText(request);

        StepVerifier.create(result.fullStream())
                .expectNextMatches(part -> PartType.START.equals(part.getType()))
                .expectNextMatches(part -> PartType.START_STEP.equals(part.getType()))
                .expectNextMatches(part -> PartType.TOOL_CALL.equals(part.getType()))
                .assertNext(part -> {
                    assertThat(part.getType()).isEqualTo(PartType.TOOL_APPROVAL_REQUEST);
                    assertThat(part.getApprovalId()).isEqualTo("approval_call_1");
                })
                .expectNextMatches(part -> PartType.FINISH_STEP.equals(part.getType()))
                .expectNextMatches(part -> PartType.FINISH.equals(part.getType()))
                .verifyComplete();

        StepVerifier.create(result.result())
                .assertNext(finalResult -> {
                    assertThat(finalResult.getToolApprovalRequests()).hasSize(1);
                    assertThat(finalResult.getToolResults()).isEmpty();
                    assertThat(finalResult.getResponseMessages())
                            .extracting(ModelMessage::getRole)
                            .containsExactly(ModelMessageRole.ASSISTANT, ModelMessageRole.ASSISTANT);
                    assertThat(finalResult.getResponseMessages().stream()
                                    .flatMap(message -> message.getContent().stream())
                                    .map(ModelMessagePart::getType))
                            .containsExactly(PartType.TOOL_CALL, PartType.TOOL_APPROVAL_REQUEST);
                })
                .verifyComplete();
        StepVerifier.create(result.textStream()).verifyComplete();
        assertThat(executions).hasValue(0);
    }

    @Test
    void streamText_executesReadyToolAlongsideApprovalRequest() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(Flux.just(multiToolCallResponse(
                        List.of(
                                new AssistantMessage.ToolCall("call_1", "function", "weather", "{\"location\":\"SF\"}"),
                                new AssistantMessage.ToolCall(
                                        "call_2", "function", "run", "{\"command\":\"rm file\"}")),
                        2,
                        3)));
        var model = new LanguageModelImpl(chatModel, "openai");
        var executions = new AtomicInteger();

        var request = GenerateTextRequest.builder()
                .prompt("Use tools")
                .tools(List.of(
                        ToolDefinition.builder()
                                .name("weather")
                                .executor(context -> {
                                    executions.incrementAndGet();
                                    return Mono.just(Map.of("temperature", 22));
                                })
                                .build(),
                        ToolDefinition.builder()
                                .name("run")
                                .needsApproval(true)
                                .executor(context -> {
                                    executions.incrementAndGet();
                                    return Mono.just(Map.of("ok", true));
                                })
                                .build()))
                .stopWhen(StopCondition.stepCountIs(2))
                .build();
        var result = model.streamText(request);

        StepVerifier.create(result.fullStream().collectList())
                .assertNext(parts -> assertThat(parts)
                        .extracting(TextStreamPart::getType)
                        .containsExactly(
                                PartType.START,
                                PartType.START_STEP,
                                PartType.TOOL_CALL,
                                PartType.TOOL_CALL,
                                PartType.TOOL_APPROVAL_REQUEST,
                                PartType.TOOL_RESULT,
                                PartType.FINISH_STEP,
                                PartType.FINISH))
                .verifyComplete();

        StepVerifier.create(result.result())
                .assertNext(finalResult -> {
                    assertThat(finalResult.getToolCalls())
                            .extracting(ToolCall::getToolCallId)
                            .containsExactly("call_1", "call_2");
                    assertThat(finalResult.getToolApprovalRequests()).hasSize(1);
                    assertThat(finalResult.getToolResults())
                            .extracting(ToolResult::getToolCallId)
                            .containsExactly("call_1");
                    assertThat(finalResult.getResponseMessages().stream()
                                    .flatMap(message -> message.getContent().stream())
                                    .map(ModelMessagePart::getType))
                            .containsExactly(
                                    PartType.TOOL_CALL,
                                    PartType.TOOL_CALL,
                                    PartType.TOOL_APPROVAL_REQUEST,
                                    PartType.TOOL_RESULT);
                })
                .verifyComplete();

        assertThat(executions).hasValue(1);
        verify(chatModel).stream(any(Prompt.class));
    }

    @Test
    void streamText_classifiesExternalApprovalAndServerToolsInOneBatch() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(Flux.just(multiToolCallResponse(
                        List.of(
                                new AssistantMessage.ToolCall("call_1", "function", "beginDraft", "{}"),
                                new AssistantMessage.ToolCall("call_2", "function", "run", "{\"command\":\"rm file\"}"),
                                new AssistantMessage.ToolCall(
                                        "call_3", "function", "weather", "{\"location\":\"SF\"}")),
                        2,
                        3)));
        var model = new LanguageModelImpl(chatModel, "openai");
        var executions = new AtomicInteger();

        var request = GenerateTextRequest.builder()
                .prompt("Use tools")
                .tools(List.of(
                        ToolDefinition.builder().name("beginDraft").build(),
                        ToolDefinition.builder()
                                .name("run")
                                .needsApproval(true)
                                .executor(context -> {
                                    executions.incrementAndGet();
                                    return Mono.just(Map.of("ok", true));
                                })
                                .build(),
                        ToolDefinition.builder()
                                .name("weather")
                                .executor(context -> {
                                    executions.incrementAndGet();
                                    return Mono.just(Map.of("temperature", 22));
                                })
                                .build()))
                .stopWhen(StopCondition.stepCountIs(2))
                .build();
        var result = model.streamText(request);

        StepVerifier.create(result.fullStream().collectList())
                .assertNext(parts -> {
                    assertThat(parts)
                            .extracting(TextStreamPart::getType)
                            .containsExactly(
                                    PartType.START,
                                    PartType.START_STEP,
                                    PartType.TOOL_CALL,
                                    PartType.TOOL_CALL,
                                    PartType.TOOL_CALL,
                                    PartType.TOOL_APPROVAL_REQUEST,
                                    PartType.TOOL_RESULT,
                                    PartType.FINISH_STEP,
                                    PartType.FINISH);
                    assertThat(parts.stream()
                                    .filter(part -> PartType.TOOL_RESULT.equals(part.getType()))
                                    .findFirst()
                                    .orElseThrow()
                                    .getToolCallId())
                            .isEqualTo("call_3");
                    assertThat(parts.stream()
                                    .filter(part -> PartType.FINISH_STEP.equals(part.getType()))
                                    .findFirst()
                                    .orElseThrow()
                                    .getWarnings())
                            .extracting("code")
                            .contains("external-tool-pending");
                })
                .verifyComplete();

        StepVerifier.create(result.result())
                .assertNext(finalResult -> {
                    assertThat(finalResult.getToolCalls())
                            .extracting(ToolCall::getToolCallId)
                            .containsExactly("call_1", "call_2", "call_3");
                    assertThat(finalResult.getToolApprovalRequests())
                            .singleElement()
                            .satisfies(approval ->
                                    assertThat(approval.getToolCallId()).isEqualTo("call_2"));
                    assertThat(finalResult.getToolResults())
                            .extracting(ToolResult::getToolCallId)
                            .containsExactly("call_3");
                    assertThat(finalResult.getResponseMessages().stream()
                                    .flatMap(message -> message.getContent().stream())
                                    .map(ModelMessagePart::getToolCallId)
                                    .filter(java.util.Objects::nonNull))
                            .containsExactly("call_1", "call_2", "call_3", "call_2", "call_3");
                })
                .verifyComplete();

        assertThat(executions).hasValue(1);
        verify(chatModel).stream(any(Prompt.class));
    }

    @Test
    void streamText_executesApprovedToolBeforeStreamingContinuation() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.just(chatResponse("Done", "stop", 4, 5)));
        var model = new LanguageModelImpl(chatModel, "openai");

        var request = GenerateTextRequest.builder()
                .messages(approvalMessages(true, "confirmed"))
                .tools(List.of(ToolDefinition.builder()
                        .name("run")
                        .executor(context -> Mono.just(Map.of("ok", true)))
                        .build()))
                .build();

        var result = model.streamText(request);

        StepVerifier.create(result.fullStream())
                .expectNextMatches(part -> PartType.START.equals(part.getType()))
                .expectNextMatches(part -> PartType.TOOL_RESULT.equals(part.getType()))
                .expectNextMatches(part -> PartType.START_STEP.equals(part.getType()))
                .expectNextMatches(part -> PartType.TEXT_START.equals(part.getType()))
                .expectNextMatches(part -> PartType.TEXT_DELTA.equals(part.getType()))
                .expectNextMatches(part -> PartType.TEXT_END.equals(part.getType()))
                .expectNextMatches(part -> PartType.FINISH_STEP.equals(part.getType()))
                .expectNextMatches(part -> PartType.FINISH.equals(part.getType()))
                .verifyComplete();

        StepVerifier.create(result.result())
                .assertNext(finalResult -> {
                    assertThat(finalResult.getResponseMessages())
                            .extracting(ModelMessage::getRole)
                            .containsExactly(ModelMessageRole.TOOL, ModelMessageRole.ASSISTANT);
                    assertThat(finalResult
                                    .getResponseMessages()
                                    .get(0)
                                    .getContent()
                                    .getFirst()
                                    .getType())
                            .isEqualTo(PartType.TOOL_RESULT);
                    assertThat(finalResult
                                    .getResponseMessages()
                                    .get(1)
                                    .getContent()
                                    .getFirst()
                                    .getText())
                            .isEqualTo("Done");
                })
                .verifyComplete();
    }

    @Test
    void streamText_turnsDeniedApprovalIntoToolErrorBeforeContinuation() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.just(chatResponse("Denied", "stop", 4, 5)));
        var model = new LanguageModelImpl(chatModel, "openai");

        var request = GenerateTextRequest.builder()
                .messages(approvalMessages(false, "No"))
                .tools(List.of(ToolDefinition.builder()
                        .name("run")
                        .executor(context -> Mono.just(Map.of("ok", true)))
                        .build()))
                .build();

        var result = model.streamText(request);

        StepVerifier.create(result.fullStream())
                .expectNextMatches(part -> PartType.START.equals(part.getType()))
                .assertNext(part -> {
                    assertThat(part.getType()).isEqualTo(PartType.TOOL_ERROR);
                    assertThat(part.getErrorText()).isEqualTo("Tool execution denied: No");
                })
                .expectNextMatches(part -> PartType.START_STEP.equals(part.getType()))
                .expectNextMatches(part -> PartType.TEXT_START.equals(part.getType()))
                .expectNextMatches(part -> PartType.TEXT_DELTA.equals(part.getType()))
                .expectNextMatches(part -> PartType.TEXT_END.equals(part.getType()))
                .expectNextMatches(part -> PartType.FINISH_STEP.equals(part.getType()))
                .expectNextMatches(part -> PartType.FINISH.equals(part.getType()))
                .verifyComplete();

        StepVerifier.create(result.result())
                .assertNext(finalResult -> {
                    assertThat(finalResult.getResponseMessages())
                            .extracting(ModelMessage::getRole)
                            .containsExactly(ModelMessageRole.TOOL, ModelMessageRole.ASSISTANT);
                    assertThat(finalResult
                                    .getResponseMessages()
                                    .get(0)
                                    .getContent()
                                    .getFirst())
                            .satisfies(part -> {
                                assertThat(part.getType()).isEqualTo(PartType.TOOL_ERROR);
                                assertThat(part.getErrorText()).isEqualTo("Tool execution denied: No");
                            });
                    assertThat(finalResult
                                    .getResponseMessages()
                                    .get(1)
                                    .getContent()
                                    .getFirst()
                                    .getText())
                            .isEqualTo("Denied");
                })
                .verifyComplete();
    }

    @Test
    void streamText_emitsErrorPartWhenProviderDoesNotSupportTools() {
        var model = new LanguageModelImpl(mock(ChatModel.class), "simple") {
            @Override
            protected boolean supportsToolCalling() {
                return false;
            }
        };
        var request = GenerateTextRequest.builder()
                .prompt("Hello")
                .tools(List.of(ToolDefinition.builder().name("weather").build()))
                .build();

        StepVerifier.create(model.streamText(request).fullStream())
                .assertNext(part -> {
                    assertThat(part.getType()).isEqualTo(PartType.ERROR);
                    assertThat(part.getErrorText()).isEqualTo("Tool calling is not supported by provider type: simple");
                })
                .verifyComplete();
    }

    @Test
    void streamText_emitsToolErrorForFailedToolExecution() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(
                        Flux.just(toolCallResponse("call_1", "weather", "{}", 2, 3)),
                        Flux.just(chatResponse("Recovered.", "stop", 4, 5)));
        var model = new LanguageModelImpl(chatModel, "openai");

        var request = GenerateTextRequest.builder()
                .prompt("Weather in SF?")
                .tools(List.of(ToolDefinition.builder()
                        .name("weather")
                        .executor(
                                context -> reactor.core.publisher.Mono.error(new IllegalStateException("tool failed")))
                        .build()))
                .stopWhen(StopCondition.stepCountIs(2))
                .build();

        var result = model.streamText(request);

        StepVerifier.create(result.fullStream())
                .expectNextMatches(part -> PartType.START.equals(part.getType()))
                .expectNextMatches(part -> PartType.START_STEP.equals(part.getType()))
                .expectNextMatches(part -> PartType.TOOL_CALL.equals(part.getType()))
                .assertNext(part -> {
                    assertThat(part.getType()).isEqualTo(PartType.TOOL_ERROR);
                    assertThat(part.getErrorText()).isEqualTo("tool failed");
                })
                .expectNextMatches(part -> PartType.FINISH_STEP.equals(part.getType()))
                .expectNextMatches(part -> PartType.START_STEP.equals(part.getType()))
                .expectNextMatches(part -> PartType.TEXT_START.equals(part.getType()))
                .assertNext(part -> {
                    assertThat(part.getType()).isEqualTo(PartType.TEXT_DELTA);
                    assertThat(part.getDelta()).isEqualTo("Recovered.");
                })
                .expectNextMatches(part -> PartType.TEXT_END.equals(part.getType()))
                .expectNextMatches(part -> PartType.FINISH_STEP.equals(part.getType()))
                .expectNextMatches(part -> PartType.FINISH.equals(part.getType()))
                .verifyComplete();

        StepVerifier.create(result.result())
                .assertNext(finalResult -> {
                    assertThat(finalResult.getResponseMessages())
                            .extracting(ModelMessage::getRole)
                            .containsExactly(
                                    ModelMessageRole.ASSISTANT, ModelMessageRole.TOOL, ModelMessageRole.ASSISTANT);
                    assertThat(finalResult
                                    .getResponseMessages()
                                    .get(1)
                                    .getContent()
                                    .getFirst())
                            .satisfies(part -> {
                                assertThat(part.getType()).isEqualTo(PartType.TOOL_ERROR);
                                assertThat(part.getErrorText()).isEqualTo("tool failed");
                            });
                })
                .verifyComplete();
    }

    @Test
    void streamText_stopsWhenConditionRejectsNextStepAndEmitsAggregateUsage() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(Flux.just(toolCallResponse("call_1", "weather", "{}", 2, 3)));
        var model = new LanguageModelImpl(chatModel, "openai");

        var request = GenerateTextRequest.builder()
                .prompt("Weather in SF?")
                .tools(List.of(ToolDefinition.builder()
                        .name("weather")
                        .executor(context -> reactor.core.publisher.Mono.just(Map.of("temperature", 22)))
                        .build()))
                .stopWhen(StopCondition.stepCountIs(1))
                .build();

        StepVerifier.create(model.streamText(request).fullStream())
                .expectNextMatches(part -> PartType.START.equals(part.getType()))
                .expectNextMatches(part -> PartType.START_STEP.equals(part.getType()))
                .expectNextMatches(part -> PartType.TOOL_CALL.equals(part.getType()))
                .expectNextMatches(part -> PartType.TOOL_RESULT.equals(part.getType()))
                .assertNext(part -> {
                    assertThat(part.getType()).isEqualTo(PartType.FINISH_STEP);
                })
                .assertNext(part -> {
                    assertThat(part.getType()).isEqualTo(PartType.FINISH);
                    assertThat(part.getUsage().getInputTokens()).isEqualTo(2);
                    assertThat(part.getUsage().getOutputTokens()).isEqualTo(3);
                    assertThat(part.getUsage().getTotalTokens()).isEqualTo(5);
                })
                .verifyComplete();
    }

    @Test
    void generateText_mapsStructuredObjectOutput() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(
                        chatResponse("<think>Use JSON.</think>{\"name\":\"Halo\",\"labels\":[\"cms\"]}", "stop", 2, 4));
        var model = new LanguageModelImpl(chatModel, "openai");

        var request = GenerateTextRequest.builder()
                .prompt("Generate project info")
                .output(OutputSpec.object(Map.of(
                        "type", "object",
                        "properties",
                                Map.of(
                                        "name", Map.of("type", "string"),
                                        "labels", Map.of("type", "array", "items", Map.of("type", "string"))),
                        "required", List.of("name"))))
                .build();

        StepVerifier.create(model.generateText(request))
                .assertNext(result -> {
                    assertThat(result.getOutput()).isInstanceOf(Map.class);
                    assertThat((Map<String, Object>) result.getOutput()).containsEntry("name", "Halo");
                    assertThat(result.getOutputText()).isEqualTo("{\"name\":\"Halo\",\"labels\":[\"cms\"]}");
                    assertThat(result.getReasoningText()).isEqualTo("Use JSON.");
                    assertThat(result.getSteps().get(0).getOutput()).isEqualTo(result.getOutput());
                    assertThat(result.getContent())
                            .extracting("type")
                            .containsExactly(PartType.REASONING, PartType.TEXT);
                })
                .verifyComplete();
    }

    @Test
    void generateText_mapsStructuredArrayAndJsonOutput() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(
                        chatResponse("<think>Return array.</think>[{\"name\":\"Halo\"}]", "stop", 2, 4),
                        chatResponse("<reasoning>Return json.</reasoning>[\"alpha\",\"beta\"]", "stop", 2, 4));
        var model = new LanguageModelImpl(chatModel, "openai");

        StepVerifier.create(model.generateText(GenerateTextRequest.builder()
                        .prompt("Generate projects")
                        .output(OutputSpec.array(Map.of(
                                "type", "object",
                                "properties", Map.of("name", Map.of("type", "string")),
                                "required", List.of("name"))))
                        .build()))
                .assertNext(result -> {
                    assertThat(result.getOutput()).isInstanceOf(List.class);
                    assertThat((List<?>) result.getOutput()).hasSize(1);
                    assertThat(result.getReasoningText()).isEqualTo("Return array.");
                })
                .verifyComplete();

        StepVerifier.create(model.generateText(GenerateTextRequest.builder()
                        .prompt("Generate JSON")
                        .output(OutputSpec.json())
                        .build()))
                .assertNext(result -> {
                    assertThat(result.getOutput()).isEqualTo(List.of("alpha", "beta"));
                    assertThat(result.getReasoningText()).isEqualTo("Return json.");
                })
                .verifyComplete();
    }

    @Test
    void generateText_supportsStructuredOutputFromRecordClass() {
        var schema = OutputSpec.object(ProjectInfo.class).getSchema();

        assertThat(schema).containsEntry("type", "object");
        assertThat((Map<String, Object>) schema.get("properties")).containsKeys("name", "labels");
    }

    @Test
    void generateText_validatesChoiceOutput() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("<think>Pick one.</think>sunny", "stop", 2, 4));
        var model = new LanguageModelImpl(chatModel, "openai");

        var request = GenerateTextRequest.builder()
                .prompt("Classify weather")
                .output(OutputSpec.choice(List.of("sunny", "rainy")))
                .build();

        StepVerifier.create(model.generateText(request))
                .assertNext(result -> {
                    assertThat(result.getOutput()).isEqualTo("sunny");
                    assertThat(result.getReasoningText()).isEqualTo("Pick one.");
                })
                .verifyComplete();
    }

    @Test
    void generateText_keepsProviderMetadataProviderSpecific() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(chatResponse(
                        "Answer.",
                        "stop",
                        2,
                        4,
                        Map.of(
                                "native", "value",
                                "id", "metadata-id",
                                "model", "metadata-model",
                                "providerType", "metadata-provider",
                                "reasoning_content", "metadata reasoning")));
        var model = new LanguageModelImpl(chatModel, "openai");

        StepVerifier.create(model.generateText(
                        GenerateTextRequest.builder().prompt("Hi").build()))
                .assertNext(result -> {
                    assertThat(result.getProviderMetadata()).containsEntry("native", "value");
                    assertThat(result.getProviderMetadata())
                            .doesNotContainKeys("providerType", "id", "model", "reasoning_content", "reasoningContent");
                    assertThat(result.getResponse().getId()).isEqualTo("resp_1");
                    assertThat(result.getResponse().getModel()).isEqualTo("test-model");
                })
                .verifyComplete();
    }

    @Test
    void generateText_classifiesTokenLimitBeforeInvalidJson() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("", "length", 275, 500));
        var model = new LanguageModelImpl(chatModel, "openai");
        var request = structuredProjectRequest();

        StepVerifier.create(model.generateText(request))
                .expectErrorSatisfies(error -> {
                    assertThat(error).isInstanceOf(StructuredOutputTerminationException.class);
                    var termination = (StructuredOutputTerminationException) error;
                    assertThat(termination.getMessage()).contains("output token limit");
                    assertThat(termination.getFinishReason()).isEqualTo(FinishReason.LENGTH);
                    assertThat(termination.getRawFinishReason()).isEqualTo("length");
                    assertThat(termination.getOutputText()).isEmpty();
                    assertThat(termination.getStepIndex()).isZero();
                    assertThat(termination.getUsage().getOutputTokens()).isEqualTo(500);
                    assertThat(termination.getResponse().getId()).isEqualTo("resp_1");
                })
                .verify();
    }

    @Test
    void generateText_classifiesContentFilterBeforeInvalidJson() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("", "content_filter", 10, 1));
        var model = new LanguageModelImpl(chatModel, "openai");

        StepVerifier.create(model.generateText(structuredProjectRequest()))
                .expectErrorSatisfies(error -> {
                    assertThat(error).isInstanceOf(StructuredOutputTerminationException.class);
                    var termination = (StructuredOutputTerminationException) error;
                    assertThat(termination.getMessage()).contains("content filter");
                    assertThat(termination.getFinishReason()).isEqualTo(FinishReason.CONTENT_FILTER);
                    assertThat(termination.getRawFinishReason()).isEqualTo("content_filter");
                })
                .verify();
    }

    @Test
    void generateText_keepsOrdinaryValidationForNormalStop() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("", "stop", 10, 1));
        var model = new LanguageModelImpl(chatModel, "openai");

        StepVerifier.create(model.generateText(structuredProjectRequest()))
                .expectErrorSatisfies(error -> {
                    assertThat(error).isExactlyInstanceOf(StructuredOutputValidationException.class);
                    assertThat(error.getMessage()).contains("output is not valid JSON");
                })
                .verify();
    }

    @Test
    void generateText_acceptsValidStructuredOutputAtTokenLimit() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("{\"name\":\"Halo\"}", "length", 10, 10));
        var model = new LanguageModelImpl(chatModel, "openai");

        StepVerifier.create(model.generateText(structuredProjectRequest()))
                .assertNext(result -> {
                    assertThat(result.getOutput()).isEqualTo(Map.of("name", "Halo"));
                    assertThat(result.getFinishReason()).isEqualTo(FinishReason.LENGTH);
                    assertThat(result.getRawFinishReason()).isEqualTo("length");
                })
                .verifyComplete();
    }

    @Test
    void generateText_keepsPartialPlainTextAtTokenLimit() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("Partial answer", "length", 10, 10));
        var model = new LanguageModelImpl(chatModel, "openai");

        StepVerifier.create(model.generateText(
                        GenerateTextRequest.builder().prompt("Answer").build()))
                .assertNext(result -> {
                    assertThat(result.getText()).isEqualTo("Partial answer");
                    assertThat(result.getFinishReason()).isEqualTo(FinishReason.LENGTH);
                    assertThat(result.getRawFinishReason()).isEqualTo("length");
                })
                .verifyComplete();
    }

    @Test
    void generateText_failsWhenStructuredOutputIsInvalid() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("{\"age\":\"old\"}", "stop", 2, 4));
        var model = new LanguageModelImpl(chatModel, "openai");

        var request = GenerateTextRequest.builder()
                .prompt("Generate age")
                .output(OutputSpec.object(Map.of(
                        "type", "object",
                        "properties", Map.of("age", Map.of("type", "integer")),
                        "required", List.of("age"))))
                .build();

        StepVerifier.create(model.generateText(request))
                .expectErrorMessage("Structured output validation failed: $.age must be integer")
                .verify();
    }

    @Test
    void streamText_streamsStructuredOutputAsTextAndValidatesAtFinish() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(Flux.just(
                        chatResponse("{\"name\":\"Halo\"}", null, null, null), chatResponse("", "stop", 2, 4)));
        var model = new LanguageModelImpl(chatModel, "openai");

        var request = GenerateTextRequest.builder()
                .prompt("Generate project")
                .output(OutputSpec.object(Map.of(
                        "type", "object",
                        "properties", Map.of("name", Map.of("type", "string")),
                        "required", List.of("name"))))
                .build();

        StepVerifier.create(model.streamText(request).fullStream())
                .expectNextMatches(part -> PartType.START.equals(part.getType()))
                .expectNextMatches(part -> PartType.START_STEP.equals(part.getType()))
                .expectNextMatches(part -> PartType.TEXT_START.equals(part.getType()))
                .expectNextMatches(part -> PartType.TEXT_DELTA.equals(part.getType()))
                .expectNextMatches(part -> PartType.TEXT_END.equals(part.getType()))
                .assertNext(part -> {
                    assertThat(part.getType()).isEqualTo(PartType.FINISH_STEP);
                })
                .expectNextMatches(part -> PartType.FINISH.equals(part.getType()))
                .verifyComplete();
    }

    @Test
    void streamText_structuredValidationErrorFailsResultAndOutputWithContext() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(Flux.just(chatResponse("{}", null, null, null), chatResponse("", "stop", 2, 4)));
        var model = new LanguageModelImpl(chatModel, "openai");

        var request = GenerateTextRequest.builder()
                .prompt("Generate project")
                .output(OutputSpec.object(Map.of(
                        "type", "object",
                        "properties", Map.of("name", Map.of("type", "string")),
                        "required", List.of("name"))))
                .build();

        var result = model.streamText(request);

        StepVerifier.create(result.fullStream())
                .expectNextMatches(part -> PartType.START.equals(part.getType()))
                .expectNextMatches(part -> PartType.START_STEP.equals(part.getType()))
                .expectNextMatches(part -> PartType.TEXT_START.equals(part.getType()))
                .expectNextMatches(part -> PartType.TEXT_DELTA.equals(part.getType()))
                .expectNextMatches(part -> PartType.TEXT_END.equals(part.getType()))
                .assertNext(part -> {
                    assertThat(part.getType()).isEqualTo(PartType.ERROR);
                    assertThat(part.getErrorText()).contains("missing required field");
                    assertThat(part.getProviderMetadata()).containsEntry("validationPath", "$.name");
                })
                .verifyComplete();

        StepVerifier.create(result.result())
                .expectErrorSatisfies(this::assertStructuredStreamValidationError)
                .verify();
        StepVerifier.create(result.output())
                .expectErrorSatisfies(this::assertStructuredStreamValidationError)
                .verify();
    }

    @Test
    void streamText_preservesTokenLimitTerminationAcrossErrorAndResult() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(
                        Flux.just(chatResponse("{\"name\":", null, null, null), chatResponse("", "length", 275, 500)));
        var model = new LanguageModelImpl(chatModel, "openai");
        var result = model.streamText(structuredProjectRequest());

        StepVerifier.create(result.fullStream())
                .expectNextMatches(part -> PartType.START.equals(part.getType()))
                .expectNextMatches(part -> PartType.START_STEP.equals(part.getType()))
                .expectNextMatches(part -> PartType.TEXT_START.equals(part.getType()))
                .expectNextMatches(part -> PartType.TEXT_DELTA.equals(part.getType()))
                .expectNextMatches(part -> PartType.TEXT_END.equals(part.getType()))
                .assertNext(part -> {
                    assertThat(part.getType()).isEqualTo(PartType.ERROR);
                    assertThat(part.getErrorText()).contains("output token limit");
                    assertThat(part.getProviderMetadata())
                            .doesNotContainKey("exceptionType")
                            .containsEntry("finishReason", FinishReason.LENGTH)
                            .containsEntry("rawFinishReason", "length");
                })
                .verifyComplete();

        StepVerifier.create(result.result())
                .expectErrorSatisfies(this::assertTokenLimitTermination)
                .verify();
        StepVerifier.create(result.output())
                .expectErrorSatisfies(this::assertTokenLimitTermination)
                .verify();
    }

    @Test
    void generateText_parsesStructuredOutputFromFinalToolStepOnly() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(
                        toolCallResponse("call_1", "weather", "{\"location\":\"SF\"}", 2, 3),
                        chatResponse("{\"answer\":\"It is 22C\"}", "stop", 4, 5));
        var model = new LanguageModelImpl(chatModel, "openai");

        var request = GenerateTextRequest.builder()
                .prompt("Weather in SF?")
                .tools(List.of(ToolDefinition.builder()
                        .name("weather")
                        .inputSchema(Map.of("type", "object"))
                        .executor(context -> reactor.core.publisher.Mono.just(Map.of("temperature", 22)))
                        .build()))
                .stopWhen(StopCondition.stepCountIs(2))
                .output(OutputSpec.object(Map.of(
                        "type", "object",
                        "properties", Map.of("answer", Map.of("type", "string")),
                        "required", List.of("answer"))))
                .build();

        StepVerifier.create(model.generateText(request))
                .assertNext(result -> {
                    assertThat(result.getOutput()).isEqualTo(Map.of("answer", "It is 22C"));
                    assertThat(result.getSteps().get(0).getOutput()).isNull();
                    assertThat(result.getSteps().get(1).getOutput()).isEqualTo(result.getOutput());
                })
                .verifyComplete();
    }

    @Test
    void generateText_validatesToolInputAndOutputSchemas() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(toolCallResponse("call_1", "weather", "{\"location\":12}", 2, 3));
        var model = new LanguageModelImpl(chatModel, "openai");

        var request = GenerateTextRequest.builder()
                .prompt("Weather")
                .tools(List.of(ToolDefinition.builder()
                        .name("weather")
                        .inputSchema(Map.of(
                                "type", "object",
                                "properties", Map.of("location", Map.of("type", "string")),
                                "required", List.of("location")))
                        .executor(context -> reactor.core.publisher.Mono.just(Map.of("temperature", 22)))
                        .build()))
                .stopWhen(StopCondition.stepCountIs(2))
                .build();

        StepVerifier.create(model.generateText(request))
                .assertNext(result -> assertThat(result.getSteps().get(0).getToolErrors())
                        .singleElement()
                        .satisfies(error -> assertThat(error.getErrorText()).contains("location")))
                .verifyComplete();
    }

    @Test
    void generateText_recordsToolErrorWhenToolOutputSchemaFails() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(toolCallResponse("call_1", "weather", "{\"location\":\"SF\"}", 2, 3));
        var model = new LanguageModelImpl(chatModel, "openai");

        var request = GenerateTextRequest.builder()
                .prompt("Weather")
                .tools(List.of(ToolDefinition.builder()
                        .name("weather")
                        .inputSchema(Map.of(
                                "type", "object",
                                "properties", Map.of("location", Map.of("type", "string")),
                                "required", List.of("location")))
                        .outputSchema(Map.of(
                                "type", "object",
                                "properties", Map.of("temperature", Map.of("type", "integer")),
                                "required", List.of("temperature")))
                        .executor(context -> reactor.core.publisher.Mono.just(Map.of("temperature", "hot")))
                        .build()))
                .stopWhen(StopCondition.stepCountIs(2))
                .build();

        StepVerifier.create(model.generateText(request))
                .assertNext(result -> assertThat(result.getSteps().get(0).getToolErrors())
                        .singleElement()
                        .satisfies(error -> assertThat(error.getErrorText()).contains("temperature")))
                .verifyComplete();
    }

    @Test
    void streamText_recordsToolErrorForUnknownTool() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(
                        Flux.just(toolCallResponse("call_1", "unknown", "{}", 2, 3)),
                        Flux.just(chatResponse("Recovered.", "stop", 4, 5)));
        var model = new LanguageModelImpl(chatModel, "openai");

        var request = GenerateTextRequest.builder()
                .prompt("Use tool")
                .tools(List.of(ToolDefinition.builder()
                        .name("weather")
                        .executor(context -> reactor.core.publisher.Mono.just(Map.of()))
                        .build()))
                .stopWhen(StopCondition.stepCountIs(2))
                .build();

        StepVerifier.create(model.streamText(request).fullStream())
                .expectNextMatches(part -> PartType.START.equals(part.getType()))
                .expectNextMatches(part -> PartType.START_STEP.equals(part.getType()))
                .assertNext(part -> {
                    assertThat(part.getType()).isEqualTo(PartType.TOOL_INPUT_ERROR);
                    assertThat(part.getErrorText()).contains("Unknown tool");
                })
                .expectNextMatches(part -> PartType.FINISH_STEP.equals(part.getType()))
                .expectNextMatches(part -> PartType.START_STEP.equals(part.getType()))
                .expectNextMatches(part -> PartType.TEXT_START.equals(part.getType()))
                .assertNext(part -> {
                    assertThat(part.getType()).isEqualTo(PartType.TEXT_DELTA);
                    assertThat(part.getDelta()).isEqualTo("Recovered.");
                })
                .expectNextMatches(part -> PartType.TEXT_END.equals(part.getType()))
                .expectNextMatches(part -> PartType.FINISH_STEP.equals(part.getType()))
                .expectNextMatches(part -> PartType.FINISH.equals(part.getType()))
                .verifyComplete();

        verify(chatModel, times(2)).stream(any(Prompt.class));
    }

    @Test
    void streamText_repairsInvalidToolInputBeforeEmittingResultAndContinuing() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(
                        Flux.just(toolCallResponse("call_1", "weather", "{\"city\":\"SF\"}", 2, 3)),
                        Flux.just(chatResponse("It is 22C.", "stop", 4, 5)));
        var model = new LanguageModelImpl(chatModel, "openai");
        var repairs = new AtomicInteger();
        var executions = new AtomicInteger();

        var request = GenerateTextRequest.builder()
                .prompt("Weather in SF?")
                .tools(List.of(repairableWeatherTool(context -> {
                    executions.incrementAndGet();
                    return Mono.just(Map.of("temperature", 22));
                })))
                .toolCallRepair(context -> {
                    repairs.incrementAndGet();
                    return Mono.just(ToolCallRepairResult.repaired(ToolCall.builder()
                            .input(Map.of(
                                    "location", context.getToolCall().getInput().get("city")))
                            .build()));
                })
                .stopWhen(StopCondition.stepCountIs(2))
                .build();

        var stream = model.streamText(request);

        StepVerifier.create(stream.fullStream().collectList())
                .assertNext(parts -> {
                    assertThat(parts)
                            .extracting(TextStreamPart::getType)
                            .containsSubsequence(
                                    PartType.TOOL_CALL,
                                    PartType.TOOL_RESULT,
                                    PartType.FINISH_STEP,
                                    PartType.START_STEP,
                                    PartType.TEXT_DELTA);
                    assertThat(parts.stream()
                                    .filter(part -> PartType.TOOL_CALL.equals(part.getType()))
                                    .toList())
                            .singleElement()
                            .satisfies(part -> assertThat(part.getInput())
                                    .containsEntry("location", "SF")
                                    .doesNotContainKey("city"));
                    assertThat(parts.stream()
                                    .filter(part -> PartType.FINISH_STEP.equals(part.getType()))
                                    .findFirst()
                                    .orElseThrow()
                                    .getWarnings())
                            .extracting("code")
                            .contains("tool-call-repaired");
                })
                .verifyComplete();

        StepVerifier.create(stream.textStream().collectList())
                .assertNext(text -> assertThat(String.join("", text)).isEqualTo("It is 22C."))
                .verifyComplete();

        StepVerifier.create(stream.result())
                .assertNext(result -> {
                    assertThat(result.getText()).isEqualTo("It is 22C.");
                    assertThat(result.getToolCalls())
                            .singleElement()
                            .satisfies(call -> assertThat(call.getInput()).containsEntry("location", "SF"));
                    assertThat(result.getResponseMessages().stream()
                                    .flatMap(message -> message.getContent().stream())
                                    .filter(part -> PartType.TOOL_CALL.equals(part.getType()))
                                    .toList())
                            .singleElement()
                            .satisfies(part -> assertThat(part.getInput()).containsEntry("location", "SF"));
                })
                .verifyComplete();

        assertThat(repairs).hasValue(1);
        assertThat(executions).hasValue(1);
        verify(chatModel, times(2)).stream(any(Prompt.class));
    }

    @Test
    void streamText_composesAsyncToolExecutorOnNonBlockingThread() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(
                        Flux.just(toolCallResponse("call_1", "weather", "{\"location\":\"SF\"}", 2, 3)),
                        Flux.just(chatResponse("It is 22C.", "stop", 4, 5)));
        var model = new LanguageModelImpl(chatModel, "openai");

        var request = GenerateTextRequest.builder()
                .prompt("Weather in SF?")
                .tools(List.of(ToolDefinition.builder()
                        .name("weather")
                        .executor(context -> Mono.defer(() -> Mono.just(Map.of("temperature", 22))))
                        .build()))
                .stopWhen(StopCondition.stepCountIs(2))
                .build();

        StepVerifier.create(model.streamText(request)
                        .fullStream()
                        .subscribeOn(Schedulers.parallel())
                        .collectList())
                .assertNext(parts -> {
                    assertThat(parts)
                            .extracting(TextStreamPart::getType)
                            .containsSubsequence(
                                    PartType.TOOL_CALL,
                                    PartType.TOOL_RESULT,
                                    PartType.FINISH_STEP,
                                    PartType.START_STEP,
                                    PartType.TEXT_DELTA);
                    assertThat(parts.stream()
                                    .filter(part -> PartType.TOOL_RESULT.equals(part.getType()))
                                    .findFirst()
                                    .orElseThrow()
                                    .getResult())
                            .isEqualTo(Map.of("temperature", 22));
                })
                .verifyComplete();
    }

    @Test
    void streamText_composesAsyncToolRepairOnNonBlockingThread() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(
                        Flux.just(toolCallResponse("call_1", "weather", "{\"city\":\"SF\"}", 2, 3)),
                        Flux.just(chatResponse("It is 22C.", "stop", 4, 5)));
        var model = new LanguageModelImpl(chatModel, "openai");

        var request = GenerateTextRequest.builder()
                .prompt("Weather in SF?")
                .tools(List.of(repairableWeatherTool(context -> Mono.just(Map.of("temperature", 22)))))
                .toolCallRepair(context -> Mono.defer(() -> Mono.just(ToolCallRepairResult.repaired(ToolCall.builder()
                        .input(Map.of(
                                "location", context.getToolCall().getInput().get("city")))
                        .build()))))
                .stopWhen(StopCondition.stepCountIs(2))
                .build();

        StepVerifier.create(model.streamText(request)
                        .fullStream()
                        .subscribeOn(Schedulers.parallel())
                        .collectList())
                .assertNext(parts -> {
                    assertThat(parts)
                            .extracting(TextStreamPart::getType)
                            .containsSubsequence(PartType.TOOL_CALL, PartType.TOOL_RESULT);
                    assertThat(parts.stream()
                                    .filter(part -> PartType.TOOL_CALL.equals(part.getType()))
                                    .findFirst()
                                    .orElseThrow()
                                    .getInput())
                            .containsEntry("location", "SF")
                            .doesNotContainKey("city");
                    assertThat(parts.stream()
                                    .filter(part -> PartType.FINISH_STEP.equals(part.getType()))
                                    .findFirst()
                                    .orElseThrow()
                                    .getWarnings())
                            .extracting("code")
                            .contains("tool-call-repaired");
                })
                .verifyComplete();
    }

    @Test
    void streamText_failedRepairEmitsToolInputErrorWithoutToolCall() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(
                        Flux.just(toolCallResponse("call_1", "weather", "{\"city\":\"SF\"}", 2, 3)),
                        Flux.just(chatResponse("Recovered.", "stop", 4, 5)));
        var model = new LanguageModelImpl(chatModel, "openai");

        var request = GenerateTextRequest.builder()
                .prompt("Weather in SF?")
                .tools(List.of(repairableWeatherTool(context -> Mono.just(Map.of()))))
                .toolCallRepair(context -> Mono.just(ToolCallRepairResult.unrepaired()))
                .stopWhen(StopCondition.stepCountIs(2))
                .build();

        StepVerifier.create(model.streamText(request).fullStream().collectList())
                .assertNext(parts -> {
                    assertThat(parts)
                            .extracting(TextStreamPart::getType)
                            .contains(PartType.TOOL_INPUT_ERROR)
                            .doesNotContain(PartType.TOOL_CALL, PartType.TOOL_ERROR);
                    assertThat(parts.stream()
                                    .filter(part -> PartType.TOOL_INPUT_ERROR.equals(part.getType()))
                                    .findFirst()
                                    .orElseThrow()
                                    .getErrorText())
                            .contains("location");
                    assertThat(parts.stream()
                                    .filter(part -> PartType.FINISH_STEP.equals(part.getType()))
                                    .findFirst()
                                    .orElseThrow()
                                    .getWarnings())
                            .extracting("code")
                            .contains("tool-call-repair-failed");
                })
                .verifyComplete();

        verify(chatModel, times(2)).stream(any(Prompt.class));
    }

    @Test
    void streamText_returnsPendingExternalToolCallWhenToolHasNoExecutor() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(Flux.just(toolCallResponse("call_1", "weather", "{}", 2, 3)));
        var model = new LanguageModelImpl(chatModel, "openai");

        var request = GenerateTextRequest.builder()
                .prompt("Use tool")
                .tools(List.of(ToolDefinition.builder().name("weather").build()))
                .stopWhen(StopCondition.stepCountIs(2))
                .build();

        var result = model.streamText(request);

        StepVerifier.create(result.fullStream().collectList())
                .assertNext(parts -> {
                    assertThat(parts)
                            .extracting(TextStreamPart::getType)
                            .containsExactly(
                                    PartType.START,
                                    PartType.START_STEP,
                                    PartType.TOOL_CALL,
                                    PartType.FINISH_STEP,
                                    PartType.FINISH);
                    assertThat(parts)
                            .noneMatch(part -> PartType.TOOL_RESULT.equals(part.getType()))
                            .noneMatch(part -> PartType.TOOL_ERROR.equals(part.getType()));
                    var finishStep = parts.stream()
                            .filter(part -> PartType.FINISH_STEP.equals(part.getType()))
                            .findFirst()
                            .orElseThrow();
                    assertThat(finishStep.getWarnings()).extracting("code").contains("external-tool-pending");
                })
                .verifyComplete();

        StepVerifier.create(result.result())
                .assertNext(finalResult -> {
                    assertThat(finalResult.getToolCalls())
                            .singleElement()
                            .satisfies(call -> assertThat(call.getToolCallId()).isEqualTo("call_1"));
                    assertThat(finalResult.getToolResults()).isEmpty();
                    assertThat(finalResult.getToolErrors()).isEmpty();
                    assertThat(finalResult.getResponseMessages())
                            .singleElement()
                            .satisfies(message -> assertThat(message.getContent())
                                    .singleElement()
                                    .satisfies(
                                            part -> assertThat(part.getType()).isEqualTo(PartType.TOOL_CALL)));
                })
                .verifyComplete();

        StepVerifier.create(result.textStream()).verifyComplete();

        verify(chatModel).stream(any(Prompt.class));
    }

    @Test
    void streamText_executesServerToolInMixedExternalBatchWithoutContinuation() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(Flux.just(multiToolCallResponse(
                        List.of(
                                new AssistantMessage.ToolCall("call_1", "function", "weather", "{\"location\":\"SF\"}"),
                                new AssistantMessage.ToolCall("call_2", "function", "search", "{\"query\":\"Halo\"}")),
                        2,
                        3)));
        var model = new LanguageModelImpl(chatModel, "openai");
        var executions = new AtomicInteger();

        var request = GenerateTextRequest.builder()
                .prompt("Use tools")
                .tools(List.of(
                        ToolDefinition.builder()
                                .name("weather")
                                .executor(context -> {
                                    executions.incrementAndGet();
                                    return Mono.just(Map.of("temperature", 22));
                                })
                                .build(),
                        ToolDefinition.builder().name("search").build()))
                .stopWhen(StopCondition.stepCountIs(2))
                .build();
        var result = model.streamText(request);

        StepVerifier.create(result.fullStream().collectList())
                .assertNext(parts -> {
                    assertThat(parts)
                            .extracting(TextStreamPart::getType)
                            .containsExactly(
                                    PartType.START,
                                    PartType.START_STEP,
                                    PartType.TOOL_CALL,
                                    PartType.TOOL_CALL,
                                    PartType.TOOL_RESULT,
                                    PartType.FINISH_STEP,
                                    PartType.FINISH);
                    assertThat(parts.stream()
                                    .filter(part -> PartType.TOOL_RESULT.equals(part.getType()))
                                    .findFirst()
                                    .orElseThrow()
                                    .getToolCallId())
                            .isEqualTo("call_1");
                    assertThat(parts).noneMatch(part -> PartType.TOOL_ERROR.equals(part.getType()));
                    assertThat(parts.stream()
                                    .filter(part -> PartType.FINISH_STEP.equals(part.getType()))
                                    .findFirst()
                                    .orElseThrow()
                                    .getWarnings())
                            .extracting("code")
                            .contains("external-tool-pending");
                })
                .verifyComplete();

        StepVerifier.create(result.result())
                .assertNext(finalResult -> {
                    assertThat(finalResult.getToolCalls())
                            .extracting(ToolCall::getToolCallId)
                            .containsExactly("call_1", "call_2");
                    assertThat(finalResult.getToolResults())
                            .extracting(ToolResult::getToolCallId)
                            .containsExactly("call_1");
                    assertThat(finalResult.getToolErrors()).isEmpty();
                    assertThat(finalResult.getResponseMessages())
                            .extracting(ModelMessage::getRole)
                            .containsExactly(ModelMessageRole.ASSISTANT, ModelMessageRole.TOOL);
                    assertThat(finalResult.getResponseMessages().getFirst().getContent())
                            .extracting(ModelMessagePart::getToolCallId)
                            .containsExactly("call_1", "call_2");
                    assertThat(finalResult.getResponseMessages().getLast().getContent())
                            .extracting(ModelMessagePart::getToolCallId)
                            .containsExactly("call_1");
                })
                .verifyComplete();

        assertThat(executions).hasValue(1);
        verify(chatModel).stream(any(Prompt.class));
    }

    @Test
    void streamText_emitsServerToolErrorInMixedExternalBatch() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(Flux.just(multiToolCallResponse(
                        List.of(
                                new AssistantMessage.ToolCall("call_1", "function", "search", "{\"query\":\"Halo\"}"),
                                new AssistantMessage.ToolCall("call_2", "function", "unstable", "{}")),
                        2,
                        3)));
        var model = new LanguageModelImpl(chatModel, "openai");

        var request = GenerateTextRequest.builder()
                .prompt("Use tools")
                .tools(List.of(
                        ToolDefinition.builder().name("search").build(),
                        ToolDefinition.builder()
                                .name("unstable")
                                .executor(context -> Mono.error(new IllegalStateException("failed")))
                                .build()))
                .stopWhen(StopCondition.stepCountIs(2))
                .build();
        var result = model.streamText(request);

        StepVerifier.create(result.fullStream().collectList())
                .assertNext(parts -> {
                    assertThat(parts)
                            .extracting(TextStreamPart::getType)
                            .containsExactly(
                                    PartType.START,
                                    PartType.START_STEP,
                                    PartType.TOOL_CALL,
                                    PartType.TOOL_CALL,
                                    PartType.TOOL_ERROR,
                                    PartType.FINISH_STEP,
                                    PartType.FINISH);
                    var error = parts.stream()
                            .filter(part -> PartType.TOOL_ERROR.equals(part.getType()))
                            .findFirst()
                            .orElseThrow();
                    assertThat(error.getToolCallId()).isEqualTo("call_2");
                    assertThat(error.getErrorText()).contains("failed");
                })
                .verifyComplete();

        StepVerifier.create(result.result())
                .assertNext(finalResult -> {
                    assertThat(finalResult.getToolCalls())
                            .extracting(ToolCall::getToolCallId)
                            .containsExactly("call_1", "call_2");
                    assertThat(finalResult.getToolErrors())
                            .extracting(ToolError::getToolCallId)
                            .containsExactly("call_2");
                    assertThat(finalResult.getWarnings()).extracting("code").contains("external-tool-pending");
                })
                .verifyComplete();

        verify(chatModel).stream(any(Prompt.class));
    }

    @Test
    void streamText_continuesFromExternalToolResult() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.just(chatResponse("It is 22C.", "stop", 4, 5)));
        var model = new LanguageModelImpl(chatModel, "openai");

        var request = GenerateTextRequest.builder()
                .messages(List.of(
                        ModelMessage.user("Weather in SF?"),
                        externalToolCallMessage("call_1", "weather", Map.of("location", "SF")),
                        ModelMessage.tool(List.of(ModelMessagePart.toolResult(ToolResult.builder()
                                .toolCallId("call_1")
                                .toolName("weather")
                                .result(Map.of("temperature", 22))
                                .build())))))
                .tools(List.of(ToolDefinition.builder().name("weather").build()))
                .stopWhen(StopCondition.stepCountIs(2))
                .build();

        var result = model.streamText(request);

        StepVerifier.create(result.textStream()).expectNext("It is 22C.").verifyComplete();
        StepVerifier.create(result.result())
                .assertNext(finalResult -> {
                    assertThat(finalResult.getText()).isEqualTo("It is 22C.");
                    assertThat(finalResult.getResponseMessages())
                            .extracting(ModelMessage::getRole)
                            .containsExactly(ModelMessageRole.ASSISTANT);
                })
                .verifyComplete();

        verify(chatModel).stream(any(Prompt.class));
    }

    @Test
    void streamText_continuesFromExternalToolError() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(Flux.just(chatResponse("I could not get the weather.", "stop", 4, 5)));
        var model = new LanguageModelImpl(chatModel, "openai");

        var request = GenerateTextRequest.builder()
                .messages(List.of(
                        ModelMessage.user("Weather in SF?"),
                        externalToolCallMessage("call_1", "weather", Map.of("location", "SF")),
                        ModelMessage.tool(List.of(ModelMessagePart.toolError(ToolError.builder()
                                .toolCallId("call_1")
                                .toolName("weather")
                                .errorText("weather service unavailable")
                                .build())))))
                .tools(List.of(ToolDefinition.builder().name("weather").build()))
                .stopWhen(StopCondition.stepCountIs(2))
                .build();

        var result = model.streamText(request);

        StepVerifier.create(result.fullStream())
                .expectNextMatches(part -> PartType.START.equals(part.getType()))
                .expectNextMatches(part -> PartType.START_STEP.equals(part.getType()))
                .expectNextMatches(part -> PartType.TEXT_START.equals(part.getType()))
                .expectNextMatches(part -> PartType.TEXT_DELTA.equals(part.getType()))
                .expectNextMatches(part -> PartType.TEXT_END.equals(part.getType()))
                .expectNextMatches(part -> PartType.FINISH_STEP.equals(part.getType()))
                .expectNextMatches(part -> PartType.FINISH.equals(part.getType()))
                .verifyComplete();

        verify(chatModel).stream(any(Prompt.class));
    }

    @Test
    void streamText_preservesReasoningWhenContinuingAfterToolCall() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(
                        Flux.just(reasoningToolCallResponse(
                                "call_1", "weather", "{\"location\":\"SF\"}", "Need weather data.", 2, 3)),
                        Flux.just(chatResponse("It is 22C.", "stop", 4, 5)));
        var model = new LanguageModelImpl(chatModel, "deepseek", reasoningToolProviderOptions());

        var request = GenerateTextRequest.builder()
                .prompt("Weather in SF?")
                .tools(List.of(ToolDefinition.builder()
                        .name("weather")
                        .executor(context -> reactor.core.publisher.Mono.just(Map.of("temperature", 22)))
                        .build()))
                .stopWhen(StopCondition.stepCountIs(2))
                .build();

        var stream = model.streamText(request);

        StepVerifier.create(stream.fullStream())
                .expectNextMatches(part -> PartType.START.equals(part.getType()))
                .expectNextMatches(part -> PartType.START_STEP.equals(part.getType()))
                .expectNextMatches(part -> PartType.REASONING_START.equals(part.getType()))
                .assertNext(part -> {
                    assertThat(part.getType()).isEqualTo(PartType.REASONING_DELTA);
                    assertThat(part.getDelta()).isEqualTo("Need weather data.");
                })
                .expectNextMatches(part -> PartType.REASONING_END.equals(part.getType()))
                .expectNextMatches(part -> PartType.TOOL_CALL.equals(part.getType()))
                .expectNextMatches(part -> PartType.TOOL_RESULT.equals(part.getType()))
                .expectNextMatches(part -> PartType.FINISH_STEP.equals(part.getType()))
                .expectNextMatches(part -> PartType.START_STEP.equals(part.getType()))
                .expectNextMatches(part -> PartType.TEXT_START.equals(part.getType()))
                .expectNextMatches(part -> PartType.TEXT_DELTA.equals(part.getType()))
                .expectNextMatches(part -> PartType.TEXT_END.equals(part.getType()))
                .expectNextMatches(part -> PartType.FINISH_STEP.equals(part.getType()))
                .expectNextMatches(part -> PartType.FINISH.equals(part.getType()))
                .verifyComplete();

        assertNoOverlappingStreamBlocks(stream.fullStream().collectList().block());

        var captor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel, times(2)).stream(captor.capture());
        assertThat(captor.getAllValues().get(1).getInstructions())
                .filteredOn(
                        message -> "assistant".equals(message.getMessageType().getValue()))
                .singleElement()
                .satisfies(message ->
                        assertThat(message.getMetadata()).containsEntry("reasoningContent", "Need weather data."));
    }

    @Test
    void generateText_invokesLifecycleCallbacksForMultiStepToolCall() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(
                        toolCallResponse("call_1", "weather", "{\"location\":\"SF\"}", 2, 3),
                        chatResponse("It is 22C.", "stop", 4, 5));
        var model = new LanguageModelImpl(chatModel, "openai");
        var events = new ArrayList<String>();

        var request = GenerateTextRequest.builder()
                .prompt("Weather in SF?")
                .metadata(Map.of("requestId", "req-1"))
                .tools(List.of(ToolDefinition.builder()
                        .name("weather")
                        .executor(context -> Mono.just(Map.of("temperature", 22)))
                        .build()))
                .stopWhen(StopCondition.stepCountIs(2))
                .lifecycle(new GenerationLifecycle() {
                    @Override
                    public Mono<Void> onStart(run.halo.aifoundation.lifecycle.GenerationStartEvent event) {
                        events.add("start:" + event.getMetadata().get("requestId"));
                        return Mono.empty();
                    }

                    @Override
                    public Mono<Void> onStepStart(GenerationStepStartEvent event) {
                        events.add("step-start:" + event.getStepIndex());
                        return Mono.empty();
                    }

                    @Override
                    public Mono<Void> onToolCallStart(GenerationToolCallStartEvent event) {
                        events.add("tool-start:" + event.getToolName());
                        return Mono.empty();
                    }

                    @Override
                    public Mono<Void> onToolCallFinish(GenerationToolCallFinishEvent event) {
                        events.add("tool-finish:" + event.getToolName());
                        assertThat(event.getDuration()).isNotNull();
                        return Mono.empty();
                    }

                    @Override
                    public Mono<Void> onStepFinish(GenerationStepFinishEvent event) {
                        events.add("step-finish:" + event.getStepIndex());
                        return Mono.empty();
                    }

                    @Override
                    public Mono<Void> onFinish(run.halo.aifoundation.lifecycle.GenerationFinishEvent event) {
                        events.add("finish:" + event.getResult().getText());
                        return Mono.empty();
                    }
                })
                .build();

        StepVerifier.create(model.generateText(request))
                .assertNext(result -> assertThat(result.getText()).isEqualTo("It is 22C."))
                .verifyComplete();

        assertThat(events)
                .containsExactly(
                        "start:req-1",
                        "step-start:0",
                        "tool-start:weather",
                        "tool-finish:weather",
                        "step-finish:0",
                        "step-start:1",
                        "step-finish:1",
                        "finish:It is 22C.");
    }

    @Test
    void streamText_invokesLifecycleOnceAcrossMultipleProjections() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.just(chatResponse("Done", "stop", 3, 5)));
        var model = new LanguageModelImpl(chatModel, "openai");
        var starts = new AtomicInteger();

        var request = GenerateTextRequest.builder()
                .prompt("Hello")
                .lifecycle(new GenerationLifecycle() {
                    @Override
                    public Mono<Void> onStart(run.halo.aifoundation.lifecycle.GenerationStartEvent event) {
                        starts.incrementAndGet();
                        return Mono.empty();
                    }
                })
                .build();

        var stream = model.streamText(request);

        StepVerifier.create(stream.textStream()).expectNext("Done").verifyComplete();
        StepVerifier.create(stream.result())
                .assertNext(result -> {
                    assertThat(result.getText()).isEqualTo("Done");
                    assertThat(result.getResponseMessages()).singleElement().satisfies(message -> {
                        assertThat(message.getRole()).isEqualTo(ModelMessageRole.ASSISTANT);
                        assertThat(message.getContent().getFirst().getText()).isEqualTo("Done");
                    });
                })
                .verifyComplete();

        assertThat(starts).hasValue(1);
        verify(chatModel).stream(any(Prompt.class));
    }

    @Test
    void streamTextIsLazyAndReplaysTypedCancellationAfterLastSubscriberLeaves() {
        var chatModel = mock(ChatModel.class);
        var providerCancelled = new AtomicBoolean();
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(Flux.<ChatResponse>never().doOnCancel(() -> providerCancelled.set(true)));
        var model = new LanguageModelImpl(chatModel, "openai");
        var stream =
                model.streamText(GenerateTextRequest.builder().prompt("Hello").build());

        verify(chatModel, times(0)).stream(any(Prompt.class));
        var observed = new ArrayList<TextStreamPart>();
        Disposable subscription = stream.fullStream().subscribe(observed::add);
        assertThat(observed).extracting(TextStreamPart::getType).containsExactly(PartType.START, PartType.START_STEP);
        subscription.dispose();

        assertThat(providerCancelled).isTrue();
        StepVerifier.create(stream.fullStream().collectList())
                .assertNext(parts -> {
                    assertThat(parts).startsWith(observed.toArray(TextStreamPart[]::new));
                    assertThat(parts.getLast().getType()).isEqualTo(PartType.ERROR);
                    assertThat(parts.getLast().getProviderMetadata()).isNullOrEmpty();
                })
                .verifyComplete();
        StepVerifier.create(stream.result())
                .expectError(AiGenerationCancelledException.class)
                .verify();
        verify(chatModel).stream(any(Prompt.class));
    }

    @Test
    void streamTextResultPreservesTypedTimeoutWithoutMetadataDispatch() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.never());
        var model = new LanguageModelImpl(chatModel, "openai");
        var stream = model.streamText(GenerateTextRequest.builder()
                .prompt("Hello")
                .timeouts(GenerationTimeouts.builder()
                        .stepTimeout(Duration.ofMillis(25))
                        .build())
                .build());

        StepVerifier.create(stream.result())
                .expectError(AiGenerationTimeoutException.class)
                .verify();
    }

    @Test
    void streamText_composesAsyncLifecycleCallbacksOnNonBlockingThread() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.stream(any(Prompt.class)))
                .thenReturn(
                        Flux.just(toolCallResponse("call_1", "weather", "{\"location\":\"SF\"}", 2, 3)),
                        Flux.just(chatResponse("It is 22C.", "stop", 4, 5)));
        var model = new LanguageModelImpl(chatModel, "openai");
        var events = new ArrayList<String>();

        var request = GenerateTextRequest.builder()
                .prompt("Weather in SF?")
                .tools(List.of(ToolDefinition.builder()
                        .name("weather")
                        .executor(context -> Mono.just(Map.of("temperature", 22)))
                        .build()))
                .stopWhen(StopCondition.stepCountIs(2))
                .lifecycle(new GenerationLifecycle() {
                    @Override
                    public Mono<Void> onToolCallStart(GenerationToolCallStartEvent event) {
                        return Mono.defer(() -> {
                            events.add("tool-start:" + event.getToolName());
                            return Mono.empty();
                        });
                    }

                    @Override
                    public Mono<Void> onToolCallFinish(GenerationToolCallFinishEvent event) {
                        return Mono.defer(() -> {
                            events.add("tool-finish:" + event.getToolName());
                            return Mono.empty();
                        });
                    }
                })
                .build();

        StepVerifier.create(model.streamText(request)
                        .fullStream()
                        .subscribeOn(Schedulers.parallel())
                        .collectList())
                .assertNext(parts -> assertThat(parts)
                        .extracting(TextStreamPart::getType)
                        .containsSubsequence(PartType.TOOL_CALL, PartType.TOOL_RESULT))
                .verifyComplete();

        assertThat(events).containsExactly("tool-start:weather", "tool-finish:weather");
    }

    @Test
    void generateText_capturesCallbackFailureAsWarning() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class))).thenReturn(chatResponse("Done", "stop", 3, 5));
        var model = new LanguageModelImpl(chatModel, "openai");

        var request = GenerateTextRequest.builder()
                .prompt("Hello")
                .lifecycle(new GenerationLifecycle() {
                    @Override
                    public Mono<Void> onStepStart(GenerationStepStartEvent event) {
                        return Mono.error(new IllegalStateException("callback unavailable"));
                    }
                })
                .build();

        StepVerifier.create(model.generateText(request))
                .assertNext(result -> assertThat(result.getWarnings()).anySatisfy(warning -> {
                    assertThat(warning.getCode()).isEqualTo("lifecycle-callback-failed");
                    assertThat(warning.getMessage()).contains("onStepStart");
                }))
                .verifyComplete();
    }

    @Test
    void generateText_failsBeforeProviderWhenCancelled() {
        var chatModel = mock(ChatModel.class);
        var model = new LanguageModelImpl(chatModel, "openai");
        var source = new CancellationSource();
        source.cancel();

        var request = GenerateTextRequest.builder()
                .prompt("Hello")
                .cancellationToken(source.token())
                .build();

        StepVerifier.create(model.generateText(request))
                .expectError(AiGenerationCancelledException.class)
                .verify();

        verify(chatModel, times(0)).call(any(Prompt.class));
    }

    @Test
    void generateText_recordsToolTimeoutAsToolError() {
        var chatModel = mock(ChatModel.class);
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(toolCallResponse("call_1", "slow", "{}", 2, 3), chatResponse("Recovered.", "stop", 4, 5));
        var model = new LanguageModelImpl(chatModel, "openai");

        var request = GenerateTextRequest.builder()
                .prompt("Call slow")
                .tools(List.of(ToolDefinition.builder()
                        .name("slow")
                        .executor(context -> Mono.never())
                        .build()))
                .stopWhen(StopCondition.stepCountIs(2))
                .timeouts(GenerationTimeouts.builder()
                        .toolTimeout(Duration.ofMillis(20))
                        .build())
                .build();

        StepVerifier.create(model.generateText(request))
                .assertNext(result -> {
                    assertThat(result.getSteps()).hasSize(2);
                    assertThat(result.getText()).isEqualTo("Recovered.");
                    assertThat(result.getToolErrors())
                            .singleElement()
                            .satisfies(error -> assertThat(error.getErrorText()).contains("tool timed out"));
                })
                .verifyComplete();
    }

    private ChatResponse chatResponse(
            String text, String finishReason, Integer promptTokens, Integer completionTokens) {
        return chatResponse(text, finishReason, promptTokens, completionTokens, Map.of());
    }

    private GenerateTextRequest requestWithPreparedSettings(StopCondition stopWhen) {
        return GenerateTextRequest.builder()
                .prompt("Hello")
                .tools(List.of(ToolDefinition.builder()
                        .name("weather")
                        .executor(context -> Mono.just(Map.of("temperature", 22)))
                        .build()))
                .stopWhen(stopWhen)
                .prepareStep(context -> PreparedStep.builder()
                        .maxOutputTokens(256)
                        .temperature(0.4)
                        .topP(0.8)
                        .topK(20)
                        .minP(0.05)
                        .presencePenalty(0.1)
                        .frequencyPenalty(0.2)
                        .repetitionPenalty(1.1)
                        .logprobs(true)
                        .topLogprobs(2)
                        .parallelToolCalls(false)
                        .stopSequences(List.of("END"))
                        .seed(7)
                        .maxRetries(0)
                        .build())
                .build();
    }

    private void assertPreparedSettings(StepContext context) {
        assertThat(context).isNotNull();
        assertThat(context.getMaxOutputTokens()).isEqualTo(256);
        assertThat(context.getTemperature()).isEqualTo(0.4);
        assertThat(context.getTopP()).isEqualTo(0.8);
        assertThat(context.getTopK()).isEqualTo(20);
        assertThat(context.getMinP()).isEqualTo(0.05);
        assertThat(context.getPresencePenalty()).isEqualTo(0.1);
        assertThat(context.getFrequencyPenalty()).isEqualTo(0.2);
        assertThat(context.getRepetitionPenalty()).isEqualTo(1.1);
        assertThat(context.getLogprobs()).isTrue();
        assertThat(context.getTopLogprobs()).isEqualTo(2);
        assertThat(context.getParallelToolCalls()).isFalse();
        assertThat(context.getStopSequences()).containsExactly("END");
        assertThat(context.getSeed()).isEqualTo(7);
        assertThat(context.getMaxRetries()).isZero();
    }

    private LanguageModelImpl languageModelWithCapabilities(
            ChatModel chatModel, LanguageCapability languageCapability) {
        return languageModelWithCapabilities(
                chatModel, "openai", LanguageModelProviderOptions.defaults(), languageCapability);
    }

    private LanguageModelImpl languageModelWithCapabilities(
            ChatModel chatModel,
            String providerType,
            LanguageModelProviderOptions providerOptions,
            LanguageCapability languageCapability) {
        var context = run.halo.aifoundation.service.model.ModelRuntimeContext.unresolved(
                providerType,
                "gpt-4o",
                "vision-model",
                "openai-provider",
                run.halo.aifoundation.provider.mapping.RuntimeParameterMappings.empty());
        var configuration = new LanguageModelRuntimeConfiguration(
                context, providerOptions, ModelCapabilities.language(languageCapability));
        return new LanguageModelImpl(
                chatModel,
                LanguageModelRuntimeComposition.create(
                        configuration,
                        new LanguageModelRuntimeSupport(),
                        new MediaResourcePolicy(),
                        new ModelCapabilityMatcher()));
    }

    private ToolDefinition repairableWeatherTool(ToolExecutor executor) {
        return ToolDefinition.builder()
                .name("weather")
                .description("Get weather")
                .inputSchema(weatherInputSchema())
                .executor(executor)
                .build();
    }

    private Map<String, Object> weatherInputSchema() {
        return Map.of(
                "type", "object",
                "properties", Map.of("location", Map.of("type", "string")),
                "required", List.of("location"));
    }

    private ChatResponse reasoningResponse(
            String reasoning,
            String text,
            String finishReason,
            Integer promptTokens,
            Integer completionTokens,
            Integer reasoningTokens) {
        var generationMetadata =
                ChatGenerationMetadata.builder().finishReason(finishReason).build();
        var metadataBuilder =
                ChatResponseMetadata.builder().id("resp_reasoning").model("test-model");
        if (promptTokens != null || completionTokens != null || reasoningTokens != null) {
            var nativeUsage = new NativeUsage(new NativeCompletionTokenDetails(reasoningTokens));
            var totalTokens = promptTokens != null && completionTokens != null ? promptTokens + completionTokens : null;
            metadataBuilder.usage(new DefaultUsage(promptTokens, completionTokens, totalTokens, nativeUsage));
        }
        var output = AssistantMessage.builder()
                .content(text)
                .properties(Map.of("reasoningContent", reasoning))
                .build();
        return new ChatResponse(List.of(new Generation(output, generationMetadata)), metadataBuilder.build());
    }

    private ChatResponse deepSeekReasoningResponse(String reasoning, String text, String finishReason) {
        var generationMetadata =
                ChatGenerationMetadata.builder().finishReason(finishReason).build();
        var output = AssistantMessage.builder()
                .content(text)
                .properties(Map.of("reasoningContent", reasoning))
                .build();
        return new ChatResponse(
                List.of(new Generation(output, generationMetadata)),
                ChatResponseMetadata.builder()
                        .id("resp_deepseek_reasoning")
                        .model("deepseek-reasoner")
                        .build());
    }

    private ChatResponse assistantResponse(
            String text,
            Map<String, Object> properties,
            String finishReason,
            Integer promptTokens,
            Integer completionTokens) {
        var generationMetadata =
                ChatGenerationMetadata.builder().finishReason(finishReason).build();
        var metadataBuilder = ChatResponseMetadata.builder().id("resp_1").model("test-model");
        if (promptTokens != null || completionTokens != null) {
            metadataBuilder.usage(new DefaultUsage(promptTokens, completionTokens));
        }
        var output =
                AssistantMessage.builder().content(text).properties(properties).build();
        return new ChatResponse(List.of(new Generation(output, generationMetadata)), metadataBuilder.build());
    }

    private ChatResponse chatResponse(
            String text,
            String finishReason,
            Integer promptTokens,
            Integer completionTokens,
            Map<String, Object> metadata) {
        var generationMetadata =
                ChatGenerationMetadata.builder().finishReason(finishReason).build();
        var metadataBuilder =
                ChatResponseMetadata.builder().id("resp_1").model("test-model").metadata(metadata);
        if (promptTokens != null || completionTokens != null) {
            metadataBuilder.usage(new DefaultUsage(promptTokens, completionTokens));
        }
        return new ChatResponse(
                List.of(new Generation(new AssistantMessage(text), generationMetadata)), metadataBuilder.build());
    }

    private ChatResponse toolCallResponse(
            String id, String name, String arguments, Integer promptTokens, Integer completionTokens) {
        var generationMetadata =
                ChatGenerationMetadata.builder().finishReason("tool_calls").build();
        var output = AssistantMessage.builder()
                .content("")
                .toolCalls(List.of(new AssistantMessage.ToolCall(id, "function", name, arguments)))
                .build();
        var metadataBuilder = ChatResponseMetadata.builder().id("resp_tool").model("test-model");
        if (promptTokens != null || completionTokens != null) {
            metadataBuilder.usage(new DefaultUsage(promptTokens, completionTokens));
        }
        return new ChatResponse(List.of(new Generation(output, generationMetadata)), metadataBuilder.build());
    }

    private ChatResponse multiToolCallResponse(
            List<AssistantMessage.ToolCall> toolCalls, Integer promptTokens, Integer completionTokens) {
        var generationMetadata =
                ChatGenerationMetadata.builder().finishReason("tool_calls").build();
        var output = AssistantMessage.builder().content("").toolCalls(toolCalls).build();
        var metadataBuilder = ChatResponseMetadata.builder().id("resp_tool").model("test-model");
        if (promptTokens != null || completionTokens != null) {
            metadataBuilder.usage(new DefaultUsage(promptTokens, completionTokens));
        }
        return new ChatResponse(List.of(new Generation(output, generationMetadata)), metadataBuilder.build());
    }

    private ModelMessage externalToolCallMessage(String id, String name, Map<String, Object> input) {
        return ModelMessage.assistant(List.of(ModelMessagePart.toolCall(
                ToolCall.builder().toolCallId(id).toolName(name).input(input).build())));
    }

    private List<ModelMessage> approvalMessages(boolean approved, String reason) {
        var approvalRequest = ToolApprovalRequest.builder()
                .approvalId("approval_call_1")
                .toolCallId("call_1")
                .toolName("run")
                .input(Map.of("command", "rm file"))
                .stepIndex(0)
                .providerMetadata(Map.of())
                .build();
        var approvalResponse = ToolApprovalResponse.builder()
                .approvalId("approval_call_1")
                .toolCallId("call_1")
                .toolName("run")
                .approved(approved)
                .reason(reason)
                .build();
        return List.of(
                ModelMessage.user("Remove file"),
                ModelMessage.assistant(List.of(
                        ModelMessagePart.toolCall(run.halo.aifoundation.tool.ToolCall.builder()
                                .toolCallId("call_1")
                                .toolName("run")
                                .input(Map.of("command", "rm file"))
                                .build()),
                        ModelMessagePart.toolApprovalRequest(approvalRequest))),
                ModelMessage.tool(List.of(ModelMessagePart.toolApprovalResponse(approvalResponse))));
    }

    private ChatResponse reasoningToolCallResponse(
            String id,
            String name,
            String arguments,
            String reasoning,
            Integer promptTokens,
            Integer completionTokens) {
        var generationMetadata =
                ChatGenerationMetadata.builder().finishReason("tool_calls").build();
        var output = AssistantMessage.builder()
                .content("")
                .properties(Map.of("reasoningContent", reasoning))
                .toolCalls(List.of(new AssistantMessage.ToolCall(id, "function", name, arguments)))
                .build();
        var metadataBuilder = ChatResponseMetadata.builder().id("resp_tool").model("test-model");
        if (promptTokens != null || completionTokens != null) {
            metadataBuilder.usage(new DefaultUsage(promptTokens, completionTokens));
        }
        return new ChatResponse(List.of(new Generation(output, generationMetadata)), metadataBuilder.build());
    }

    private LanguageModelProviderOptions reasoningToolProviderOptions() {
        return LanguageModelProviderOptions.builder()
                .reasoningHistorySupported(true)
                .streamToolCallsForReasoning(true)
                .requestHeadersSupported(true)
                .seedSupported(true)
                .toolCallingChatOptionsFactory((request, toolCallbacks, toolNames) -> {
                    var builder = ChatCompletionsOptions.builder()
                            .temperature(request.getTemperature())
                            .maxTokens(request.getMaxOutputTokens())
                            .topP(request.getTopP())
                            .presencePenalty(request.getPresencePenalty())
                            .frequencyPenalty(request.getFrequencyPenalty())
                            .stop(request.getStopSequences())
                            .toolCallbacks(toolCallbacks);
                    return builder.build();
                })
                .build();
    }

    public record NativeUsage(NativeCompletionTokenDetails completionTokenDetails) {}

    public record NativeCompletionTokenDetails(Integer reasoningTokens) {}

    private GenerateTextRequest structuredProjectRequest() {
        return GenerateTextRequest.builder()
                .prompt("Generate project")
                .output(OutputSpec.object(Map.of(
                        "type", "object",
                        "properties", Map.of("name", Map.of("type", "string")),
                        "required", List.of("name"))))
                .build();
    }

    private void assertTokenLimitTermination(Throwable error) {
        assertThat(error).isInstanceOf(StructuredOutputTerminationException.class);
        var termination = (StructuredOutputTerminationException) error;
        assertThat(termination.getMessage()).contains("output token limit");
        assertThat(termination.getFinishReason()).isEqualTo(FinishReason.LENGTH);
        assertThat(termination.getRawFinishReason()).isEqualTo("length");
        assertThat(termination.getOutputText()).isEqualTo("{\"name\":");
        assertThat(termination.getStepIndex()).isZero();
        assertThat(termination.getUsage().getOutputTokens()).isEqualTo(500);
        assertThat(termination.getResponse()).isNotNull();
    }

    private void assertStructuredStreamValidationError(Throwable error) {
        assertThat(error).isInstanceOf(StructuredOutputValidationException.class);
        var validationError = (StructuredOutputValidationException) error;
        assertThat(validationError.getOutputType()).isEqualTo(run.halo.aifoundation.schema.OutputType.OBJECT);
        assertThat(validationError.getOutputText()).isEqualTo("{}");
        assertThat(validationError.getValidationPath()).isEqualTo("$.name");
        assertThat(validationError.getStepIndex()).isZero();
        assertThat(validationError.getUsage().getTotalTokens()).isEqualTo(6);
        assertThat(validationError.getResponse()).isNotNull();
    }

    private void assertNoOverlappingStreamBlocks(List<TextStreamPart> parts) {
        String activeBlock = null;
        for (var part : parts) {
            switch (part.getType()) {
                case PartType.TEXT_START -> {
                    assertThat(activeBlock)
                            .as("text-start must not open while another stream block is active")
                            .isNull();
                    activeBlock = PartType.TEXT_START;
                }
                case PartType.TEXT_END -> {
                    assertThat(activeBlock)
                            .as("text-end must close an active text block")
                            .isEqualTo(PartType.TEXT_START);
                    activeBlock = null;
                }
                case PartType.REASONING_START -> {
                    assertThat(activeBlock)
                            .as("reasoning-start must not open while another stream block is active")
                            .isNull();
                    activeBlock = PartType.REASONING_START;
                }
                case PartType.REASONING_END -> {
                    assertThat(activeBlock)
                            .as("reasoning-end must close an active reasoning block")
                            .isEqualTo(PartType.REASONING_START);
                    activeBlock = null;
                }
                default -> {}
            }
        }
        assertThat(activeBlock).as("stream block must be closed").isNull();
    }

    private record ProjectInfo(String name, List<String> labels) {}
}
