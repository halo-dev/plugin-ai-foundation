package run.halo.aifoundation.service.language;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.util.retry.Retry;
import run.halo.aifoundation.chat.FinishReason;
import run.halo.aifoundation.chat.GenerateTextRequest;
import run.halo.aifoundation.chat.GenerateTextResult;
import run.halo.aifoundation.chat.GenerationRequestMetadata;
import run.halo.aifoundation.chat.GenerationResponseMetadata;
import run.halo.aifoundation.chat.GenerationStep;
import run.halo.aifoundation.chat.GenerationWarning;
import run.halo.aifoundation.chat.LanguageModel;
import run.halo.aifoundation.chat.LanguageModelCapabilities;
import run.halo.aifoundation.chat.LanguageModelUsage;
import run.halo.aifoundation.chat.PreparedStep;
import run.halo.aifoundation.chat.ReasoningOptions;
import run.halo.aifoundation.chat.StepContext;
import run.halo.aifoundation.chat.StopCondition;
import run.halo.aifoundation.chat.StreamTextResult;
import run.halo.aifoundation.diagnostics.AiFoundationDiagnostics;
import run.halo.aifoundation.exception.AiGenerationCancelledException;
import run.halo.aifoundation.exception.AiGenerationTimeoutException;
import run.halo.aifoundation.exception.InvalidMediaContentException;
import run.halo.aifoundation.exception.MediaContentTooLargeException;
import run.halo.aifoundation.exception.ProviderApiException;
import run.halo.aifoundation.exception.StructuredOutputSchemaException;
import run.halo.aifoundation.exception.StructuredOutputTerminationException;
import run.halo.aifoundation.exception.StructuredOutputValidationException;
import run.halo.aifoundation.exception.UnsupportedModelCapabilityException;
import run.halo.aifoundation.extension.ModelParameterMappings;
import run.halo.aifoundation.message.ModelMessage;
import run.halo.aifoundation.message.ModelMessagePart;
import run.halo.aifoundation.message.ModelMessageRole;
import run.halo.aifoundation.part.GenerationContentPart;
import run.halo.aifoundation.part.PartType;
import run.halo.aifoundation.part.ReasoningPart;
import run.halo.aifoundation.part.TextStreamPart;
import run.halo.aifoundation.provider.mapping.EffectiveParameterMappings;
import run.halo.aifoundation.provider.mapping.ModelParameter;
import run.halo.aifoundation.provider.mapping.ParameterMappingTarget;
import run.halo.aifoundation.provider.mapping.RuntimeParameterMappings;
import run.halo.aifoundation.provider.ollama.OllamaChatOptions;
import run.halo.aifoundation.provider.protocol.chatcompletions.ChatCompletionsOptions;
import run.halo.aifoundation.provider.support.AdapterProtocol;
import run.halo.aifoundation.provider.support.LanguageModelProviderOptions;
import run.halo.aifoundation.provider.support.ProviderOptionMapMerger;
import run.halo.aifoundation.provider.support.StructuredOutputSupport;
import run.halo.aifoundation.provider.transport.ProviderHttpException;
import run.halo.aifoundation.schema.OutputType;
import run.halo.aifoundation.service.language.mapping.LanguageModelChatOptionsBuilder;
import run.halo.aifoundation.service.language.mapping.LanguageModelMessageMapper;
import run.halo.aifoundation.service.language.mapping.LanguageModelRequestValidator;
import run.halo.aifoundation.service.language.mapping.LanguageModelResponseMapper;
import run.halo.aifoundation.service.language.mapping.LanguageModelToolCallMapper;
import run.halo.aifoundation.service.language.reasoning.ReasoningContentExtractor;
import run.halo.aifoundation.service.language.stream.CancellableStreamReplayCoordinator;
import run.halo.aifoundation.service.language.stream.LanguageModelStreamResultBuilder;
import run.halo.aifoundation.service.language.stream.ProviderStreamPart;
import run.halo.aifoundation.service.language.stream.ProviderStreamingChatModel;
import run.halo.aifoundation.service.language.stream.ProviderStreamingChatModels;
import run.halo.aifoundation.service.language.stream.StreamProtocolNormalizer;
import run.halo.aifoundation.service.language.structured.LanguageModelStructuredOutputHandler;
import run.halo.aifoundation.service.language.structured.StructuredOutput;
import run.halo.aifoundation.service.language.tool.LanguageModelToolExecutor;
import run.halo.aifoundation.service.language.tool.ToolApprovalResolver;
import run.halo.aifoundation.service.language.tool.ToolExecutionBatch;
import run.halo.aifoundation.service.language.tool.ToolStepCoordinator;
import run.halo.aifoundation.service.model.ModelRuntimeContext;
import run.halo.aifoundation.service.observation.NormalizedUsage;
import run.halo.aifoundation.service.observation.UsageCallSession;
import run.halo.aifoundation.service.observation.UsageExecutionObserver;
import run.halo.aifoundation.service.observation.UsageTelemetry;
import run.halo.aifoundation.service.observation.UsageUnitKind;
import run.halo.aifoundation.tool.ToolApprovalRequest;
import run.halo.aifoundation.tool.ToolCall;
import run.halo.aifoundation.tool.ToolDefinition;
import run.halo.aifoundation.tool.ToolError;
import run.halo.aifoundation.tool.ToolResult;

@Slf4j
public class LanguageModelImpl implements LanguageModel {
    private static final int SINGLE_STEP_LIMIT = 1;
    private static final int DEFAULT_MAX_RETRIES = 2;
    private static final String WARNING_STRUCTURED_OUTPUT_PROMPT_GUIDANCE = "structured-output-prompt-guidance";
    private static final String WARNING_STRUCTURED_OUTPUT_STRICT_NOT_GUARANTEED =
            "structured-output-strict-not-guaranteed";
    private static final String WARNING_TOOL_INPUT_EXAMPLES_IGNORED = "tool-input-examples-ignored";
    private static final String WARNING_TOOL_STRICT_SCHEMA_DOWNGRADED = "tool-strict-schema-downgraded";
    private static final String WARNING_REASONING_RETURNED_WHILE_DISABLED = "reasoning-returned-while-disabled";

    private final ChatModel chatModel;
    private final ProviderStreamingChatModel providerStreamingChatModel;
    private final String providerType;
    private final LanguageModelProviderOptions providerOptions;
    private final run.halo.aifoundation.capability.ModelCapabilities modelCapabilities;
    private final boolean reasoningHistorySupported;
    private final LanguageModelRequestValidator requestValidator;
    private final LanguageModelMessageMapper messageMapper;
    private final GenerationMessageHistoryAssembler messageHistoryAssembler;
    private final LanguageModelChatOptionsBuilder chatOptionsBuilder;
    private final LanguageModelResponseMapper responseMapper;
    private final LanguageModelToolCallMapper toolCallMapper;
    private final LanguageModelToolExecutor toolExecutor;
    private final ToolStepCoordinator toolStepCoordinator;
    private final ToolApprovalResolver approvalResolver;
    private final LanguageModelStructuredOutputHandler structuredOutputHandler;
    private final ReasoningContentExtractor reasoningExtractor;
    private final LanguageModelRuntimeSupport runtimeSupport;
    private final RuntimeParameterMappings parameterMappings;
    private final LanguageModelParameterValidator parameterValidator;
    private final Integer messagesDefaultOutputTokens;
    private final String modelName;
    private final String providerName;
    private final int maxMultiStepLimit;
    private final UsageExecutionObserver usageExecutionObserver;

    LanguageModelImpl(ChatModel chatModel, String providerType) {
        this(chatModel, providerType, LanguageModelProviderOptions.defaults());
    }

    LanguageModelImpl(ChatModel chatModel, String providerType, LanguageModelProviderOptions providerOptions) {
        this(
                chatModel,
                LanguageModelRuntimeComposition.create(
                        providerType, providerOptions, new LanguageModelRuntimeSupport()));
    }

    LanguageModelImpl(ChatModel chatModel, LanguageModelRuntimeComposition composition) {
        this(chatModel, composition, EffectiveParameterMappings.empty());
    }

    LanguageModelImpl(
            ChatModel chatModel,
            LanguageModelRuntimeComposition composition,
            EffectiveParameterMappings parameterMappings) {
        this(chatModel, composition, parameterMappings, null, null);
    }

    LanguageModelImpl(
            ChatModel chatModel,
            LanguageModelRuntimeComposition composition,
            EffectiveParameterMappings parameterMappings,
            String modelName,
            String providerName) {
        this(
                chatModel,
                composition,
                ModelRuntimeContext.unresolved(
                        composition.providerType(),
                        modelName,
                        providerName,
                        new RuntimeParameterMappings(parameterMappings, null, modelName, providerName)));
    }

    LanguageModelImpl(ChatModel chatModel, LanguageModelRuntimeComposition composition, ModelRuntimeContext context) {
        this(chatModel, composition, context, LanguageModelRuntimeProperties.DEFAULT_MAX_STEPS);
    }

    LanguageModelImpl(
            ChatModel chatModel,
            LanguageModelRuntimeComposition composition,
            ModelRuntimeContext context,
            int maxMultiStepLimit) {
        this(chatModel, composition, context, maxMultiStepLimit, new UsageExecutionObserver());
    }

    LanguageModelImpl(
            ChatModel chatModel,
            LanguageModelRuntimeComposition composition,
            ModelRuntimeContext context,
            int maxMultiStepLimit,
            UsageExecutionObserver usageExecutionObserver) {
        this.chatModel = chatModel;
        this.providerStreamingChatModel = ProviderStreamingChatModels.adapt(chatModel);
        this.providerType = composition.providerType();
        this.providerOptions = composition.providerOptions();
        this.modelCapabilities = composition.modelCapabilities();
        this.reasoningHistorySupported = composition.reasoningHistorySupported();
        this.requestValidator = composition.requestValidator();
        this.messageMapper = composition.messageMapper();
        this.messageHistoryAssembler = composition.messageHistoryAssembler();
        this.chatOptionsBuilder = composition.chatOptionsBuilder();
        this.responseMapper = composition.responseMapper();
        this.reasoningExtractor = composition.reasoningExtractor();
        this.toolCallMapper = composition.toolCallMapper();
        this.structuredOutputHandler = composition.structuredOutputHandler();
        this.toolExecutor = composition.toolExecutor();
        this.toolStepCoordinator = composition.toolStepCoordinator();
        this.approvalResolver = composition.approvalResolver();
        this.runtimeSupport = composition.runtimeSupport();
        this.parameterMappings = context.parameterMappings();
        this.parameterValidator = new LanguageModelParameterValidator(context);
        this.messagesDefaultOutputTokens = resolveMessagesDefaultOutputTokens(context);
        this.modelName = context.modelName();
        this.providerName = context.providerName();
        this.maxMultiStepLimit = maxMultiStepLimit;
        this.usageExecutionObserver = usageExecutionObserver;
    }

    @Override
    public Mono<GenerateTextResult> generateText(String prompt) {
        return generateText(GenerateTextRequest.builder().prompt(prompt).build());
    }

    @Override
    public Mono<GenerateTextResult> generateText(GenerateTextRequest request) {
        var run = new LanguageModelGenerationRun(request, providerType, resolvedStopCondition(request));
        return generateTextReactive(request, run)
                .transform(mono -> withTotalTimeout(mono, request))
                .onErrorResume(error -> run.error(error, null, List.of()).then(Mono.error(error)));
    }

    @Override
    public StreamTextResult streamText(GenerateTextRequest request) {
        var run = new LanguageModelGenerationRun(request, providerType, resolvedStopCondition(request));
        var source = StreamProtocolNormalizer.normalize(streamTextParts(request, run)
                        .transform(stream -> withTotalTimeout(stream, request))
                        .onErrorResume(error -> recordUsageFailure(error)
                                .then(run.error(error, null, List.of()))
                                .thenMany(Flux.just(terminalErrorPart(error)))))
                .transformDeferredContextual((parts, contextView) -> {
                    var session = UsageCallSession.from(contextView);
                    if (session == null) {
                        return parts;
                    }
                    return parts.doOnNext(part -> {
                        if (PartType.ERROR.equals(part.getType())) {
                            UsageTelemetry.safely(() ->
                                    session.fail(new IllegalStateException("Language stream ended with an error"), 0));
                        } else if (PartType.ABORT.equals(part.getType())) {
                            UsageTelemetry.safely(session::cancel);
                        }
                    });
                });
        var replay = new CancellableStreamReplayCoordinator<>(source, () -> {
            var error =
                    new AiGenerationCancelledException("Generation cancelled because all stream subscribers cancelled");
            run.recordTerminalError(error);
            return terminalErrorPart(error);
        });
        var fullStream = replay.flux();
        var textStream = fullStream
                .filter(part -> PartType.TEXT_DELTA.equals(part.getType()))
                .map(TextStreamPart::getDelta)
                .filter(this::hasContent);
        var result = fullStream.collectList().map(parts -> resultFromStreamParts(request, parts, run));
        var output = hasStructuredOutput(request) ? result.map(GenerateTextResult::getOutput) : Mono.empty();
        return new StreamTextResult(
                fullStream,
                textStream,
                structuredOutputHandler.partialOutputStream(request, textStream),
                structuredOutputHandler.elementStream(request, textStream),
                output,
                result);
    }

    @Override
    public LanguageModelCapabilities capabilities() {
        return LanguageModelCapabilities.of(reasoningHistorySupported, modelCapabilities);
    }

    private Flux<TextStreamPart> streamTextParts(GenerateTextRequest request, LanguageModelGenerationRun run) {
        if (hasTools(request) || request != null && request.getPrepareStep() != null) {
            return streamTextWithTools(request, run);
        }
        if (hasStructuredOutput(request)) {
            return streamStructuredText(request, run);
        }
        return Flux.defer(() -> {
            Prompt prompt;
            try {
                checkCancellation(request);
                prompt = buildPrompt(request);
            } catch (RuntimeException e) {
                return recordUsageFailure(e).then(run.error(e, 0, List.of())).thenMany(Flux.just(terminalErrorPart(e)));
            }

            var messageId = "msg_" + UUID.randomUUID().toString().replace("-", "");
            var streamState = new SimpleStreamState();

            var providerStream = observeChatStream(0, () -> withStepTimeout(chatModel.stream(prompt), request));
            var stream = providerStream
                    .<ChatResponse>handle((response, sink) -> {
                        try {
                            checkCancellation(request);
                            sink.next(response);
                        } catch (RuntimeException e) {
                            sink.error(e);
                        }
                    })
                    .concatMap(response -> mapStreamResponse(request, run, response, streamState))
                    .concatWith(Flux.defer(() -> {
                        if (!streamState.finished.compareAndSet(false, true)) {
                            return Flux.empty();
                        }
                        var finishReason = FinishReason.UNKNOWN;
                        var parts = new ArrayList<TextStreamPart>();
                        if (streamState.reasoningStarted.get()) {
                            streamState.reasoningStarted.set(false);
                            parts.add(TextStreamPart.reasoningEnd(streamState.reasoningId));
                        }
                        if (streamState.textStarted.get()) {
                            streamState.textStarted.set(false);
                            parts.add(TextStreamPart.textEnd(streamState.textId));
                        }
                        var accumulatedText = streamState.text.toString();
                        var accumulatedReasoning = streamState.reasoning.toString();
                        var reasoningParts = reasoningParts(accumulatedReasoning, streamState.outputMetadata);
                        var usage = streamState.usageResponse != null
                                ? responseMapper.mapUsage(streamState.usageResponse)
                                : null;
                        var lastResponse = streamState.lastResponse;
                        var responseWarnings = lastResponse != null
                                ? responseMapper.mapWarnings(lastResponse)
                                : List.<GenerationWarning>of();
                        var warnings = mergeWarnings(
                                mergeWarnings(responseWarnings, requestWarnings(request)),
                                mergeWarnings(
                                        run.warnings(),
                                        reasoningReturnedWhileDisabledWarnings(request, reasoningParts)));
                        var requestMetadata = lastResponse != null
                                ? responseMapper.mapRequestMetadata(lastResponse)
                                : GenerationRequestMetadata.builder()
                                        .metadata(Map.of("providerType", providerType))
                                        .build();
                        var responseMetadata = lastResponse != null
                                ? mapResponseMetadata(lastResponse, accumulatedText, reasoningParts, List.of())
                                : sanitizeResponseMessages(GenerationResponseMetadata.builder()
                                        .messages(messageMapper.responseMessages(
                                                accumulatedText, reasoningParts, List.of()))
                                        .metadata(Map.of("providerType", providerType))
                                        .build());
                        var providerMetadata = lastResponse != null
                                ? responseMapper.mapMetadata(lastResponse)
                                : Map.<String, Object>of();
                        var step = GenerationStep.builder()
                                .stepIndex(0)
                                .text(accumulatedText)
                                .reasoningText(hasText(accumulatedReasoning) ? accumulatedReasoning : null)
                                .reasoning(reasoningParts)
                                .finishReason(finishReason)
                                .usage(usage)
                                .warnings(warnings)
                                .request(requestMetadata)
                                .response(responseMetadata)
                                .providerMetadata(providerMetadata)
                                .build();
                        step.setResponseMessages(responseMessages(step.getResponse()));
                        var result = GenerateTextResult.builder()
                                .text(accumulatedText)
                                .reasoningText(hasText(accumulatedReasoning) ? accumulatedReasoning : null)
                                .finishReason(finishReason)
                                .usage(usage)
                                .totalUsage(usage)
                                .warnings(warnings)
                                .request(requestMetadata)
                                .response(responseMetadata)
                                .steps(List.of(step))
                                .responseMessages(responseMessages(List.of(step)))
                                .providerMetadata(providerMetadata)
                                .build();
                        parts.add(TextStreamPart.finishStep(
                                0,
                                finishReason,
                                null,
                                usage,
                                warnings,
                                requestMetadata,
                                responseMetadata,
                                providerMetadata));
                        parts.add(TextStreamPart.finish(finishReason, null, usage));
                        return run.stepFinish(0, step, List.of(step))
                                .then(run.finish(result))
                                .thenMany(Flux.fromIterable(parts));
                    }))
                    .onErrorResume(e -> {
                        log.error("[{}] Streaming error", providerType, e);
                        return recordUsageFailure(e)
                                .then(run.error(e, 0, List.of()))
                                .thenMany(Flux.just(terminalErrorPart(e)));
                    });

            return run.start()
                    .then(run.stepStart(
                            0, request, initialExecutionMessages(request), List.of(), resolvedStopCondition(request)))
                    .thenMany(Flux.concat(
                            Flux.just(TextStreamPart.start(messageId), TextStreamPart.startStep(0)), stream));
        });
    }

    private Flux<TextStreamPart> streamTextWithTools(GenerateTextRequest request, LanguageModelGenerationRun run) {
        return Flux.defer(() -> {
            List<org.springframework.ai.chat.messages.Message> messages;
            try {
                checkCancellation(request);
                validateRequest(request);
                assertToolCallingSupported(request);
                messages = buildMessages(request);
            } catch (RuntimeException e) {
                return recordUsageFailure(e)
                        .then(run.error(e, null, List.of()))
                        .thenMany(Flux.just(terminalErrorPart(e)));
            }
            var executionMessages = initialExecutionMessages(request);
            var totalUsage = new UsageAccumulator();
            var steps = new ArrayList<GenerationStep>();
            var stopWhen = resolvedStopCondition(request);
            var messageId = "msg_" + UUID.randomUUID().toString().replace("-", "");
            var loop = new ToolStreamLoop(request, messages, executionMessages, totalUsage, steps, stopWhen, run);
            return run.start()
                    .then(resumeApprovedTools(request, messages, executionMessages, run))
                    .flatMapMany(resumedApprovals -> Flux.concat(
                            Flux.just(TextStreamPart.start(messageId)),
                            Flux.fromIterable(resumedApprovals.content().stream()
                                    .map(this::streamPartFromContent)
                                    .toList()),
                            streamToolStep(loop, 0)));
        });
    }

    private Flux<TextStreamPart> streamStructuredText(GenerateTextRequest request, LanguageModelGenerationRun run) {
        return Flux.defer(() -> {
            List<org.springframework.ai.chat.messages.Message> messages;
            try {
                checkCancellation(request);
                validateRequest(request);
                messages = buildMessages(request);
            } catch (RuntimeException e) {
                return recordUsageFailure(e).then(run.error(e, 0, List.of())).thenMany(Flux.just(terminalErrorPart(e)));
            }
            var accumulator = new StreamStepAccumulator(0);
            var totalUsage = new UsageAccumulator();
            var prompt = new Prompt(messages, buildChatOptions(request));
            var messageId = "msg_" + UUID.randomUUID().toString().replace("-", "");
            var providerStream = observeChatStream(0, () -> withStepTimeout(chatModel.stream(prompt), request));
            var stream = providerStream
                    .<ChatResponse>handle((response, sink) -> {
                        try {
                            checkCancellation(request);
                            sink.next(response);
                        } catch (RuntimeException e) {
                            sink.error(e);
                        }
                    })
                    .concatMap(response -> mapToolStreamResponse(request, response, accumulator))
                    .onErrorResume(e -> {
                        log.error("[{}] Structured streaming error", providerType, e);
                        accumulator.failed = true;
                        return recordUsageFailure(e)
                                .then(run.error(e, 0, List.of()))
                                .thenMany(Flux.just(terminalErrorPart(e)));
                    });
            return run.start()
                    .then(run.stepStart(
                            0, request, initialExecutionMessages(request), List.of(), resolvedStopCondition(request)))
                    .thenMany(Flux.concat(
                            Flux.just(TextStreamPart.start(messageId), TextStreamPart.startStep(0)),
                            stream,
                            Flux.defer(() -> completeStructuredSingleStep(request, run, accumulator, totalUsage))));
        });
    }

    private Flux<TextStreamPart> completeStructuredSingleStep(
            GenerateTextRequest request,
            LanguageModelGenerationRun run,
            StreamStepAccumulator accumulator,
            UsageAccumulator totalUsage) {
        if (accumulator.failed) {
            return Flux.empty();
        }
        var parts = new ArrayList<TextStreamPart>();
        if (accumulator.reasoningStarted) {
            parts.add(TextStreamPart.reasoningEnd(accumulator.reasoningId));
        }
        if (accumulator.textStarted) {
            parts.add(TextStreamPart.textEnd(accumulator.textId));
        }
        if (accumulator.lastResponse != null) {
            var rawDiagnostic = responseMapper.sanitizedRawDiagnostic(accumulator.lastResponse);
            if (!rawDiagnostic.isEmpty()) {
                parts.add(TextStreamPart.raw(rawDiagnostic));
            }
        }
        totalUsage.add(accumulator.usage());
        try {
            validateFinalStructuredOutput(request, accumulator);
        } catch (StructuredOutputValidationException e) {
            parts.add(structuredValidationErrorPart(e, accumulator));
            return run.error(e, accumulator.stepIndex, List.of()).thenMany(Flux.fromIterable(parts));
        }
        var warnings = new ArrayList<>(accumulator.warnings());
        warnings.addAll(requestWarnings(request));
        warnings.addAll(run.warnings());
        var generationStep = streamGenerationStep(
                accumulator,
                accumulator.toolCalls(),
                List.of(),
                new ToolExecutionBatch(List.of(), List.of(), List.of()),
                warnings);
        parts.add(TextStreamPart.finishStep(
                accumulator.stepIndex,
                accumulator.finishReason(),
                accumulator.rawFinishReason,
                accumulator.usage(),
                warnings,
                accumulator.request(),
                accumulator.response(),
                accumulator.providerMetadata()));
        parts.add(TextStreamPart.finish(accumulator.finishReason(), accumulator.rawFinishReason, totalUsage.usage()));
        return run.stepFinish(accumulator.stepIndex, generationStep, List.of(generationStep))
                .then(run.finish(resultFromSteps(List.of(generationStep), totalUsage.usage())))
                .thenMany(Flux.fromIterable(parts));
    }

    private Flux<TextStreamPart> streamToolStep(ToolStreamLoop loop, int stepIndex) {
        return Flux.defer(() -> {
            PreparedInvocation prepared;
            try {
                checkCancellation(loop.request());
                prepared = prepareInvocation(
                        loop.request(),
                        loop.messages(),
                        loop.executionMessages(),
                        loop.completedSteps(),
                        null,
                        stepIndex,
                        loop.stopWhen());
            } catch (RuntimeException e) {
                return recordUsageFailure(e)
                        .then(loop.run().error(e, stepIndex, loop.completedSteps()))
                        .thenMany(Flux.just(terminalErrorPart(e)));
            }
            var accumulator = new StreamStepAccumulator(stepIndex);
            var prompt = new Prompt(prepared.messages(), buildChatOptions(prepared.request()));
            var providerStream = observeProviderStream(stepIndex, () -> providerStreamingChatModel.streamParts(prompt));
            var stream = providerStream
                    .<ProviderStreamPart>handle((part, sink) -> {
                        try {
                            checkCancellation(prepared.request());
                            sink.next(part);
                        } catch (RuntimeException e) {
                            sink.error(e);
                        }
                    })
                    .concatMap(part -> mapProviderToolStreamPart(prepared, part, accumulator))
                    .transform(flux -> withStepTimeout(flux, prepared.request()))
                    .onErrorResume(e -> {
                        log.error("[{}] Tool streaming error", providerType, e);
                        accumulator.failed = true;
                        return recordUsageFailure(e)
                                .then(loop.run().error(e, stepIndex, loop.completedSteps()))
                                .thenMany(Flux.just(terminalErrorPart(e)));
                    });
            return loop.run()
                    .stepStart(
                            stepIndex,
                            prepared.request(),
                            prepared.executionMessages(),
                            loop.completedSteps(),
                            prepared.stopWhen())
                    .thenMany(Flux.concat(
                            Flux.just(TextStreamPart.startStep(stepIndex)),
                            stream,
                            Flux.defer(() -> completeToolStreamStep(prepared, accumulator, loop))));
        });
    }

    private Flux<ChatResponse> observeChatStream(int stepIndex, Supplier<Flux<ChatResponse>> invocation) {
        return usageExecutionObserver.observeFlux(
                UsageUnitKind.GENERATION_STEP,
                stepIndex,
                invocation,
                response -> NormalizedUsage.from(response.getMetadata().getUsage()),
                this::responseModel);
    }

    private Flux<ProviderStreamPart> observeProviderStream(
            int stepIndex, Supplier<Flux<ProviderStreamPart>> invocation) {
        return usageExecutionObserver.observeFlux(
                UsageUnitKind.GENERATION_STEP, stepIndex, invocation, this::streamPartUsage, this::streamPartModel);
    }

    private String responseModel(ChatResponse response) {
        if (response.getMetadata() == null) {
            return null;
        }
        return response.getMetadata().getModel();
    }

    private NormalizedUsage streamPartUsage(ProviderStreamPart part) {
        if (part instanceof ProviderStreamPart.ChatResponsePart response) {
            return NormalizedUsage.from(response.response().getMetadata().getUsage());
        }
        return NormalizedUsage.missing();
    }

    private String streamPartModel(ProviderStreamPart part) {
        if (part instanceof ProviderStreamPart.ChatResponsePart response) {
            return responseModel(response.response());
        }
        return null;
    }

    private Flux<TextStreamPart> mapProviderToolStreamPart(
            PreparedInvocation prepared, ProviderStreamPart part, StreamStepAccumulator accumulator) {
        return switch (part) {
            case ProviderStreamPart.ChatResponsePart response ->
                mapToolStreamResponse(prepared.request(), response.response(), accumulator);
            case ProviderStreamPart.ToolInputStartPart start -> startToolInput(prepared, accumulator, start);
            case ProviderStreamPart.ToolInputDeltaPart delta -> appendToolInput(prepared, accumulator, delta);
            case ProviderStreamPart.ToolInputEndPart end -> endToolInput(accumulator, end);
        };
    }

    private Flux<TextStreamPart> startToolInput(
            PreparedInvocation prepared,
            StreamStepAccumulator accumulator,
            ProviderStreamPart.ToolInputStartPart start) {
        var input = accumulator.startToolInput(start.index(), start.toolCallId(), start.toolName());
        var tool = toolDefinition(prepared.request(), start.toolName());
        return toolExecutor
                .inputStart(
                        start.toolCallId(),
                        start.toolName(),
                        tool,
                        prepared.request(),
                        accumulator.stepIndex,
                        prepared.executionMessages(),
                        accumulator.providerMetadata())
                .thenMany(Flux.just(
                        TextStreamPart.toolInputStart(input.inputId(), start.toolCallId(), start.toolName())));
    }

    private Flux<TextStreamPart> appendToolInput(
            PreparedInvocation prepared,
            StreamStepAccumulator accumulator,
            ProviderStreamPart.ToolInputDeltaPart delta) {
        var input = accumulator.toolInput(delta.index());
        var tool = toolDefinition(prepared.request(), input.toolName());
        return toolExecutor
                .inputDelta(
                        input.toolCallId(),
                        input.toolName(),
                        delta.inputTextDelta(),
                        tool,
                        prepared.request(),
                        accumulator.stepIndex,
                        prepared.executionMessages(),
                        accumulator.providerMetadata())
                .thenMany(Flux.just(TextStreamPart.toolInputDelta(
                        input.inputId(), input.toolCallId(), input.toolName(), delta.inputTextDelta())));
    }

    private Flux<TextStreamPart> endToolInput(
            StreamStepAccumulator accumulator, ProviderStreamPart.ToolInputEndPart end) {
        var input = accumulator.endToolInput(end.index());
        return Flux.just(TextStreamPart.toolInputEnd(input.inputId(), input.toolCallId(), input.toolName()));
    }

    private ToolDefinition toolDefinition(GenerateTextRequest request, String toolName) {
        return nullSafe(request.getTools()).stream()
                .filter(tool -> tool != null && Objects.equals(toolName, tool.getName()))
                .findFirst()
                .orElse(null);
    }

    private Flux<TextStreamPart> mapToolStreamResponse(
            GenerateTextRequest request, ChatResponse response, StreamStepAccumulator accumulator) {
        var parts = new ArrayList<TextStreamPart>();
        accumulator.accept(response);
        var extraction = streamExtraction(response);
        var reasoning = extraction.reasoningText();
        if (hasContent(reasoning)) {
            if (accumulator.textStarted) {
                accumulator.textStarted = false;
                parts.add(TextStreamPart.textEnd(accumulator.textId));
            }
            if (!accumulator.reasoningStarted) {
                accumulator.reasoningStarted = true;
                parts.add(TextStreamPart.reasoningStart(accumulator.reasoningId));
            }
            var output = response.getResult() != null ? response.getResult().getOutput() : null;
            var metadata =
                    output != null && output.getMetadata() != null ? output.getMetadata() : Map.<String, Object>of();
            parts.add(TextStreamPart.reasoningDelta(
                    accumulator.reasoningId, reasoning, reasoningProviderMetadata(reasoning, metadata)));
        }
        var text = extraction.text();
        if (hasContent(text)) {
            if (accumulator.reasoningStarted) {
                accumulator.reasoningStarted = false;
                parts.add(TextStreamPart.reasoningEnd(accumulator.reasoningId));
            }
            if (!accumulator.textStarted) {
                accumulator.textStarted = true;
                parts.add(TextStreamPart.textStart(accumulator.textId));
            }
            parts.add(TextStreamPart.textDelta(accumulator.textId, text));
        }
        responseMapper.sourceAndFileParts(response).stream()
                .map(responseMapper::streamPart)
                .forEach(parts::add);
        return Flux.fromIterable(parts);
    }

    private Flux<TextStreamPart> completeToolStreamStep(
            PreparedInvocation prepared, StreamStepAccumulator accumulator, ToolStreamLoop loop) {
        if (accumulator.failed) {
            return Flux.empty();
        }
        var parts = new ArrayList<TextStreamPart>();
        if (accumulator.reasoningStarted) {
            parts.add(TextStreamPart.reasoningEnd(accumulator.reasoningId));
        }
        if (accumulator.textStarted) {
            parts.add(TextStreamPart.textEnd(accumulator.textId));
        }
        if (accumulator.lastResponse != null) {
            var rawDiagnostic = responseMapper.sanitizedRawDiagnostic(accumulator.lastResponse);
            if (!rawDiagnostic.isEmpty()) {
                parts.add(TextStreamPart.raw(rawDiagnostic));
            }
        }

        var toolCalls = accumulator.toolCalls();
        var toolExecutionAllowed = accumulator.stepIndex + 1 < resolvedStepLimit(prepared.request());
        var request = new ToolStepCoordinator.ToolStepRequest(
                toolCalls,
                prepared.request(),
                accumulator.stepIndex,
                prepared.executionMessages(),
                accumulator.providerMetadata(),
                loop.run(),
                approvalResolver::approvalId,
                accumulator.streamedInputCallIds(),
                toolExecutionAllowed);
        return toolStepCoordinator.normalize(request).flatMapMany(normalized -> {
            normalized.executableToolCalls().stream()
                    .map(TextStreamPart::toolCall)
                    .forEach(parts::add);
            normalized.inputErrors().stream()
                    .map(error -> TextStreamPart.toolInputError(
                            error.getToolCallId(),
                            error.getToolName(),
                            error.getErrorText(),
                            error.getProviderMetadata()))
                    .forEach(parts::add);
            return Flux.concat(
                    Flux.fromIterable(parts),
                    Flux.defer(() -> toolStepCoordinator
                            .resolveNormalized(request, normalized)
                            .flatMapMany(toolStep -> completeResolvedToolStreamStep(
                                    prepared, accumulator, loop, new ArrayList<>(), toolStep))));
        });
    }

    private Flux<TextStreamPart> completeResolvedToolStreamStep(
            PreparedInvocation prepared,
            StreamStepAccumulator accumulator,
            ToolStreamLoop loop,
            ArrayList<TextStreamPart> parts,
            ToolStepCoordinator.ToolStepResolution toolStep) {
        var request = prepared.request();
        var messages = prepared.messages();
        var executionMessages = prepared.executionMessages();
        var completedSteps = loop.completedSteps();
        var totalUsage = loop.totalUsage();
        var run = loop.run();
        var stopWhen = prepared.stopWhen();
        var toolResults = toolStep.execution();
        var recordedToolCalls = toolStep.recordedToolCalls();
        var approvalRequests = toolStep.approvalRequests();
        approvalRequests.forEach(approval -> parts.add(TextStreamPart.toolApprovalRequest(approval)));
        toolResults.results().forEach(result -> parts.add(TextStreamPart.toolResult(result)));
        toolResults.errors().stream()
                .filter(error -> !toolStep.inputErrorCallIds().contains(error.getToolCallId()))
                .forEach(error -> parts.add(TextStreamPart.toolError(error)));

        var warnings = new ArrayList<>(accumulator.warnings());
        warnings.addAll(toolStep.warnings());
        warnings.addAll(requestWarnings(request));
        warnings.addAll(run.warnings());
        totalUsage.add(accumulator.usage());
        var generationStep =
                streamGenerationStep(accumulator, recordedToolCalls, approvalRequests, toolResults, warnings);
        completedSteps.add(generationStep);
        var shouldContinue = stopWhen.shouldContinue(StepContext.builder()
                .stepIndex(accumulator.stepIndex)
                .step(generationStep)
                .steps(List.copyOf(completedSteps))
                .messages(List.copyOf(executionMessages))
                .tools(nullSafe(request.getTools()))
                .stopWhen(stopWhen)
                .maxOutputTokens(request.getMaxOutputTokens())
                .temperature(request.getTemperature())
                .topP(request.getTopP())
                .topK(request.getTopK())
                .minP(request.getMinP())
                .presencePenalty(request.getPresencePenalty())
                .frequencyPenalty(request.getFrequencyPenalty())
                .repetitionPenalty(request.getRepetitionPenalty())
                .logprobs(effectiveLogprobs(request))
                .topLogprobs(request.getTopLogprobs())
                .parallelToolCalls(request.getParallelToolCalls())
                .stopSequences(request.getStopSequences())
                .seed(request.getSeed())
                .maxRetries(request.getMaxRetries())
                .build());
        if (!toolStep.canContinue() || !shouldContinue) {
            if (hasStructuredOutput(request)
                    && recordedToolCalls.isEmpty()
                    && toolResults.errors().isEmpty()) {
                try {
                    validateFinalStructuredOutput(request, accumulator);
                } catch (StructuredOutputValidationException e) {
                    parts.add(structuredValidationErrorPart(e, accumulator));
                    return run.error(e, accumulator.stepIndex, completedSteps).thenMany(Flux.fromIterable(parts));
                }
            } else if (hasStructuredOutput(request) && (!recordedToolCalls.isEmpty() || !shouldContinue)) {
                var error = new StructuredOutputValidationException(
                        "Structured output validation failed: final structured output was not produced",
                        null,
                        request.getOutput().getType(),
                        accumulator.text.toString(),
                        null,
                        accumulator.stepIndex,
                        accumulator.usage(),
                        accumulator.response());
                var enriched = enrichStructuredOutputFailure(request, accumulator, error);
                parts.add(structuredValidationErrorPart(enriched, accumulator));
                return run.error(enriched, accumulator.stepIndex, completedSteps)
                        .thenMany(Flux.fromIterable(parts));
            }
            parts.add(TextStreamPart.finishStep(
                    accumulator.stepIndex,
                    accumulator.finishReason(),
                    accumulator.rawFinishReason,
                    accumulator.usage(),
                    warnings,
                    accumulator.request(),
                    generationStep.getResponse(),
                    accumulator.providerMetadata()));
            parts.add(
                    TextStreamPart.finish(accumulator.finishReason(), accumulator.rawFinishReason, totalUsage.usage()));
            return run.stepFinish(accumulator.stepIndex, generationStep, List.copyOf(completedSteps))
                    .then(run.finish(resultFromSteps(completedSteps, totalUsage.usage())))
                    .thenMany(Flux.fromIterable(parts));
        }

        parts.add(TextStreamPart.finishStep(
                accumulator.stepIndex,
                accumulator.finishReason(),
                accumulator.rawFinishReason,
                accumulator.usage(),
                warnings,
                accumulator.request(),
                generationStep.getResponse(),
                accumulator.providerMetadata()));

        messages.add(accumulator.output(recordedToolCalls));
        messages.add(messageMapper.toolResponseMessage(recordedToolCalls, toolResults.results(), toolResults.errors()));
        executionMessages.addAll(nullSafe(generationStep.getResponseMessages()));
        var nextLoop = loop.next(loop.request(), messages, executionMessages, stopWhen);
        return run.stepFinish(accumulator.stepIndex, generationStep, List.copyOf(completedSteps))
                .thenMany(Flux.concat(Flux.fromIterable(parts), streamToolStep(nextLoop, accumulator.stepIndex + 1)));
    }

    private GenerationStep streamGenerationStep(
            StreamStepAccumulator accumulator,
            List<ToolCall> toolCalls,
            List<ToolApprovalRequest> approvalRequests,
            ToolExecutionBatch toolResults,
            List<GenerationWarning> warnings) {
        var content = new ArrayList<GenerationContentPart>();
        accumulator.reasoningParts().stream()
                .map(GenerationContentPart::reasoning)
                .forEach(content::add);
        if (hasContent(accumulator.text.toString())) {
            content.add(GenerationContentPart.text(accumulator.text.toString()));
        }
        toolCalls.stream().map(GenerationContentPart::toolCall).forEach(content::add);
        approvalRequests.stream()
                .map(GenerationContentPart::toolApprovalRequest)
                .forEach(content::add);
        toolResults.results().stream().map(GenerationContentPart::toolResult).forEach(content::add);
        toolResults.errors().stream().map(GenerationContentPart::toolError).forEach(content::add);
        var responseMetadata = appendToolMessages(
                appendApprovalMessages(accumulator.response(toolCalls), approvalRequests),
                toolResults.results(),
                toolResults.errors());
        return GenerationStep.builder()
                .stepIndex(accumulator.stepIndex)
                .text(accumulator.text.toString())
                .reasoningText(hasText(accumulator.reasoning.toString()) ? accumulator.reasoning.toString() : null)
                .content(content)
                .reasoning(accumulator.reasoningParts())
                .finishReason(accumulator.finishReason())
                .rawFinishReason(accumulator.rawFinishReason)
                .usage(accumulator.usage())
                .toolCalls(toolCalls)
                .toolApprovalRequests(approvalRequests)
                .toolResults(toolResults.results())
                .toolErrors(toolResults.errors())
                .responseMessages(responseMessages(responseMetadata))
                .warnings(warnings)
                .request(accumulator.request())
                .response(responseMetadata)
                .providerMetadata(accumulator.providerMetadata())
                .build();
    }

    private Mono<GenerateTextResult> generateTextReactive(GenerateTextRequest request, LanguageModelGenerationRun run) {
        return Mono.defer(() -> {
            checkCancellation(request);
            validateRequest(request);
            assertToolCallingSupported(request);
            var messages = buildMessages(request);
            var executionMessages = initialExecutionMessages(request);
            var state = new NonStreamingGenerationState();
            var stopWhen = resolvedStopCondition(request);
            return run.start()
                    .then(resumeApprovedTools(request, messages, executionMessages, run))
                    .flatMap(resumedApprovals -> {
                        state.allContent.addAll(resumedApprovals.content());
                        state.allToolResults.addAll(resumedApprovals.results());
                        state.allToolErrors.addAll(resumedApprovals.errors());
                        state.allResponseMessages.addAll(resumedApprovals.responseMessages());
                        state.resumedResults.addAll(resumedApprovals.results());
                        state.resumedErrors.addAll(resumedApprovals.errors());
                        return generateTextStep(request, run, messages, executionMessages, stopWhen, 0, state);
                    });
        });
    }

    private Mono<GenerateTextResult> generateTextStep(
            GenerateTextRequest baseRequest,
            LanguageModelGenerationRun run,
            List<org.springframework.ai.chat.messages.Message> messages,
            List<ModelMessage> executionMessages,
            StopCondition stopWhen,
            int stepIndex,
            NonStreamingGenerationState state) {
        if (stepIndex >= resolvedStepLimit(baseRequest)) {
            return finishGenerateText(baseRequest, run, state);
        }
        return Mono.defer(() -> {
            checkCancellation(baseRequest);
            var prepared =
                    prepareInvocation(baseRequest, messages, executionMessages, state.steps, null, stepIndex, stopWhen);
            var stepRequest = prepared.request();
            var preparedStopWhen = prepared.stopWhen();
            return run.stepStart(stepIndex, stepRequest, prepared.executionMessages(), state.steps, preparedStopWhen)
                    .then(Mono.defer(() -> {
                        checkCancellation(stepRequest);
                        return callProvider(stepRequest, prepared.messages(), stepIndex);
                    }))
                    .flatMap(response -> completeGenerateTextStep(
                            baseRequest, run, prepared, preparedStopWhen, stepIndex, response, state));
        });
    }

    private Mono<GenerateTextResult> completeGenerateTextStep(
            GenerateTextRequest baseRequest,
            LanguageModelGenerationRun run,
            PreparedInvocation prepared,
            StopCondition stopWhen,
            int stepIndex,
            ChatResponse response,
            NonStreamingGenerationState state) {
        var stepRequest = prepared.request();
        var step = mapStep(response, stepIndex, stepRequest);
        var toolExecutionAllowed = stepIndex + 1 < resolvedStepLimit(stepRequest);
        return toolStepCoordinator
                .resolve(new ToolStepCoordinator.ToolStepRequest(
                        step.toolCalls(),
                        stepRequest,
                        stepIndex,
                        prepared.executionMessages(),
                        step.providerMetadata(),
                        run,
                        approvalResolver::approvalId,
                        Set.of(),
                        toolExecutionAllowed))
                .flatMap(toolStep -> {
                    var generationStep = recordGenerateTextStep(stepRequest, prepared, stopWhen, step, toolStep, state);
                    var shouldContinue = stopWhen.shouldContinue(StepContext.builder()
                            .stepIndex(stepIndex)
                            .step(generationStep)
                            .steps(List.copyOf(state.steps))
                            .messages(List.copyOf(prepared.executionMessages()))
                            .tools(nullSafe(stepRequest.getTools()))
                            .stopWhen(stopWhen)
                            .maxOutputTokens(stepRequest.getMaxOutputTokens())
                            .temperature(stepRequest.getTemperature())
                            .topP(stepRequest.getTopP())
                            .topK(stepRequest.getTopK())
                            .minP(stepRequest.getMinP())
                            .presencePenalty(stepRequest.getPresencePenalty())
                            .frequencyPenalty(stepRequest.getFrequencyPenalty())
                            .repetitionPenalty(stepRequest.getRepetitionPenalty())
                            .logprobs(effectiveLogprobs(stepRequest))
                            .topLogprobs(stepRequest.getTopLogprobs())
                            .parallelToolCalls(stepRequest.getParallelToolCalls())
                            .stopSequences(stepRequest.getStopSequences())
                            .seed(stepRequest.getSeed())
                            .maxRetries(stepRequest.getMaxRetries())
                            .build());
                    return run.stepFinish(stepIndex, generationStep, List.copyOf(state.steps))
                            .then(Mono.defer(() -> continueGenerateText(
                                    baseRequest,
                                    run,
                                    prepared,
                                    stopWhen,
                                    stepIndex,
                                    state,
                                    stepRequest,
                                    step,
                                    toolStep,
                                    generationStep,
                                    shouldContinue)));
                });
    }

    private Mono<GenerateTextResult> continueGenerateText(
            GenerateTextRequest baseRequest,
            LanguageModelGenerationRun run,
            PreparedInvocation prepared,
            StopCondition stopWhen,
            int stepIndex,
            NonStreamingGenerationState state,
            GenerateTextRequest stepRequest,
            StepSnapshot step,
            ToolStepCoordinator.ToolStepResolution toolStep,
            GenerationStep generationStep,
            boolean shouldContinue) {
        if (!toolStep.canContinue() || !shouldContinue) {
            return finishGenerateText(baseRequest, run, state);
        }
        checkCancellation(stepRequest);
        var nextMessages = new ArrayList<>(prepared.messages());
        nextMessages.add(assistantOutput(step.text(), step.reasoning(), toolStep.recordedToolCalls()));
        nextMessages.add(messageMapper.toolResponseMessage(
                toolStep.recordedToolCalls(),
                toolStep.execution().results(),
                toolStep.execution().errors()));
        var nextExecutionMessages = new ArrayList<>(prepared.executionMessages());
        nextExecutionMessages.addAll(nullSafe(generationStep.getResponseMessages()));
        return generateTextStep(baseRequest, run, nextMessages, nextExecutionMessages, stopWhen, stepIndex + 1, state);
    }

    private GenerationStep recordGenerateTextStep(
            GenerateTextRequest stepRequest,
            PreparedInvocation prepared,
            StopCondition stopWhen,
            StepSnapshot step,
            ToolStepCoordinator.ToolStepResolution toolStep,
            NonStreamingGenerationState state) {
        var approvalRequests = toolStep.approvalRequests();
        var recordedToolCalls = toolStep.recordedToolCalls();
        var toolResults = toolStep.execution();
        var stepContent = contentWithToolCalls(step.content(), recordedToolCalls);
        approvalRequests.stream()
                .map(GenerationContentPart::toolApprovalRequest)
                .forEach(stepContent::add);
        toolResults.results().stream().map(GenerationContentPart::toolResult).forEach(stepContent::add);
        toolResults.errors().stream().map(GenerationContentPart::toolError).forEach(stepContent::add);

        var stepWarnings = new ArrayList<>(step.warnings());
        stepWarnings.addAll(toolStep.warnings());
        stepWarnings.addAll(requestWarnings(stepRequest));
        var responseMetadata = appendToolMessages(
                appendApprovalMessages(
                        responseWithToolCalls(step.response(), step.text(), step.reasoning(), recordedToolCalls),
                        approvalRequests),
                toolResults.results(),
                toolResults.errors());
        var generationStep = GenerationStep.builder()
                .stepIndex(step.stepIndex())
                .text(step.text())
                .reasoningText(step.reasoningText())
                .content(stepContent)
                .reasoning(step.reasoning())
                .finishReason(step.finishReason())
                .rawFinishReason(step.rawFinishReason())
                .usage(step.usage())
                .toolCalls(recordedToolCalls)
                .toolApprovalRequests(approvalRequests)
                .toolResults(toolResults.results())
                .toolErrors(toolResults.errors())
                .responseMessages(responseMessages(responseMetadata))
                .warnings(stepWarnings)
                .request(step.request())
                .response(responseMetadata)
                .providerMetadata(step.providerMetadata())
                .build();
        state.steps.add(generationStep);
        state.allContent.addAll(stepContent);
        state.allWarnings.addAll(stepWarnings);
        state.allToolCalls.addAll(recordedToolCalls);
        state.allToolApprovalRequests.addAll(approvalRequests);
        state.allToolResults.addAll(toolResults.results());
        state.allToolErrors.addAll(toolResults.errors());
        state.allResponseMessages.addAll(nullSafe(generationStep.getResponseMessages()));
        state.totalUsage = addUsage(state.totalUsage, step.usage());
        state.finalFinishReason = step.finishReason();
        state.finalRawFinishReason = step.rawFinishReason();
        state.finalProviderMetadata = step.providerMetadata();
        state.finalRequestMetadata = step.request();
        state.finalResponseMetadata = responseMetadata;
        return generationStep;
    }

    private Mono<GenerateTextResult> finishGenerateText(
            GenerateTextRequest request, LanguageModelGenerationRun run, NonStreamingGenerationState state) {
        var text = state.allContent.stream()
                .filter(part -> PartType.isText(part.getType()))
                .map(GenerationContentPart::getText)
                .filter(this::hasContent)
                .collect(Collectors.joining());
        var reasoning = state.steps.isEmpty()
                ? List.<ReasoningPart>of()
                : nullSafe(state.steps.get(state.steps.size() - 1).getReasoning());
        var reasoningText = reasoning.stream()
                .map(ReasoningPart::getText)
                .filter(this::hasText)
                .collect(Collectors.joining());
        var usage = state.steps.isEmpty()
                ? null
                : state.steps.get(state.steps.size() - 1).getUsage();
        StructuredOutput structuredOutput = null;
        if (hasStructuredOutput(request)) {
            var outputSourceText = state.steps.isEmpty()
                    ? text
                    : state.steps.get(state.steps.size() - 1).getText();
            try {
                structuredOutput = structuredOutputHandler.parse(
                        request.getOutput(), outputSourceText, diagnosticId(state.finalResponseMetadata));
            } catch (StructuredOutputValidationException e) {
                throw structuredOutputHandler.enrich(
                        e,
                        request.getOutput(),
                        outputSourceText,
                        state.steps.isEmpty()
                                ? null
                                : state.steps.get(state.steps.size() - 1).getStepIndex(),
                        usage,
                        state.finalResponseMetadata,
                        state.finalFinishReason,
                        state.finalRawFinishReason);
            }
            if (!state.steps.isEmpty()) {
                var finalStep = state.steps.get(state.steps.size() - 1);
                finalStep.setOutput(structuredOutput.output());
                finalStep.setOutputText(structuredOutput.outputText());
            }
        }
        state.allWarnings.addAll(run.warnings());
        state.finalResponseMetadata =
                appendToolMessages(state.finalResponseMetadata, state.resumedResults, state.resumedErrors);
        var result = GenerateTextResult.builder()
                .text(text)
                .output(structuredOutput != null ? structuredOutput.output() : null)
                .outputText(structuredOutput != null ? structuredOutput.outputText() : null)
                .reasoningText(hasText(reasoningText) ? reasoningText : null)
                .content(state.allContent)
                .reasoning(reasoning)
                .finishReason(state.finalFinishReason)
                .rawFinishReason(state.finalRawFinishReason)
                .usage(usage)
                .totalUsage(state.totalUsage)
                .warnings(state.allWarnings)
                .request(state.finalRequestMetadata)
                .response(state.finalResponseMetadata)
                .steps(state.steps)
                .responseMessages(state.allResponseMessages)
                .toolCalls(state.allToolCalls)
                .toolApprovalRequests(state.allToolApprovalRequests)
                .toolResults(state.allToolResults)
                .toolErrors(state.allToolErrors)
                .providerMetadata(state.finalProviderMetadata)
                .build();
        return run.finish(result).then(Mono.fromSupplier(() -> {
            result.setWarnings(mergeWarnings(result.getWarnings(), run.warnings()));
            return result;
        }));
    }

    private Prompt buildPrompt(GenerateTextRequest request) {
        validateRequest(request);
        return new Prompt(buildMessages(request), buildChatOptions(request));
    }

    private Mono<ApprovalResumeResult> resumeApprovedTools(
            GenerateTextRequest request,
            List<org.springframework.ai.chat.messages.Message> providerMessages,
            List<ModelMessage> executionMessages,
            LanguageModelGenerationRun run) {
        if (request.getMessages() == null || request.getMessages().isEmpty()) {
            return Mono.just(new ApprovalResumeResult(List.of(), List.of(), List.of(), List.of()));
        }
        var resolution = approvalResolver.resolve(request.getMessages());
        if (resolution.isEmpty()) {
            return Mono.just(new ApprovalResumeResult(List.of(), List.of(), List.of(), List.of()));
        }
        var resumedContent = new ArrayList<GenerationContentPart>();
        var resumedResults = new ArrayList<ToolResult>();
        var resumedErrors = new ArrayList<ToolError>();
        var responseMessages = new ArrayList<ModelMessage>();
        return Flux.fromIterable(resolution.approvals())
                .concatMap(approval -> {
                    if (!Boolean.TRUE.equals(approval.response().approved())) {
                        resumedErrors.add(approval.deniedError());
                        return Mono.empty();
                    }
                    var stepIndex = approval.request().stepIndex() != null
                            ? approval.request().stepIndex()
                            : 0;
                    return toolExecutor
                            .execute(
                                    List.of(approval.toolCall()),
                                    request,
                                    stepIndex,
                                    executionMessages,
                                    approval.request().providerMetadata(),
                                    run)
                            .doOnNext(batch -> {
                                resumedResults.addAll(batch.results());
                                resumedErrors.addAll(batch.errors());
                            });
                })
                .then(Mono.fromSupplier(() -> {
                    if (!resumedResults.isEmpty() || !resumedErrors.isEmpty()) {
                        var parts = new ArrayList<ModelMessagePart>();
                        resumedResults.stream()
                                .map(ModelMessagePart::toolResult)
                                .forEach(parts::add);
                        resumedErrors.stream().map(ModelMessagePart::toolError).forEach(parts::add);
                        var toolMessage = ModelMessage.tool(parts);
                        executionMessages.add(toolMessage);
                        providerMessages.add(messageMapper.convert(toolMessage));
                        responseMessages.add(toolMessage);
                        resumedResults.stream()
                                .map(GenerationContentPart::toolResult)
                                .forEach(resumedContent::add);
                        resumedErrors.stream()
                                .map(GenerationContentPart::toolError)
                                .forEach(resumedContent::add);
                    }
                    return new ApprovalResumeResult(resumedContent, resumedResults, resumedErrors, responseMessages);
                }));
    }

    private GenerationResponseMetadata appendApprovalMessages(
            GenerationResponseMetadata response, List<ToolApprovalRequest> approvals) {
        return messageHistoryAssembler.appendApprovalMessages(response, approvals);
    }

    private GenerationResponseMetadata appendToolMessages(
            GenerationResponseMetadata response, List<ToolResult> results, List<ToolError> errors) {
        return messageHistoryAssembler.appendToolMessages(response, results, errors);
    }

    private GenerationResponseMetadata responseWithToolCalls(
            GenerationResponseMetadata response, String text, List<ReasoningPart> reasoning, List<ToolCall> toolCalls) {
        return messageHistoryAssembler.withToolCalls(response, text, reasoning, toolCalls);
    }

    private AssistantMessage assistantOutput(String text, List<ReasoningPart> reasoning, List<ToolCall> toolCalls) {
        var messages = messageMapper.responseMessages(text, reasoning, toolCalls);
        if (messages.isEmpty()) {
            return new AssistantMessage(text != null ? text : "");
        }
        return (AssistantMessage) messageMapper.convert(messages.getFirst());
    }

    private List<GenerationContentPart> contentWithToolCalls(
            List<GenerationContentPart> content, List<ToolCall> toolCalls) {
        var parts = new ArrayList<GenerationContentPart>();
        nullSafe(content).stream()
                .filter(part -> !PartType.isToolCall(part.getType()))
                .forEach(parts::add);
        nullSafe(toolCalls).stream().map(GenerationContentPart::toolCall).forEach(parts::add);
        return parts;
    }

    private List<ModelMessage> responseMessages(GenerationResponseMetadata response) {
        return messageHistoryAssembler.responseMessages(response);
    }

    private GenerationResponseMetadata mapResponseMetadata(
            ChatResponse response, String text, List<ReasoningPart> reasoning, List<ToolCall> toolCalls) {
        return sanitizeResponseMessages(responseMapper.mapResponseMetadata(response, text, reasoning, toolCalls));
    }

    private GenerationResponseMetadata sanitizeResponseMessages(GenerationResponseMetadata response) {
        return messageHistoryAssembler.sanitize(response);
    }

    private List<ModelMessage> responseMessages(List<GenerationStep> steps) {
        return messageHistoryAssembler.responseMessages(steps);
    }

    private TextStreamPart streamPartFromContent(GenerationContentPart part) {
        if (PartType.isToolResult(part.getType())) {
            return TextStreamPart.toolResult(ToolResult.builder()
                    .toolCallId(part.getToolCallId())
                    .toolName(part.getToolName())
                    .result(part.getResult())
                    .providerMetadata(part.getMetadata())
                    .build());
        }
        if (PartType.isToolError(part.getType())) {
            return TextStreamPart.toolError(ToolError.builder()
                    .toolCallId(part.getToolCallId())
                    .toolName(part.getToolName())
                    .errorText(part.getErrorText())
                    .providerMetadata(part.getMetadata())
                    .build());
        }
        return TextStreamPart.raw(Map.of("ignoredPartType", part.getType()));
    }

    private List<org.springframework.ai.chat.messages.Message> buildMessages(GenerateTextRequest request) {
        var messages = new ArrayList<org.springframework.ai.chat.messages.Message>();
        var requestMessages = hasText(request.getPrompt()) ? List.<ModelMessage>of() : nullSafe(request.getMessages());
        var leadingSystem = resolveLeadingSystem(request, requestMessages);
        if (hasText(leadingSystem.text())) {
            messages.add(new SystemMessage(leadingSystem.text()));
        }
        if (hasText(request.getPrompt())) {
            messages.add(new UserMessage(request.getPrompt().trim()));
        } else {
            var suppressedToolCallIds = completedApprovalToolCallIds(requestMessages);
            requestMessages.subList(leadingSystem.consumedMessageCount(), requestMessages.size()).stream()
                    .map(message -> providerMessage(message, suppressedToolCallIds))
                    .filter(Objects::nonNull)
                    .map(messageMapper::convert)
                    .forEach(messages::add);
        }
        return messages;
    }

    private ModelMessage providerMessage(ModelMessage message, Set<String> suppressedToolCallIds) {
        if (!hasProviderMessage(message, suppressedToolCallIds)) {
            return null;
        }
        if (message.getRole() == ModelMessageRole.ASSISTANT) {
            var parts = message.getContent().stream()
                    .filter(part -> PartType.isText(part.getType())
                            || PartType.isImage(part.getType())
                            || PartType.isFile(part.getType())
                            || PartType.isReasoning(part.getType())
                            || (PartType.isToolCall(part.getType())
                                    && !suppressedToolCallIds.contains(part.getToolCallId())))
                    .toList();
            return parts.isEmpty() ? null : ModelMessage.assistant(parts);
        }
        if (message.getRole() == ModelMessageRole.TOOL) {
            var parts = message.getContent().stream()
                    .filter(part -> PartType.isToolResponse(part.getType()))
                    .toList();
            return parts.isEmpty() ? null : ModelMessage.tool(parts);
        }
        return message;
    }

    private boolean hasProviderMessage(ModelMessage message, Set<String> suppressedToolCallIds) {
        if (message == null || message.getContent() == null) {
            return false;
        }
        return switch (message.getRole()) {
            case TOOL -> messageMapper.hasProviderToolResponse(message);
            case ASSISTANT ->
                message.getContent().stream()
                        .anyMatch(part -> PartType.isText(part.getType())
                                || PartType.isImage(part.getType())
                                || PartType.isFile(part.getType())
                                || PartType.isReasoning(part.getType())
                                || (PartType.isToolCall(part.getType())
                                        && !suppressedToolCallIds.contains(part.getToolCallId())));
            default -> true;
        };
    }

    private Set<String> completedApprovalToolCallIds(List<ModelMessage> messages) {
        var approvalToolCallIds = new LinkedHashMap<String, String>();
        var approvalResponseMessageIndexes = new LinkedHashMap<String, Integer>();
        var resolvedToolCallIds = new HashSet<String>();
        var safeMessages = nullSafe(messages);
        for (var index = 0; index < safeMessages.size(); index++) {
            var message = safeMessages.get(index);
            if (message == null || message.getContent() == null) {
                continue;
            }
            for (var part : message.getContent()) {
                if (PartType.isToolApprovalRequest(part.getType())) {
                    approvalToolCallIds.put(part.getApprovalId(), part.getToolCallId());
                } else if (PartType.isToolApprovalResponse(part.getType())) {
                    approvalResponseMessageIndexes.put(part.getApprovalId(), index);
                } else if (PartType.isToolResponse(part.getType()) && part.getToolCallId() != null) {
                    resolvedToolCallIds.add(part.getToolCallId());
                }
            }
        }
        var completed = new HashSet<String>();
        approvalResponseMessageIndexes.forEach((approvalId, messageIndex) -> {
            var toolCallId = approvalToolCallIds.get(approvalId);
            if (toolCallId != null
                    && !resolvedToolCallIds.contains(toolCallId)
                    && hasProviderContinuationAfter(safeMessages, messageIndex)) {
                completed.add(toolCallId);
            }
        });
        return completed;
    }

    private boolean hasProviderContinuationAfter(List<ModelMessage> messages, int messageIndex) {
        for (var index = messageIndex + 1; index < messages.size(); index++) {
            var message = messages.get(index);
            if (message == null || message.getRole() == null) {
                continue;
            }
            if (message.getRole() == ModelMessageRole.USER) {
                return true;
            }
            if (message.getRole() == ModelMessageRole.ASSISTANT && hasProviderMessage(message, Set.of())) {
                return true;
            }
        }
        return false;
    }

    private PreparedInvocation prepareInvocation(
            GenerateTextRequest baseRequest,
            List<org.springframework.ai.chat.messages.Message> currentMessages,
            List<ModelMessage> currentExecutionMessages,
            List<GenerationStep> completedSteps,
            GenerationStep completedStep,
            int stepIndex,
            StopCondition currentStopWhen) {
        var context = StepContext.builder()
                .stepIndex(stepIndex)
                .step(completedStep)
                .steps(List.copyOf(nullSafe(completedSteps)))
                .messages(List.copyOf(nullSafe(currentExecutionMessages)))
                .tools(nullSafe(baseRequest.getTools()))
                .stopWhen(currentStopWhen)
                .maxOutputTokens(baseRequest.getMaxOutputTokens())
                .temperature(baseRequest.getTemperature())
                .topP(baseRequest.getTopP())
                .topK(baseRequest.getTopK())
                .minP(baseRequest.getMinP())
                .presencePenalty(baseRequest.getPresencePenalty())
                .frequencyPenalty(baseRequest.getFrequencyPenalty())
                .repetitionPenalty(baseRequest.getRepetitionPenalty())
                .logprobs(effectiveLogprobs(baseRequest))
                .topLogprobs(baseRequest.getTopLogprobs())
                .parallelToolCalls(baseRequest.getParallelToolCalls())
                .stopSequences(baseRequest.getStopSequences())
                .seed(baseRequest.getSeed())
                .maxRetries(baseRequest.getMaxRetries())
                .build();
        var prepared = baseRequest.getPrepareStep() != null
                ? baseRequest.getPrepareStep().prepare(context)
                : null;
        if (prepared == null) {
            prepared = PreparedStep.empty();
        }
        var stepRequest = applyPreparedStep(baseRequest, prepared);
        validateActiveTools(baseRequest, prepared);
        requestValidator.validateTools(stepRequest);
        parameterValidator.validate(stepRequest);
        List<ModelMessage> executionMessages = prepared.getMessages() != null
                ? initialExecutionMessages(stepRequest)
                : new ArrayList<>(nullSafe(currentExecutionMessages));
        List<org.springframework.ai.chat.messages.Message> providerMessages =
                prepared.getMessages() != null ? buildMessages(stepRequest) : new ArrayList<>(currentMessages);
        var stopWhen = prepared.getStopWhen() != null ? prepared.getStopWhen() : currentStopWhen;
        return new PreparedInvocation(stepRequest, providerMessages, executionMessages, stopWhen);
    }

    private GenerateTextRequest applyPreparedStep(GenerateTextRequest request, PreparedStep prepared) {
        var tools = request.getTools();
        if (prepared.getActiveTools() != null) {
            var active = Set.copyOf(prepared.getActiveTools());
            tools = nullSafe(request.getTools()).stream()
                    .filter(tool -> active.contains(tool.getName()))
                    .toList();
        }
        return GenerateTextRequest.builder()
                .system(prepared.getMessages() != null ? null : request.getSystem())
                .prompt(prepared.getMessages() != null ? null : request.getPrompt())
                .messages(prepared.getMessages() != null ? prepared.getMessages() : request.getMessages())
                .maxOutputTokens(
                        prepared.getMaxOutputTokens() != null
                                ? prepared.getMaxOutputTokens()
                                : request.getMaxOutputTokens())
                .temperature(prepared.getTemperature() != null ? prepared.getTemperature() : request.getTemperature())
                .topP(prepared.getTopP() != null ? prepared.getTopP() : request.getTopP())
                .topK(prepared.getTopK() != null ? prepared.getTopK() : request.getTopK())
                .minP(prepared.getMinP() != null ? prepared.getMinP() : request.getMinP())
                .presencePenalty(
                        prepared.getPresencePenalty() != null
                                ? prepared.getPresencePenalty()
                                : request.getPresencePenalty())
                .frequencyPenalty(
                        prepared.getFrequencyPenalty() != null
                                ? prepared.getFrequencyPenalty()
                                : request.getFrequencyPenalty())
                .repetitionPenalty(
                        prepared.getRepetitionPenalty() != null
                                ? prepared.getRepetitionPenalty()
                                : request.getRepetitionPenalty())
                .logprobs(prepared.getLogprobs() != null ? prepared.getLogprobs() : effectiveLogprobs(request))
                .topLogprobs(prepared.getTopLogprobs() != null ? prepared.getTopLogprobs() : request.getTopLogprobs())
                .parallelToolCalls(
                        prepared.getParallelToolCalls() != null
                                ? prepared.getParallelToolCalls()
                                : request.getParallelToolCalls())
                .stopSequences(
                        prepared.getStopSequences() != null ? prepared.getStopSequences() : request.getStopSequences())
                .seed(prepared.getSeed() != null ? prepared.getSeed() : request.getSeed())
                .maxRetries(prepared.getMaxRetries() != null ? prepared.getMaxRetries() : request.getMaxRetries())
                .reasoning(request.getReasoning())
                .headers(request.getHeaders())
                .metadata(request.getMetadata())
                .context(request.getContext())
                .output(request.getOutput())
                .tools(tools)
                .toolChoice(prepared.getToolChoice() != null ? prepared.getToolChoice() : request.getToolChoice())
                .stopWhen(prepared.getStopWhen() != null ? prepared.getStopWhen() : request.getStopWhen())
                .prepareStep(request.getPrepareStep())
                .lifecycle(request.getLifecycle())
                .toolCallRepair(request.getToolCallRepair())
                .cancellationToken(request.getCancellationToken())
                .timeouts(request.getTimeouts())
                .build();
    }

    private static Boolean effectiveLogprobs(GenerateTextRequest request) {
        return request.getLogprobs() != null
                ? request.getLogprobs()
                : request.getTopLogprobs() != null ? Boolean.TRUE : null;
    }

    private void validateActiveTools(GenerateTextRequest request, PreparedStep prepared) {
        if (prepared.getActiveTools() == null) {
            return;
        }
        var names = nullSafe(request.getTools()).stream()
                .map(ToolDefinition::getName)
                .collect(Collectors.toSet());
        for (var name : prepared.getActiveTools()) {
            if (!names.contains(name)) {
                throw new IllegalArgumentException("prepareStep activeTools references unknown tool: " + name);
            }
        }
    }

    private List<ModelMessage> initialExecutionMessages(GenerateTextRequest request) {
        var messages = new ArrayList<ModelMessage>();
        var requestMessages = hasText(request.getPrompt()) ? List.<ModelMessage>of() : nullSafe(request.getMessages());
        var leadingSystem = resolveLeadingSystem(request, requestMessages);
        if (leadingSystem.executionMessage() != null) {
            messages.add(leadingSystem.executionMessage());
        }
        if (hasText(request.getPrompt())) {
            messages.add(ModelMessage.user(request.getPrompt().trim()));
        } else {
            messages.addAll(requestMessages.subList(leadingSystem.consumedMessageCount(), requestMessages.size()));
        }
        return messages;
    }

    private LeadingSystemMessages resolveLeadingSystem(
            GenerateTextRequest request, List<ModelMessage> requestMessages) {
        var leadingSystemCount = leadingSystemMessageCount(requestMessages);
        var segments = new ArrayList<String>();
        var merged = false;
        if (hasText(request.getSystem())) {
            segments.add(request.getSystem().trim());
            merged = true;
        }
        for (var index = 0; index < leadingSystemCount; index++) {
            var text = systemMessageText(requestMessages.get(index));
            if (hasText(text)) {
                segments.add(text);
            }
        }
        if (leadingSystemCount > 1) {
            merged = true;
        }
        var outputInstruction = structuredOutputHandler.instruction(
                request.getOutput(), providerOptions.structuredOutputSupport() != StructuredOutputSupport.JSON_SCHEMA);
        if (hasText(outputInstruction) && segments.stream().noneMatch(segment -> segment.contains(outputInstruction))) {
            segments.add(outputInstruction);
            merged = true;
        }
        if (segments.isEmpty()) {
            return new LeadingSystemMessages(null, null, leadingSystemCount);
        }
        var text = String.join("\n\n", segments);
        var executionMessage =
                !merged && leadingSystemCount == 1 ? requestMessages.getFirst() : ModelMessage.system(text);
        return new LeadingSystemMessages(text, executionMessage, leadingSystemCount);
    }

    private int leadingSystemMessageCount(List<ModelMessage> messages) {
        var count = 0;
        while (count < messages.size()) {
            var message = messages.get(count);
            if (message == null || message.getRole() != ModelMessageRole.SYSTEM) {
                break;
            }
            count++;
        }
        return count;
    }

    private String systemMessageText(ModelMessage message) {
        if (message == null || message.getContent() == null) {
            return "";
        }
        return message.getContent().stream()
                .filter(part -> part != null && PartType.isText(part.getType()) && part.getText() != null)
                .map(ModelMessagePart::getText)
                .collect(Collectors.joining());
    }

    private void validateRequest(GenerateTextRequest request) {
        requestValidator.validate(request);
        parameterValidator.validate(request);
    }

    private void assertToolCallingSupported(GenerateTextRequest request) {
        chatOptionsBuilder.assertRequestSupported(request, supportsToolCalling(), toolCallingUnsupportedMessage());
    }

    protected boolean supportsToolCalling() {
        return true;
    }

    protected boolean supportsReasoningHistory() {
        return reasoningHistorySupported;
    }

    private String toolCallingUnsupportedMessage() {
        return "Tool calling is not supported by provider type: " + providerType;
    }

    private org.springframework.ai.chat.prompt.ChatOptions buildChatOptions(GenerateTextRequest request) {
        var mappedRequest = withoutUnsupportedParameters(request);
        var options = chatOptionsBuilder.build(mappedRequest);
        var target = new ParameterMappingTarget();
        for (var entry : parameterMappings.values().entrySet()) {
            var mapping = entry.getValue();
            if (mapping == null || mapping.mode() != ModelParameterMappings.Mode.TEMPLATE) {
                continue;
            }
            var value = languageParameterValue(entry.getKey(), mappedRequest);
            parameterMappings.apply(entry.getKey(), value, target);
        }
        if (options instanceof OllamaChatOptions ollamaOptions) {
            var mapped = applyOllamaMappedValues(ollamaOptions, target, request);
            return parameterValidator.withRequestValidation(mapped);
        }
        if (!(options instanceof ChatCompletionsOptions openAiOptions)) {
            return parameterValidator.withRequestValidation(options);
        }
        var builder = openAiOptions.mutate();
        parameterValidator.applyNativeConstraints(builder);
        applyOpenAiMappedValues(builder, target.root());
        applyOpenAiUnsupportedValues(builder);
        applyMappedChatReasoning(builder, request);
        return parameterValidator.withRequestValidation(applyMessagesDefaultOutputTokens(builder.build()));
    }

    private ChatCompletionsOptions applyMessagesDefaultOutputTokens(ChatCompletionsOptions options) {
        if (messagesDefaultOutputTokens == null || hasOutputTokenValue(options)) {
            return options;
        }
        if (chatModel.getOptions() instanceof ChatCompletionsOptions defaults && hasOutputTokenValue(defaults)) {
            return options;
        }
        // Messages requires max_tokens. Bound only the protocol's implicit 4096-token default;
        // caller and administrator values must still reach the normal model-limit validation.
        return options.mutate().maxTokens(messagesDefaultOutputTokens).build();
    }

    private static Integer resolveMessagesDefaultOutputTokens(ModelRuntimeContext context) {
        if (context.adapterType() == null
                || context.adapterType().getProtocol() != AdapterProtocol.MESSAGES
                || context.parameterConstraints() == null) {
            return null;
        }
        var outputLimit = context.parameterConstraints().getOutputTokens();
        if (outputLimit == null || outputLimit <= 0) {
            return null;
        }
        return (int) Math.min(4096L, outputLimit);
    }

    private boolean hasOutputTokenValue(ChatCompletionsOptions options) {
        var extra = options.getExtraBody();
        return options.getMaxTokens() != null
                || options.getMaxCompletionTokens() != null
                || extra != null && (extra.containsKey("max_tokens") || extra.containsKey("max_completion_tokens"));
    }

    private OllamaChatOptions applyOllamaMappedValues(
            OllamaChatOptions options, ParameterMappingTarget target, GenerateTextRequest request) {
        var builder = options.mutate();
        for (var entry : parameterMappings.values().entrySet()) {
            if (shouldClearMappedParameter(entry.getKey(), entry.getValue())) {
                clearOllamaNativeValue(builder, entry.getKey());
            }
        }
        var mappedOptions = new LinkedHashMap<String, Object>();
        mappedOptions.putAll(target.root());
        mappedOptions.putAll(target.options());
        mappedOptions.remove("think");
        var mapped = builder.mappedOptions(mappedOptions).build();
        return applyOllamaReasoning(mapped, request);
    }

    private void clearOllamaNativeValue(OllamaChatOptions.Builder builder, ModelParameter parameter) {
        switch (parameter) {
            case MAX_OUTPUT_TOKENS -> builder.numPredict(null);
            case TEMPERATURE -> builder.temperature(null);
            case TOP_P -> builder.topP(null);
            case TOP_K -> builder.topK(null);
            case MIN_P -> builder.minP(null);
            case PRESENCE_PENALTY -> builder.presencePenalty(null);
            case FREQUENCY_PENALTY -> builder.frequencyPenalty(null);
            case REPETITION_PENALTY -> builder.repeatPenalty(null);
            case STOP_SEQUENCES -> builder.stop(null);
            case SEED -> builder.seed(null);
            case REASONING -> builder.think(null);
            default -> {
                // Unsupported Ollama parameters have no native option field to clear.
            }
        }
    }

    private GenerateTextRequest withoutUnsupportedParameters(GenerateTextRequest request) {
        if (request == null) {
            return null;
        }
        return GenerateTextRequest.builder()
                .system(request.getSystem())
                .prompt(request.getPrompt())
                .messages(request.getMessages())
                .maxOutputTokens(supported(ModelParameter.MAX_OUTPUT_TOKENS, request.getMaxOutputTokens()))
                .temperature(supported(ModelParameter.TEMPERATURE, request.getTemperature()))
                .topP(supported(ModelParameter.TOP_P, request.getTopP()))
                .topK(supported(ModelParameter.TOP_K, request.getTopK()))
                .minP(supported(ModelParameter.MIN_P, request.getMinP()))
                .presencePenalty(supported(ModelParameter.PRESENCE_PENALTY, request.getPresencePenalty()))
                .frequencyPenalty(supported(ModelParameter.FREQUENCY_PENALTY, request.getFrequencyPenalty()))
                .repetitionPenalty(supported(ModelParameter.REPETITION_PENALTY, request.getRepetitionPenalty()))
                .logprobs(supported(ModelParameter.LOGPROBS, effectiveLogprobs(request)))
                .topLogprobs(supported(ModelParameter.TOP_LOGPROBS, request.getTopLogprobs()))
                .parallelToolCalls(supported(ModelParameter.PARALLEL_TOOL_CALLS, request.getParallelToolCalls()))
                .stopSequences(supported(ModelParameter.STOP_SEQUENCES, request.getStopSequences()))
                .seed(supported(ModelParameter.SEED, request.getSeed()))
                .maxRetries(request.getMaxRetries())
                .reasoning(null)
                .headers(request.getHeaders())
                .metadata(request.getMetadata())
                .context(request.getContext())
                .output(parameterValidator.nativeOutput(request.getOutput()))
                .tools(parameterValidator.nativeTools(request.getTools()))
                .toolChoice(request.getToolChoice())
                .stopWhen(request.getStopWhen())
                .prepareStep(request.getPrepareStep())
                .lifecycle(request.getLifecycle())
                .toolCallRepair(request.getToolCallRepair())
                .cancellationToken(request.getCancellationToken())
                .timeouts(request.getTimeouts())
                .middleware(
                        request.getMiddleware() != null
                                ? request.getMiddleware()
                                        .toArray(run.halo.aifoundation.chat.middleware.LanguageModelMiddleware[]::new)
                                : null)
                .build();
    }

    private <T> T supported(ModelParameter parameter, T value) {
        return parameterMappings.isUnsupported(parameter) ? null : value;
    }

    private void applyMappedChatReasoning(ChatCompletionsOptions.Builder builder, GenerateTextRequest request) {
        var reasoning = request.getReasoning();
        var target = new ParameterMappingTarget();
        if (parameterMappings.applyReasoning(reasoning, target)) {
            mergeExtraBody(builder, target.root());
        }
    }

    private OllamaChatOptions applyOllamaReasoning(OllamaChatOptions options, GenerateTextRequest request) {
        var reasoning = request.getReasoning();
        var target = new ParameterMappingTarget();
        if (!parameterMappings.applyReasoning(reasoning, target)) {
            return options;
        }
        var think = target.options().get("think");
        if (think == null) {
            return options;
        }
        var builder = options.mutate();
        if (think instanceof Boolean enabled) {
            if (enabled) {
                builder.enableThinking();
            } else {
                builder.disableThinking();
            }
        } else {
            switch (think.toString().toLowerCase(java.util.Locale.ROOT)) {
                case "low" -> builder.thinkLow();
                case "medium" -> builder.thinkMedium();
                case "high" -> builder.thinkHigh();
                default -> {
                    return options;
                }
            }
        }
        return builder.build();
    }

    private void mergeExtraBody(ChatCompletionsOptions.Builder builder, Map<String, Object> values) {
        var existing = builder.build().getExtraBody();
        builder.extraBody(ProviderOptionMapMerger.merge(existing, values));
    }

    private Object languageParameterValue(ModelParameter parameter, GenerateTextRequest request) {
        return switch (parameter) {
            case MAX_OUTPUT_TOKENS -> request.getMaxOutputTokens();
            case TEMPERATURE -> request.getTemperature();
            case TOP_P -> request.getTopP();
            case TOP_K -> request.getTopK();
            case MIN_P -> request.getMinP();
            case PRESENCE_PENALTY -> request.getPresencePenalty();
            case FREQUENCY_PENALTY -> request.getFrequencyPenalty();
            case REPETITION_PENALTY -> request.getRepetitionPenalty();
            case STOP_SEQUENCES -> request.getStopSequences();
            case SEED -> request.getSeed();
            case LOGPROBS -> effectiveLogprobs(request);
            case TOP_LOGPROBS -> request.getTopLogprobs();
            case PARALLEL_TOOL_CALLS -> request.getParallelToolCalls();
            default -> null;
        };
    }

    @SuppressWarnings("unchecked")
    private void applyOpenAiMappedValues(ChatCompletionsOptions.Builder builder, Map<String, Object> values) {
        for (var entry : parameterMappings.values().entrySet()) {
            if (shouldClearMappedParameter(entry.getKey(), entry.getValue())) {
                clearOpenAiNativeValue(builder, entry.getKey());
            }
        }
        var extra = new LinkedHashMap<>(values);
        if (extra.containsKey("max_tokens")) {
            builder.maxTokens((Integer) extra.remove("max_tokens"));
        }
        if (extra.containsKey("max_completion_tokens")) {
            builder.maxCompletionTokens((Integer) extra.remove("max_completion_tokens"));
        }
        if (extra.containsKey("temperature")) {
            builder.temperature((Double) extra.remove("temperature"));
        }
        if (extra.containsKey("top_p")) {
            builder.topP((Double) extra.remove("top_p"));
        }
        if (extra.containsKey("presence_penalty")) {
            builder.presencePenalty((Double) extra.remove("presence_penalty"));
        }
        if (extra.containsKey("frequency_penalty")) {
            builder.frequencyPenalty((Double) extra.remove("frequency_penalty"));
        }
        if (extra.containsKey("stop")) {
            builder.stop((List<String>) extra.remove("stop"));
        }
        if (extra.containsKey("seed")) {
            builder.seed((Integer) extra.remove("seed"));
        }
        if (extra.containsKey("logprobs")) {
            builder.logprobs((Boolean) extra.remove("logprobs"));
        }
        if (extra.containsKey("top_logprobs")) {
            builder.topLogprobs((Integer) extra.remove("top_logprobs"));
        }
        if (extra.containsKey("parallel_tool_calls")) {
            builder.parallelToolCalls((Boolean) extra.remove("parallel_tool_calls"));
        }
        mergeExtraBody(builder, extra);
    }

    private boolean shouldClearMappedParameter(
            ModelParameter parameter, EffectiveParameterMappings.EffectiveMapping mapping) {
        if (mapping == null) {
            return false;
        }
        if (mapping.mode() != ModelParameterMappings.Mode.TEMPLATE) {
            return false;
        }
        return true;
    }

    private void clearOpenAiNativeValue(ChatCompletionsOptions.Builder builder, ModelParameter parameter) {
        switch (parameter) {
            case MAX_OUTPUT_TOKENS -> builder.maxTokens(null).maxCompletionTokens(null);
            case TEMPERATURE -> builder.temperature(null);
            case TOP_P -> builder.topP(null);
            case TOP_K -> builder.topK(null);
            case PRESENCE_PENALTY -> builder.presencePenalty(null);
            case FREQUENCY_PENALTY -> builder.frequencyPenalty(null);
            case STOP_SEQUENCES -> builder.stop(null);
            case SEED -> builder.seed(null);
            case LOGPROBS -> builder.logprobs(null);
            case TOP_LOGPROBS -> builder.topLogprobs(null);
            case PARALLEL_TOOL_CALLS -> builder.parallelToolCalls(null);
            case REASONING -> builder.reasoningEffort(null);
            default -> {
                // Parameters sent only through extraBody have no native field to clear.
            }
        }
    }

    private void applyOpenAiUnsupportedValues(ChatCompletionsOptions.Builder builder) {
        parameterMappings.values().forEach((parameter, mapping) -> {
            if (mapping == null || mapping.mode() != ModelParameterMappings.Mode.UNSUPPORTED) {
                return;
            }
            switch (parameter) {
                case MAX_OUTPUT_TOKENS -> builder.maxTokens(null).maxCompletionTokens(null);
                case TEMPERATURE -> builder.temperature(null);
                case TOP_P -> builder.topP(null);
                case TOP_K -> builder.topK(null);
                case PRESENCE_PENALTY -> builder.presencePenalty(null);
                case FREQUENCY_PENALTY -> builder.frequencyPenalty(null);
                case STOP_SEQUENCES -> builder.stop(null);
                case SEED -> builder.seed(null);
                case LOGPROBS -> builder.logprobs(null);
                case TOP_LOGPROBS -> builder.topLogprobs(null);
                case PARALLEL_TOOL_CALLS -> builder.parallelToolCalls(null);
                default -> {}
            }
        });
    }

    private Mono<ChatResponse> callProvider(
            GenerateTextRequest request, List<org.springframework.ai.chat.messages.Message> messages, int stepIndex) {
        var call = Mono.defer(() -> {
            checkCancellation(request);
            var prompt = new Prompt(messages, buildChatOptions(request));
            if (shouldUseReasoningAwareStreamCall(request)) {
                Supplier<Flux<ChatResponse>> invocation = () -> withStepDeadline(chatModel.stream(prompt), request);
                var stream = observeChatStream(stepIndex, invocation);
                return stream.collectList().map(this::aggregateStreamResponses);
            }
            Supplier<Mono<ChatResponse>> invocation =
                    () -> Mono.fromCallable(() -> chatModel.call(prompt)).subscribeOn(Schedulers.boundedElastic());
            Supplier<Mono<ChatResponse>> timedInvocation = () -> withStepTimeout(invocation.get(), request);
            return usageExecutionObserver.observe(
                    UsageUnitKind.GENERATION_STEP,
                    stepIndex,
                    timedInvocation,
                    response -> NormalizedUsage.from(response.getMetadata().getUsage()),
                    this::responseModel);
        });
        var maxRetries = maxRetries(request);
        return maxRetries <= 0 ? call : call.retryWhen(Retry.max(maxRetries).filter(this::isRetryableProviderFailure));
    }

    private int maxRetries(GenerateTextRequest request) {
        return request.getMaxRetries() != null ? request.getMaxRetries() : DEFAULT_MAX_RETRIES;
    }

    private boolean isRetryableProviderFailure(Throwable error) {
        if (error instanceof ProviderHttpException http) {
            var status = http.getStatusCode();
            return status == 408 || status == 429 || status >= 500;
        }
        if (error instanceof ProviderApiException api && api.getStatusCode() > 0) {
            var status = api.getStatusCode();
            return status == 408 || status == 429 || status >= 500;
        }
        return !(error instanceof IllegalArgumentException
                || error instanceof NullPointerException
                || error instanceof ClassCastException
                || error instanceof UnsupportedModelCapabilityException
                || error instanceof InvalidMediaContentException
                || error instanceof MediaContentTooLargeException
                || error instanceof AiGenerationCancelledException
                || error instanceof AiGenerationTimeoutException
                || error instanceof StructuredOutputSchemaException
                || error instanceof StructuredOutputValidationException
                || error instanceof TimeoutException);
    }

    private boolean shouldUseReasoningAwareStreamCall(GenerateTextRequest request) {
        return providerOptions.streamToolCallsForReasoning() && hasTools(request);
    }

    private ChatResponse aggregateStreamResponses(List<ChatResponse> responses) {
        if (responses == null || responses.isEmpty()) {
            return new ChatResponse(List.of());
        }
        var aggregation = new StreamResponseAggregation();
        for (var response : responses) {
            aggregation.accept(response);
        }
        if (!aggregation.hasOutput()) {
            return responses.get(responses.size() - 1);
        }
        return aggregation.toResponse();
    }

    private StepSnapshot mapStep(ChatResponse response, int stepIndex, GenerateTextRequest request) {
        var result = response.getResult();
        var output = result != null ? result.getOutput() : null;
        var originalText = output != null && output.getText() != null ? output.getText() : "";
        var extraction = reasoningExtractor.extract(originalText, outputMetadata(output));
        var text = extraction.text();
        var reasoning = extraction.reasoning();
        var reasoningText = reasoning.stream()
                .map(ReasoningPart::getText)
                .filter(this::hasText)
                .collect(Collectors.joining());
        var rawFinishReason = rawFinishReason(result);
        var toolCalls = output != null ? toolCallMapper.mapToolCalls(output.getToolCalls()) : List.<ToolCall>of();
        var content = stepContent(response, text, reasoning, toolCalls);
        var warnings = stepWarnings(response, request, reasoning);
        return new StepSnapshot(
                stepIndex,
                text,
                hasText(reasoningText) ? reasoningText : null,
                output != null ? output : new AssistantMessage(text),
                content,
                reasoning,
                responseMapper.mapFinishReason(rawFinishReason),
                rawFinishReason,
                responseMapper.mapUsage(response),
                toolCalls,
                warnings,
                responseMapper.mapRequestMetadata(response),
                mapResponseMetadata(response, text, reasoning, toolCalls),
                responseMapper.mapMetadata(response));
    }

    private String rawFinishReason(Generation result) {
        return result != null && result.getMetadata() != null
                ? result.getMetadata().getFinishReason()
                : null;
    }

    private List<GenerationContentPart> stepContent(
            ChatResponse response, String text, List<ReasoningPart> reasoning, List<ToolCall> toolCalls) {
        var content = new ArrayList<GenerationContentPart>();
        reasoning.stream().map(GenerationContentPart::reasoning).forEach(content::add);
        if (hasContent(text)) {
            content.add(GenerationContentPart.text(text));
        }
        content.addAll(responseMapper.sourceAndFileParts(response));
        toolCalls.stream().map(GenerationContentPart::toolCall).forEach(content::add);
        return content;
    }

    private List<GenerationWarning> stepWarnings(
            ChatResponse response, GenerateTextRequest request, List<ReasoningPart> reasoning) {
        var warnings = new ArrayList<>(responseMapper.mapWarnings(response));
        warnings.addAll(reasoningReturnedWhileDisabledWarnings(request, reasoning));
        return warnings;
    }

    private List<ReasoningPart> reasoningParts(String reasoningText, Map<String, Object> metadata) {
        var text = reasoningText != null ? reasoningText : "";
        var extracted = reasoningExtractor.extract("", metadata).reasoning().stream()
                .findFirst()
                .orElse(null);
        if (!hasText(text) && extracted == null) {
            return List.of();
        }
        return List.of(ReasoningPart.builder()
                .text(text)
                .signature(extracted != null ? extracted.getSignature() : null)
                .providerMetadata(extracted != null ? extracted.getProviderMetadata() : Map.of())
                .build());
    }

    private Map<String, Object> reasoningProviderMetadata(String reasoningContent, Map<String, Object> outputMetadata) {
        return reasoningExtractor.extract("", outputMetadata).reasoning().stream()
                .findFirst()
                .map(ReasoningPart::getProviderMetadata)
                .orElse(Map.of());
    }

    private static void mergeOutputMetadata(Map<String, Object> target, Map<String, Object> source) {
        source.forEach((key, value) -> {
            if (key == null || value == null) {
                return;
            }
            var previous = target.get(key);
            if (previous instanceof List<?> left && value instanceof List<?> right) {
                var combined = previous instanceof MergedList owned ? owned : new MergedList(left);
                combined.addAll(right);
                if (combined != previous) {
                    target.put(key, combined);
                }
            } else if (previous instanceof Map<?, ?> left && value instanceof Map<?, ?> right) {
                var combined = previous instanceof MergedMap owned ? owned : new MergedMap(left);
                mergeOutputMetadata(combined, stringKeyed(right));
                if (combined != previous) {
                    target.put(key, combined);
                }
            } else {
                target.put(key, ownedMetadataValue(value));
            }
        });
    }

    /** Accumulator-owned list so repeated chunk merges append instead of copying. */
    private static final class MergedList extends ArrayList<Object> {
        MergedList(Collection<?> values) {
            super(values.size());
            addAll(values);
        }
    }

    /** Accumulator-owned map so repeated chunk merges update nested values in place. */
    private static final class MergedMap extends LinkedHashMap<String, Object> {
        MergedMap(Map<?, ?> values) {
            values.forEach((key, value) -> {
                if (key != null && value != null) {
                    put(String.valueOf(key), value);
                }
            });
        }
    }

    private static Object ownedMetadataValue(Object value) {
        if (value instanceof List<?> list) {
            return new MergedList(list);
        }
        if (value instanceof Map<?, ?> map) {
            return new MergedMap(map);
        }
        return value;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> stringKeyed(Map<?, ?> map) {
        return (Map<String, Object>) map;
    }

    private Map<String, Object> outputMetadata(AssistantMessage output) {
        if (output == null) {
            return Map.of();
        }
        var metadata = new LinkedHashMap<String, Object>();
        if (output.getMetadata() != null) {
            output.getMetadata().forEach((key, value) -> {
                if (key != null && value != null) {
                    metadata.put(key, value);
                }
            });
        }
        var providerReasoning = providerReasoningContent(output);
        if (hasText(providerReasoning)) {
            metadata.put("reasoningContent", providerReasoning);
        }
        return metadata.isEmpty() ? Map.of() : Map.copyOf(metadata);
    }

    private String providerReasoningContent(AssistantMessage output) {
        var extractor = providerOptions.reasoningContentExtractor();
        return extractor != null ? extractor.extract(output) : null;
    }

    private void validateFinalStructuredOutput(GenerateTextRequest request, StreamStepAccumulator accumulator) {
        if (!hasStructuredOutput(request)) {
            return;
        }
        try {
            structuredOutputHandler.parse(
                    request.getOutput(), accumulator.text.toString(), diagnosticId(accumulator.providerMetadata()));
        } catch (StructuredOutputValidationException error) {
            throw enrichStructuredOutputFailure(request, accumulator, error);
        }
    }

    private StructuredOutputValidationException enrichStructuredOutputFailure(
            GenerateTextRequest request, StreamStepAccumulator accumulator, StructuredOutputValidationException error) {
        return structuredOutputHandler.enrich(
                error,
                request.getOutput(),
                accumulator.text.toString(),
                accumulator.stepIndex,
                accumulator.usage(),
                accumulator.response(),
                accumulator.finishReason(),
                accumulator.rawFinishReason);
    }

    private GenerateTextResult resultFromStreamParts(
            GenerateTextRequest request, List<TextStreamPart> parts, LanguageModelGenerationRun run) {
        var builder = new LanguageModelStreamResultBuilder();
        for (var part : parts) {
            builder.accept(part);
        }
        if (builder.errorText() != null) {
            var terminalError = run.terminalError();
            if (terminalError instanceof RuntimeException runtimeError) {
                throw runtimeError;
            }
            if (terminalError != null) {
                throw new IllegalStateException(builder.errorText(), terminalError);
            }
            if (hasStructuredOutput(request)) {
                throw new StructuredOutputValidationException(
                        builder.errorText(),
                        null,
                        request.getOutput().getType(),
                        builder.finalStepText(),
                        builder.errorValidationPath(),
                        builder.currentStepIndex(),
                        builder.usage(),
                        builder.response());
            }
            throw new IllegalStateException(builder.errorText());
        }
        StructuredOutput structuredOutput = null;
        if (hasStructuredOutput(request)) {
            try {
                structuredOutput = structuredOutputHandler.parse(
                        request.getOutput(), builder.finalStepText(), diagnosticId(builder.response()));
            } catch (StructuredOutputValidationException e) {
                throw structuredOutputHandler.enrich(
                        e,
                        request.getOutput(),
                        builder.finalStepText(),
                        builder.currentStepIndex(),
                        builder.usage(),
                        builder.response(),
                        builder.finishReason(),
                        builder.rawFinishReason());
            }
        }
        return builder.build(structuredOutput);
    }

    private TextStreamPart structuredValidationErrorPart(
            StructuredOutputValidationException error, StreamStepAccumulator accumulator) {
        var errorMetadata = new LinkedHashMap<String, Object>();
        if (error instanceof StructuredOutputTerminationException termination) {
            errorMetadata.put("finishReason", termination.getFinishReason());
            if (termination.getRawFinishReason() != null) {
                errorMetadata.put("rawFinishReason", termination.getRawFinishReason());
            }
        }
        return streamErrorPart(error.getMessage(), accumulator, error.getValidationPath(), errorMetadata);
    }

    private TextStreamPart streamErrorPart(
            String message,
            StreamStepAccumulator accumulator,
            String validationPath,
            Map<String, Object> errorMetadata) {
        var metadata = new LinkedHashMap<String, Object>();
        metadata.putAll(accumulator.providerMetadata());
        metadata.putAll(errorMetadata);
        if (validationPath != null) {
            metadata.put("validationPath", validationPath);
        }
        return TextStreamPart.builder()
                .type(PartType.ERROR)
                .errorText(message)
                .stepIndex(accumulator.stepIndex)
                .usage(accumulator.usage())
                .response(accumulator.response())
                .providerMetadata(metadata)
                .build();
    }

    private GenerateTextResult resultFromSteps(List<GenerationStep> steps, LanguageModelUsage totalUsage) {
        var safeSteps = List.copyOf(nullSafe(steps));
        var finalStep = safeSteps.isEmpty() ? null : safeSteps.get(safeSteps.size() - 1);
        var content = safeSteps.stream()
                .flatMap(step -> nullSafe(step.getContent()).stream())
                .toList();
        var warnings = safeSteps.stream()
                .flatMap(step -> nullSafe(step.getWarnings()).stream())
                .toList();
        var toolCalls = safeSteps.stream()
                .flatMap(step -> nullSafe(step.getToolCalls()).stream())
                .toList();
        var toolApprovalRequests = safeSteps.stream()
                .flatMap(step -> nullSafe(step.getToolApprovalRequests()).stream())
                .toList();
        var toolResults = safeSteps.stream()
                .flatMap(step -> nullSafe(step.getToolResults()).stream())
                .toList();
        var toolErrors = safeSteps.stream()
                .flatMap(step -> nullSafe(step.getToolErrors()).stream())
                .toList();
        var text = safeSteps.stream()
                .map(GenerationStep::getText)
                .filter(this::hasContent)
                .collect(Collectors.joining());
        var reasoning = finalStep != null ? nullSafe(finalStep.getReasoning()) : List.<ReasoningPart>of();
        var reasoningText = reasoning.stream()
                .map(ReasoningPart::getText)
                .filter(this::hasText)
                .collect(Collectors.joining());
        return GenerateTextResult.builder()
                .text(text)
                .reasoningText(hasText(reasoningText) ? reasoningText : null)
                .content(content)
                .reasoning(reasoning)
                .finishReason(finalStep != null ? finalStep.getFinishReason() : FinishReason.UNKNOWN)
                .rawFinishReason(finalStep != null ? finalStep.getRawFinishReason() : null)
                .usage(finalStep != null ? finalStep.getUsage() : null)
                .totalUsage(totalUsage)
                .warnings(warnings)
                .request(finalStep != null ? finalStep.getRequest() : null)
                .response(finalStep != null ? finalStep.getResponse() : null)
                .steps(safeSteps)
                .responseMessages(responseMessages(safeSteps))
                .toolCalls(toolCalls)
                .toolApprovalRequests(toolApprovalRequests)
                .toolResults(toolResults)
                .toolErrors(toolErrors)
                .providerMetadata(finalStep != null ? finalStep.getProviderMetadata() : Map.of())
                .build();
    }

    private LanguageModelUsage addUsage(LanguageModelUsage left, LanguageModelUsage right) {
        if (left == null) {
            return right;
        }
        if (right == null) {
            return left;
        }
        return LanguageModelUsage.builder()
                .inputTokens(sum(left.getInputTokens(), right.getInputTokens()))
                .outputTokens(sum(left.getOutputTokens(), right.getOutputTokens()))
                .reasoningTokens(sum(left.getReasoningTokens(), right.getReasoningTokens()))
                .totalTokens(sum(left.getTotalTokens(), right.getTotalTokens()))
                .build();
    }

    private <T> Mono<T> withTotalTimeout(Mono<T> mono, GenerateTextRequest request) {
        var timeout = totalTimeout(request);
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            return mono;
        }
        return mono.timeout(timeout)
                .onErrorMap(TimeoutException.class, error -> new AiGenerationTimeoutException("total", timeout, error));
    }

    private <T> Flux<T> withTotalTimeout(Flux<T> flux, GenerateTextRequest request) {
        var timeout = totalTimeout(request);
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            return flux;
        }
        return flux.timeout(timeout)
                .onErrorMap(TimeoutException.class, error -> new AiGenerationTimeoutException("total", timeout, error));
    }

    private <T> Mono<T> withStepTimeout(Mono<T> mono, GenerateTextRequest request) {
        var timeout = stepTimeout(request);
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            return mono;
        }
        return mono.timeout(timeout)
                .onErrorMap(TimeoutException.class, error -> new AiGenerationTimeoutException("step", timeout, error));
    }

    private <T> Flux<T> withStepDeadline(Flux<T> flux, GenerateTextRequest request) {
        var timeout = stepTimeout(request);
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            return flux;
        }
        // Non-streaming generation has one deadline, even when the provider emits chunks.
        // Keep the timeout inside execution observation to retain usage and record a failure.
        return flux.takeUntilOther(Mono.delay(timeout)
                .flatMap(ignored ->
                        Mono.error(new AiGenerationTimeoutException("step", timeout, new TimeoutException()))));
    }

    private <T> Flux<T> withStepTimeout(Flux<T> flux, GenerateTextRequest request) {
        var timeout = stepTimeout(request);
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            return flux;
        }
        return flux.timeout(timeout)
                .onErrorMap(TimeoutException.class, error -> new AiGenerationTimeoutException("step", timeout, error));
    }

    private Mono<Void> recordUsageFailure(Throwable error) {
        return Mono.deferContextual(contextView -> {
            var session = UsageCallSession.from(contextView);
            if (session != null) {
                UsageTelemetry.safely(() -> session.fail(error, 0));
            }
            return Mono.empty();
        });
    }

    private Duration totalTimeout(GenerateTextRequest request) {
        return request != null && request.getTimeouts() != null
                ? request.getTimeouts().getTotalTimeout()
                : null;
    }

    private Duration stepTimeout(GenerateTextRequest request) {
        return request != null && request.getTimeouts() != null
                ? request.getTimeouts().getStepTimeout()
                : null;
    }

    private void checkCancellation(GenerateTextRequest request) {
        runtimeSupport.checkCancellation(request);
    }

    private TextStreamPart terminalErrorPart(Throwable error) {
        return TextStreamPart.builder()
                .type(PartType.ERROR)
                .errorText(safeErrorMessage(error))
                .build();
    }

    private Integer sum(Integer left, Integer right) {
        if (left == null) {
            return right;
        }
        if (right == null) {
            return left;
        }
        return left + right;
    }

    private int resolvedStepLimit(GenerateTextRequest request) {
        if (request.getStopWhen() == null) {
            return SINGLE_STEP_LIMIT;
        }
        return maxMultiStepLimit;
    }

    private StopCondition resolvedStopCondition(GenerateTextRequest request) {
        if (request.getStopWhen() != null) {
            return request.getStopWhen();
        }
        return StopCondition.stepCountIs(SINGLE_STEP_LIMIT);
    }

    private boolean hasTools(GenerateTextRequest request) {
        return request != null
                && request.getTools() != null
                && !request.getTools().isEmpty();
    }

    private boolean hasStructuredOutput(GenerateTextRequest request) {
        return request != null
                && request.getOutput() != null
                && request.getOutput().getType() != null
                && request.getOutput().getType() != OutputType.TEXT;
    }

    private String diagnosticId(GenerationResponseMetadata response) {
        return response != null ? diagnosticId(response.getMetadata()) : null;
    }

    private String diagnosticId(Map<String, Object> metadata) {
        if (metadata == null) {
            return null;
        }
        var value = metadata.get(AiFoundationDiagnostics.CORRELATION_ID_KEY);
        return value != null ? value.toString() : null;
    }

    private <T> List<T> nullSafe(List<T> list) {
        return list != null ? list : List.of();
    }

    private Flux<TextStreamPart> mapStreamResponse(
            GenerateTextRequest request,
            LanguageModelGenerationRun run,
            ChatResponse response,
            SimpleStreamState state) {
        var parts = new ArrayList<TextStreamPart>();
        state.lastResponse = response;
        if (responseMapper.mapUsage(response) != null) {
            state.usageResponse = response;
        }
        var result = response.getResult();
        if (result != null) {
            mergeOutputMetadata(state.outputMetadata, outputMetadata(result.getOutput()));
        }
        var extraction = streamExtraction(response);
        var text = extraction.text();
        var reasoning = extraction.reasoningText();
        if (hasContent(reasoning)) {
            state.reasoning.append(reasoning);
            if (state.textStarted.get()) {
                state.textStarted.set(false);
                parts.add(TextStreamPart.textEnd(state.textId));
            }
            if (!state.reasoningStarted.get()) {
                state.reasoningStarted.set(true);
                parts.add(TextStreamPart.reasoningStart(state.reasoningId));
            }
            parts.add(TextStreamPart.reasoningDelta(
                    state.reasoningId,
                    reasoning,
                    reasoningProviderMetadata(
                            reasoning, response.getResult().getOutput().getMetadata())));
        }
        if (hasContent(text)) {
            state.text.append(text);
            if (state.reasoningStarted.get()) {
                state.reasoningStarted.set(false);
                parts.add(TextStreamPart.reasoningEnd(state.reasoningId));
            }
            if (!state.textStarted.get()) {
                state.textStarted.set(true);
                parts.add(TextStreamPart.textStart(state.textId));
            }
            parts.add(TextStreamPart.textDelta(state.textId, text));
        }
        responseMapper.sourceAndFileParts(response).stream()
                .map(responseMapper::streamPart)
                .forEach(parts::add);

        var rawFinishReason = responseMapper.extractFinishReason(response);
        if (responseMapper.isFinish(rawFinishReason) && state.finished.compareAndSet(false, true)) {
            var finishReason = responseMapper.mapFinishReason(rawFinishReason);
            var usage = responseMapper.mapUsage(response);
            if (usage == null && state.usageResponse != null) {
                usage = responseMapper.mapUsage(state.usageResponse);
            }
            var rawDiagnostic = responseMapper.sanitizedRawDiagnostic(response);
            if (!rawDiagnostic.isEmpty()) {
                parts.add(TextStreamPart.raw(rawDiagnostic));
            }
            if (state.reasoningStarted.get()) {
                state.reasoningStarted.set(false);
                parts.add(TextStreamPart.reasoningEnd(state.reasoningId));
            }
            if (state.textStarted.get()) {
                state.textStarted.set(false);
                parts.add(TextStreamPart.textEnd(state.textId));
            }
            var accumulatedText = state.text.toString();
            var accumulatedReasoning = state.reasoning.toString();
            var reasoningParts = reasoningParts(accumulatedReasoning, state.outputMetadata);
            var warnings = mergeWarnings(
                    mergeWarnings(responseMapper.mapWarnings(response), requestWarnings(request)),
                    mergeWarnings(run.warnings(), reasoningReturnedWhileDisabledWarnings(request, reasoningParts)));
            parts.add(TextStreamPart.finishStep(
                    0,
                    finishReason,
                    rawFinishReason,
                    usage,
                    warnings,
                    responseMapper.mapRequestMetadata(response),
                    mapResponseMetadata(response, accumulatedText, reasoningParts, List.of()),
                    responseMapper.mapMetadata(response)));
            var step = GenerationStep.builder()
                    .stepIndex(0)
                    .text(accumulatedText)
                    .reasoningText(hasText(accumulatedReasoning) ? accumulatedReasoning : null)
                    .reasoning(reasoningParts)
                    .finishReason(finishReason)
                    .rawFinishReason(rawFinishReason)
                    .usage(usage)
                    .warnings(warnings)
                    .request(responseMapper.mapRequestMetadata(response))
                    .response(mapResponseMetadata(response, accumulatedText, reasoningParts, List.of()))
                    .providerMetadata(responseMapper.mapMetadata(response))
                    .build();
            step.setResponseMessages(responseMessages(step.getResponse()));
            var generationResult = GenerateTextResult.builder()
                    .text(accumulatedText)
                    .reasoningText(hasText(accumulatedReasoning) ? accumulatedReasoning : null)
                    .finishReason(finishReason)
                    .rawFinishReason(rawFinishReason)
                    .usage(usage)
                    .totalUsage(usage)
                    .warnings(step.getWarnings())
                    .request(step.getRequest())
                    .response(step.getResponse())
                    .steps(List.of(step))
                    .responseMessages(responseMessages(List.of(step)))
                    .providerMetadata(step.getProviderMetadata())
                    .build();
            parts.add(TextStreamPart.finish(finishReason, rawFinishReason, usage));
            return run.stepFinish(0, step, List.of(step))
                    .then(run.finish(generationResult))
                    .thenMany(Flux.fromIterable(parts));
        }
        return Flux.fromIterable(parts);
    }

    private ReasoningContentExtractor.Extraction streamExtraction(ChatResponse response) {
        var result = response.getResult();
        var output = result != null ? result.getOutput() : null;
        return reasoningExtractor.extractStreamDelta(responseMapper.extractText(response), outputMetadata(output));
    }

    private String extractReasoning(ChatResponse response) {
        var result = response.getResult();
        if (result == null || result.getOutput() == null) {
            return "";
        }
        var reasoning = reasoningExtractor
                .extract("", outputMetadata(result.getOutput()))
                .reasoning();
        if (reasoning.isEmpty()) {
            return "";
        }
        return reasoning.stream()
                .map(ReasoningPart::getText)
                .filter(this::hasText)
                .collect(Collectors.joining());
    }

    private List<GenerationWarning> requestWarnings(GenerateTextRequest request) {
        var warnings = new ArrayList<GenerationWarning>();
        if (request != null) {
            addUnsupportedParameterWarnings(warnings, request);
            addReasoningMappingWarning(warnings, request);
        }
        var structuredOutputSupport = providerOptions.structuredOutputSupport();
        var outputType = hasStructuredOutput(request) ? request.getOutput().getType() : null;
        var nativeObjectShape = outputType == OutputType.OBJECT || outputType == OutputType.JSON;
        var requiresPromptGuidance = hasStructuredOutput(request)
                && (structuredOutputSupport == StructuredOutputSupport.PROMPT_ONLY || !nativeObjectShape);
        if (requiresPromptGuidance) {
            warnings.add(warning(
                    WARNING_STRUCTURED_OUTPUT_PROMPT_GUIDANCE,
                    "Structured output is guided by prompt instructions because the provider's "
                            + "native format cannot represent the requested top-level output shape."));
        }
        if (hasStructuredOutput(request)
                && Boolean.TRUE.equals(request.getOutput().getStrict())
                && (structuredOutputSupport != StructuredOutputSupport.JSON_SCHEMA
                        || outputType != OutputType.OBJECT)) {
            warnings.add(warning(
                    WARNING_STRUCTURED_OUTPUT_STRICT_NOT_GUARANTEED,
                    "Strict structured output was requested, but provider-native strict schema "
                            + "enforcement is not available for this adapter."));
        }
        if (request != null
                && request.getTools() != null
                && providerOptions.toolCallingChatOptionsFactory() == null
                && request.getTools().stream()
                        .anyMatch(tool -> tool != null
                                && tool.getInputExamples() != null
                                && !tool.getInputExamples().isEmpty())) {
            warnings.add(warning(
                    WARNING_TOOL_INPUT_EXAMPLES_IGNORED,
                    "Tool input examples are ignored by the default tool adapter."));
        }
        if (request != null
                && request.getTools() != null
                && !providerOptions.nativeStrictToolSchemas()
                && request.getTools().stream()
                        .anyMatch(tool -> tool != null && Boolean.TRUE.equals(tool.getStrict()))) {
            warnings.add(warning(
                    WARNING_TOOL_STRICT_SCHEMA_DOWNGRADED,
                    "Strict tool input schema was requested, but this provider adapter does not "
                            + "support native strict schema metadata. Local tool input validation still "
                            + "applies."));
        }
        return warnings;
    }

    private void addUnsupportedParameterWarnings(List<GenerationWarning> warnings, GenerateTextRequest request) {
        parameterMappings.values().forEach((parameter, mapping) -> {
            if (mapping == null) {
                return;
            }
            if (mapping.mode() != ModelParameterMappings.Mode.UNSUPPORTED) {
                return;
            }
            if (languageParameterValue(parameter, request) == null) {
                return;
            }
            warnings.add(parameterMappings.unsupportedDiagnostic(parameter).languageWarning());
        });
    }

    private void addReasoningMappingWarning(List<GenerationWarning> warnings, GenerateTextRequest request) {
        var reasoning = request.getReasoning();
        if (reasoning == null || !reasoning.isExplicit()) {
            return;
        }
        var mapping = parameterMappings.get(ModelParameter.REASONING);
        var unsupported = mapping == null || mapping.mode() == ModelParameterMappings.Mode.UNSUPPORTED;
        var cannotExpress = mapping != null
                && mapping.mode() == ModelParameterMappings.Mode.TEMPLATE
                && !parameterMappings.canApplyReasoning(reasoning);
        if (!unsupported && !cannotExpress) {
            return;
        }
        warnings.add(parameterMappings
                .unsupportedDiagnostic(ModelParameter.REASONING)
                .languageWarning());
    }

    private List<GenerationWarning> reasoningReturnedWhileDisabledWarnings(
            GenerateTextRequest request, List<ReasoningPart> reasoning) {
        if (request == null
                || request.getReasoning() == null
                || request.getReasoning().getMode() != ReasoningOptions.Mode.DISABLED
                || reasoning == null
                || reasoning.isEmpty()) {
            return List.of();
        }
        return List.of(warning(
                WARNING_REASONING_RETURNED_WHILE_DISABLED,
                "Reasoning content was returned even though reasoning was explicitly disabled."));
    }

    private List<GenerationWarning> mergeWarnings(List<GenerationWarning> left, List<GenerationWarning> right) {
        if ((left == null || left.isEmpty()) && (right == null || right.isEmpty())) {
            return List.of();
        }
        var warnings = new ArrayList<GenerationWarning>();
        warnings.addAll(nullSafe(left));
        warnings.addAll(nullSafe(right));
        return warnings;
    }

    private GenerationWarning warning(String code, String message) {
        return GenerationWarning.builder()
                .code(code)
                .message(message)
                .providerMetadata(Map.of())
                .build();
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private boolean hasContent(String value) {
        return value != null && !value.isEmpty();
    }

    private String safeErrorMessage(Throwable e) {
        return e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName();
    }

    private final class UsageAccumulator {
        private LanguageModelUsage usage;

        void add(LanguageModelUsage next) {
            usage = addUsage(usage, next);
        }

        LanguageModelUsage usage() {
            return usage;
        }
    }

    private void mergeToolCalls(List<AssistantMessage.ToolCall> target, List<AssistantMessage.ToolCall> incoming) {
        if (incoming == null || incoming.isEmpty()) {
            return;
        }
        for (var call : incoming) {
            if (call == null) {
                continue;
            }
            if (hasText(call.id())) {
                var replaced = false;
                for (var index = 0; index < target.size(); index++) {
                    if (call.id().equals(target.get(index).id())) {
                        target.set(index, call);
                        replaced = true;
                        break;
                    }
                }
                if (!replaced) {
                    target.add(call);
                }
            } else {
                target.add(call);
            }
        }
    }

    private static final class SimpleStreamState {
        private final String textId = "txt_" + UUID.randomUUID().toString().replace("-", "");
        private final String reasoningId = "rsn_" + UUID.randomUUID().toString().replace("-", "");
        private final AtomicBoolean finished = new AtomicBoolean(false);
        private final AtomicBoolean textStarted = new AtomicBoolean(false);
        private final AtomicBoolean reasoningStarted = new AtomicBoolean(false);
        private final StringBuilder text = new StringBuilder();
        private final StringBuilder reasoning = new StringBuilder();
        private final Map<String, Object> outputMetadata = new LinkedHashMap<>();
        private ChatResponse lastResponse;
        private ChatResponse usageResponse;
    }

    private final class StreamResponseAggregation {
        private final StringBuilder text = new StringBuilder();
        private final StringBuilder reasoning = new StringBuilder();
        private final Map<String, Object> outputMetadata = new LinkedHashMap<>();
        private final List<AssistantMessage.ToolCall> toolCalls = new ArrayList<>();
        private ChatResponse lastResponse;
        private ChatResponse usageResponse;
        private String finishReason;

        void accept(ChatResponse response) {
            if (UsageTelemetry.safely(
                    () -> NormalizedUsage.from(response.getMetadata().getUsage())
                                    .quality()
                            != run.halo.aifoundation.service.observation.UsageQuality.MISSING,
                    false)) {
                usageResponse = response;
            }
            var result = response.getResult();
            if (result == null || result.getOutput() == null) {
                return;
            }
            lastResponse = response;
            var output = result.getOutput();
            appendText(output);
            appendReasoning(output);
            replaceToolCalls(output);
            rememberFinishReason(result);
        }

        boolean hasOutput() {
            return lastResponse != null;
        }

        ChatResponse toResponse() {
            var extraction = reasoningExtractor.extract(text.toString(), reasoningMetadata());
            var properties = new LinkedHashMap<>(outputMetadata);
            // Chunk metadata holds only the last delta; use the accumulated reasoning text.
            properties.remove("reasoning");
            properties.remove("reasoningContent");
            properties.remove("reasoning_content");
            if (hasText(extraction.reasoningText())) {
                properties.put("reasoningContent", extraction.reasoningText());
            }
            var output = AssistantMessage.builder()
                    .content(extraction.text())
                    .properties(properties)
                    .toolCalls(toolCalls)
                    .build();
            var generationMetadata =
                    ChatGenerationMetadata.builder().finishReason(finishReason).build();
            return new ChatResponse(
                    List.of(new Generation(output, generationMetadata)),
                    usageResponse != null ? usageResponse.getMetadata() : lastResponse.getMetadata());
        }

        private void appendText(AssistantMessage output) {
            if (hasContent(output.getText())) {
                text.append(output.getText());
            }
        }

        private void appendReasoning(AssistantMessage output) {
            var metadata = outputMetadata(output);
            mergeOutputMetadata(outputMetadata, metadata);
            var extraction = reasoningExtractor.extractStreamDelta("", metadata);
            if (hasContent(extraction.reasoningText())) {
                reasoning.append(extraction.reasoningText());
            }
        }

        private void replaceToolCalls(AssistantMessage output) {
            mergeToolCalls(toolCalls, output.getToolCalls());
        }

        private void rememberFinishReason(Generation result) {
            if (result.getMetadata() != null && hasText(result.getMetadata().getFinishReason())) {
                finishReason = result.getMetadata().getFinishReason();
            }
        }

        private Map<String, Object> reasoningMetadata() {
            return hasText(reasoning.toString()) ? Map.of("reasoning", reasoning.toString()) : Map.of();
        }
    }

    private record ToolStreamLoop(
            GenerateTextRequest request,
            List<org.springframework.ai.chat.messages.Message> messages,
            List<ModelMessage> executionMessages,
            UsageAccumulator totalUsage,
            List<GenerationStep> completedSteps,
            StopCondition stopWhen,
            LanguageModelGenerationRun run) {
        ToolStreamLoop next(
                GenerateTextRequest request,
                List<org.springframework.ai.chat.messages.Message> messages,
                List<ModelMessage> executionMessages,
                StopCondition stopWhen) {
            return new ToolStreamLoop(request, messages, executionMessages, totalUsage, completedSteps, stopWhen, run);
        }
    }

    private final class StreamStepAccumulator {
        private final int stepIndex;
        private final String textId = "txt_" + UUID.randomUUID().toString().replace("-", "");
        private final String reasoningId = "rsn_" + UUID.randomUUID().toString().replace("-", "");
        private final StringBuilder text = new StringBuilder();
        private final StringBuilder reasoning = new StringBuilder();
        private final Map<String, Object> outputMetadata = new LinkedHashMap<>();
        private final ArrayList<AssistantMessage.ToolCall> toolCalls = new ArrayList<>();
        private final Map<Integer, StreamedToolInput> streamedToolInputs = new LinkedHashMap<>();
        private ChatResponse lastResponse;
        private ChatResponse usageResponse;
        private String rawFinishReason;
        private boolean textStarted;
        private boolean reasoningStarted;
        private boolean failed;

        StreamStepAccumulator(int stepIndex) {
            this.stepIndex = stepIndex;
        }

        StreamedToolInput startToolInput(int index, String toolCallId, String toolName) {
            var input = new StreamedToolInput(
                    "input_" + UUID.randomUUID().toString().replace("-", ""), toolCallId, toolName);
            streamedToolInputs.put(index, input);
            return input;
        }

        StreamedToolInput toolInput(int index) {
            var input = streamedToolInputs.get(index);
            if (input == null) {
                throw new IllegalStateException("Tool input delta arrived before start for provider index " + index);
            }
            return input;
        }

        StreamedToolInput endToolInput(int index) {
            return toolInput(index);
        }

        Set<String> streamedInputCallIds() {
            return streamedToolInputs.values().stream()
                    .map(StreamedToolInput::toolCallId)
                    .collect(Collectors.toUnmodifiableSet());
        }

        void accept(ChatResponse response) {
            if (response == null) {
                return;
            }
            lastResponse = response;
            if (responseMapper.mapUsage(response) != null) {
                usageResponse = response;
            }
            var result = response.getResult();
            if (result == null) {
                return;
            }
            var output = result.getOutput();
            if (output != null) {
                if (hasContent(output.getText())) {
                    text.append(output.getText());
                }
                if (output.getMetadata() != null) {
                    var metadata = outputMetadata(output);
                    mergeOutputMetadata(outputMetadata, metadata);
                    var extraction = reasoningExtractor.extractStreamDelta("", metadata);
                    if (hasContent(extraction.reasoningText())) {
                        reasoning.append(extraction.reasoningText());
                    }
                }
                mergeToolCalls(toolCalls, output.getToolCalls());
            }
            if (result.getMetadata() != null && hasText(result.getMetadata().getFinishReason())) {
                rawFinishReason = result.getMetadata().getFinishReason();
            }
        }

        AssistantMessage output(List<ToolCall> toolCalls) {
            return assistantOutput(text.toString(), reasoningParts(), toolCalls);
        }

        List<ToolCall> toolCalls() {
            return toolCallMapper.mapToolCalls(toolCalls);
        }

        List<ReasoningPart> reasoningParts() {
            return LanguageModelImpl.this.reasoningParts(reasoning.toString(), outputMetadata);
        }

        FinishReason finishReason() {
            return responseMapper.mapFinishReason(rawFinishReason);
        }

        LanguageModelUsage usage() {
            var source = usageResponse != null ? usageResponse : lastResponse;
            return source != null ? responseMapper.mapUsage(source) : null;
        }

        List<GenerationWarning> warnings() {
            return lastResponse != null ? responseMapper.mapWarnings(lastResponse) : List.of();
        }

        GenerationRequestMetadata request() {
            return lastResponse != null
                    ? responseMapper.mapRequestMetadata(lastResponse)
                    : GenerationRequestMetadata.builder()
                            .metadata(Map.of("providerType", providerType))
                            .build();
        }

        GenerationResponseMetadata response() {
            return response(toolCalls());
        }

        GenerationResponseMetadata response(List<ToolCall> toolCalls) {
            return lastResponse != null
                    ? mapResponseMetadata(lastResponse, text.toString(), reasoningParts(), toolCalls)
                    : sanitizeResponseMessages(GenerationResponseMetadata.builder()
                            .messages(messageMapper.responseMessages(text.toString(), reasoningParts(), toolCalls))
                            .metadata(Map.of("providerType", providerType))
                            .build());
        }

        Map<String, Object> providerMetadata() {
            return lastResponse != null ? responseMapper.mapMetadata(lastResponse) : Map.of();
        }
    }

    private record StreamedToolInput(String inputId, String toolCallId, String toolName) {}

    private record StepSnapshot(
            int stepIndex,
            String text,
            String reasoningText,
            AssistantMessage output,
            List<GenerationContentPart> content,
            List<ReasoningPart> reasoning,
            FinishReason finishReason,
            String rawFinishReason,
            LanguageModelUsage usage,
            List<ToolCall> toolCalls,
            List<GenerationWarning> warnings,
            GenerationRequestMetadata request,
            GenerationResponseMetadata response,
            Map<String, Object> providerMetadata) {}

    private record LeadingSystemMessages(String text, ModelMessage executionMessage, int consumedMessageCount) {}

    private record PreparedInvocation(
            GenerateTextRequest request,
            List<org.springframework.ai.chat.messages.Message> messages,
            List<ModelMessage> executionMessages,
            StopCondition stopWhen) {}

    private static final class NonStreamingGenerationState {
        private final ArrayList<GenerationStep> steps = new ArrayList<>();
        private final ArrayList<GenerationContentPart> allContent = new ArrayList<>();
        private final ArrayList<GenerationWarning> allWarnings = new ArrayList<>();
        private final ArrayList<ToolCall> allToolCalls = new ArrayList<>();
        private final ArrayList<ToolApprovalRequest> allToolApprovalRequests = new ArrayList<>();
        private final ArrayList<ToolResult> allToolResults = new ArrayList<>();
        private final ArrayList<ToolError> allToolErrors = new ArrayList<>();
        private final ArrayList<ModelMessage> allResponseMessages = new ArrayList<>();
        private final ArrayList<ToolResult> resumedResults = new ArrayList<>();
        private final ArrayList<ToolError> resumedErrors = new ArrayList<>();
        private LanguageModelUsage totalUsage;
        private FinishReason finalFinishReason = FinishReason.UNKNOWN;
        private String finalRawFinishReason;
        private Map<String, Object> finalProviderMetadata = Map.of();
        private GenerationRequestMetadata finalRequestMetadata;
        private GenerationResponseMetadata finalResponseMetadata;
    }

    private record ApprovalResumeResult(
            List<GenerationContentPart> content,
            List<ToolResult> results,
            List<ToolError> errors,
            List<ModelMessage> responseMessages) {}
}
