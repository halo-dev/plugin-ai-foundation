package run.halo.aifoundation.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import run.halo.aifoundation.chat.FinishReason;
import run.halo.aifoundation.chat.GenerateTextRequest;
import run.halo.aifoundation.chat.GenerateTextResult;
import run.halo.aifoundation.chat.LanguageModel;
import run.halo.aifoundation.chat.StreamTextResult;
import run.halo.aifoundation.chat.middleware.LanguageModelMiddlewares;
import run.halo.aifoundation.control.CancellationSource;
import run.halo.aifoundation.exception.AiGenerationCancelledException;
import run.halo.aifoundation.message.ModelMessage;
import run.halo.aifoundation.part.PartType;
import run.halo.aifoundation.part.TextStreamPart;
import run.halo.aifoundation.source.RetrievedContext;
import run.halo.aifoundation.source.RetrievedSource;

class RagLanguageModelMiddlewareRegressionTest {

    @Test
    void doesNotMutateCallerRequestAcrossPlacements() {
        for (var placement : RagPromptPlacement.values()) {
            var capturedRequest = new AtomicReference<GenerateTextRequest>();
            var model = LanguageModelMiddlewares.wrap(
                    new StubLanguageModel(capturedRequest),
                    RagMiddlewares.rag(RagMiddlewareOptions.defaults(request -> Mono.just(RetrievedContext.builder()
                                    .sources(List.of(source("s1", "Halo RAG context")))
                                    .build()))
                            .toBuilder()
                            .promptPlacement(placement)
                            .build()));

            var originalMessages = List.of(ModelMessage.user("Original question"));
            var original = GenerateTextRequest.builder()
                    .system("Original system")
                    .messages(originalMessages)
                    .temperature(0.4)
                    .maxOutputTokens(256)
                    .metadata(Map.of("traceId", "trace-1"))
                    .build();

            StepVerifier.create(model.generateText(original)).expectNextCount(1).verifyComplete();

            assertThat(original.getSystem()).isEqualTo("Original system");
            assertThat(original.getPrompt()).isNull();
            assertThat(original.getMessages()).isEqualTo(originalMessages);
            assertThat(capturedRequest.get()).isNotSameAs(original);
            assertThat(capturedRequest.get().getTemperature()).isEqualTo(0.4);
            assertThat(capturedRequest.get().getMaxOutputTokens()).isEqualTo(256);
            assertThat(capturedRequest.get().getMetadata()).containsEntry("traceId", "trace-1");
        }
    }

    @Test
    void passesAllFilteredCandidatesToRerankerBeforeApplyingMaxResults() {
        var rerankInputCount = new AtomicInteger();
        var capturedRequest = new AtomicReference<GenerateTextRequest>();
        var model = LanguageModelMiddlewares.wrap(
                new StubLanguageModel(capturedRequest),
                RagMiddlewares.rag(RagMiddlewareOptions.defaults(request -> Mono.just(RetrievedContext.builder()
                                .sources(List.of(
                                        source("s1", "doc 1"),
                                        source("s2", "doc 2"),
                                        source("s3", "doc 3"),
                                        source("s4", "doc 4"),
                                        source("s5", "doc 5")))
                                .build()))
                        .toBuilder()
                        .maxResults(2)
                        .reranker(request -> {
                            rerankInputCount.set(request.getSources().size());
                            var reversed = new ArrayList<>(request.getSources());
                            java.util.Collections.reverse(reversed);
                            return Mono.just(reversed);
                        })
                        .build()));

        StepVerifier.create(model.generateText("Find best docs"))
                .assertNext(result ->
                        assertThat(result.getSources()).extracting("id").containsExactly("s5", "s4"))
                .verifyComplete();

        assertThat(rerankInputCount).hasValue(5);
        assertThat(capturedRequest.get().getPrompt())
                .contains("doc 5")
                .contains("doc 4")
                .doesNotContain("doc 1");
    }

    @Test
    void rerankFallbackCapsSourcesAndPropagatesWarningToResultAndStreamFinishStep() {
        var model = LanguageModelMiddlewares.wrap(
                new StubLanguageModel(new AtomicReference<>()),
                RagMiddlewares.rag(RagMiddlewareOptions.defaults(request -> Mono.just(RetrievedContext.builder()
                                .sources(List.of(source("s1", "doc 1"), source("s2", "doc 2"), source("s3", "doc 3")))
                                .build()))
                        .toBuilder()
                        .maxResults(2)
                        .reranker(request -> Mono.error(new IllegalStateException("reranker down")))
                        .rerankFailurePolicy(RagFailurePolicy.USE_RETRIEVED_ORDER)
                        .build()));

        StepVerifier.create(model.generateText("Hello"))
                .assertNext(result -> {
                    assertThat(result.getSources()).extracting("id").containsExactly("s1", "s2");
                    assertThat(result.getWarnings()).extracting("code").contains("rag-rerank-fallback");
                })
                .verifyComplete();

        var stream =
                model.streamText(GenerateTextRequest.builder().prompt("Hello").build());
        var finishStep = stream.fullStream()
                .filter(part -> PartType.FINISH_STEP.equals(part.getType()))
                .blockFirst();
        assertThat(finishStep).isNotNull();
        assertThat(finishStep.getWarnings()).extracting("code").contains("rag-rerank-fallback");

        StepVerifier.create(stream.result())
                .assertNext(result -> {
                    assertThat(result.getSources()).extracting("id").containsExactly("s1", "s2");
                    assertThat(result.getWarnings()).extracting("code").contains("rag-rerank-fallback");
                })
                .verifyComplete();
    }

    @Test
    void honorsCancellationBeforeRetrievalWithoutFallingBack() {
        var retrieverCalls = new AtomicInteger();
        var modelCalls = new AtomicInteger();
        var cancellation = new CancellationSource();
        cancellation.cancel();
        var model = LanguageModelMiddlewares.wrap(
                new StubLanguageModel(new AtomicReference<>(), modelCalls),
                RagMiddlewares.rag(RagMiddlewareOptions.defaults(request -> {
                            retrieverCalls.incrementAndGet();
                            return Mono.just(RetrievedContext.builder()
                                    .sources(List.of(source("s1", "doc 1")))
                                    .build());
                        })
                        .toBuilder()
                        .retrievalFailurePolicy(RagFailurePolicy.CONTINUE_WITHOUT_CONTEXT)
                        .build()));

        StepVerifier.create(model.generateText(GenerateTextRequest.builder()
                        .prompt("Cancelled")
                        .cancellationToken(cancellation.token())
                        .build()))
                .expectError(AiGenerationCancelledException.class)
                .verify();

        assertThat(retrieverCalls).hasValue(0);
        assertThat(modelCalls).hasValue(0);
    }

    @Test
    void isolatesLifecycleCallbackFailuresWithoutAbortingGeneration() {
        var lifecycle = new RagLifecycle() {
            @Override
            public Mono<Void> onRetrievalStart(RagLifecycleEvent event) {
                throw new IllegalStateException("sync hook failure");
            }

            @Override
            public Mono<Void> onRetrievalFinish(RagLifecycleEvent event) {
                return Mono.error(new IllegalStateException("async hook failure"));
            }

            @Override
            public Mono<Void> onRerankStart(RagLifecycleEvent event) {
                return Mono.error(new IllegalStateException("rerank start failure"));
            }

            @Override
            public Mono<Void> onRerankFinish(RagLifecycleEvent event) {
                return Mono.error(new IllegalStateException("rerank finish failure"));
            }

            @Override
            public Mono<Void> onContextPacked(RagLifecycleEvent event) {
                return Mono.error(new IllegalStateException("context hook failure"));
            }
        };
        var model = LanguageModelMiddlewares.wrap(
                new StubLanguageModel(new AtomicReference<>()),
                RagMiddlewares.rag(RagMiddlewareOptions.defaults(request -> Mono.just(RetrievedContext.builder()
                                .sources(List.of(source("s1", "Halo context")))
                                .build()))
                        .toBuilder()
                        .reranker(request -> Mono.just(request.getSources()))
                        .lifecycle(lifecycle)
                        .build()));

        StepVerifier.create(model.generateText("Halo"))
                .assertNext(result ->
                        assertThat(result.getSources()).extracting("id").containsExactly("s1"))
                .verifyComplete();
    }

    @Test
    void rerankerReturningEmptySourcesHonorsEmptyContextPolicy() {
        var modelCalls = new AtomicInteger();
        var model = LanguageModelMiddlewares.wrap(
                new StubLanguageModel(new AtomicReference<>(), modelCalls),
                RagMiddlewares.rag(RagMiddlewareOptions.defaults(request -> Mono.just(RetrievedContext.builder()
                                .sources(List.of(source("s1", "doc 1")))
                                .build()))
                        .toBuilder()
                        .reranker(request -> Mono.just(List.of()))
                        .emptyContextPolicy(RagEmptyContextPolicy.SKIP_MODEL)
                        .emptyContextText("No relevant context after rerank.")
                        .build()));

        StepVerifier.create(model.generateText("Hello"))
                .assertNext(result -> assertThat(result.getText()).isEqualTo("No relevant context after rerank."))
                .verifyComplete();
        assertThat(modelCalls).hasValue(0);
    }

    @Test
    void newUserMessagePlacementPreservesOriginalPrompt() {
        var capturedRequest = new AtomicReference<GenerateTextRequest>();
        var model = LanguageModelMiddlewares.wrap(
                new StubLanguageModel(capturedRequest),
                RagMiddlewares.rag(RagMiddlewareOptions.defaults(request -> Mono.just(RetrievedContext.builder()
                                .sources(List.of(source("s1", "Halo docs")))
                                .build()))
                        .toBuilder()
                        .promptPlacement(RagPromptPlacement.NEW_USER_MESSAGE)
                        .build()));

        var original = GenerateTextRequest.builder().prompt("What is Halo?").build();
        StepVerifier.create(model.generateText(original)).expectNextCount(1).verifyComplete();

        assertThat(original.getPrompt()).isEqualTo("What is Halo?");
        assertThat(original.getMessages()).isNull();
        assertThat(capturedRequest.get().getPrompt()).isNull();
        assertThat(capturedRequest.get().getMessages()).hasSize(2);
        assertThat(capturedRequest
                        .get()
                        .getMessages()
                        .get(0)
                        .getContent()
                        .getFirst()
                        .getText())
                .isEqualTo("What is Halo?");
        assertThat(capturedRequest
                        .get()
                        .getMessages()
                        .get(1)
                        .getContent()
                        .getFirst()
                        .getText())
                .contains("Halo docs");
    }

    @Test
    void copyRequestCopiesAllDeclaredGenerateTextRequestFields() throws Exception {
        var middleware = new RagLanguageModelMiddleware(RagMiddlewareOptions.defaults(request -> Mono.empty()));
        var original = GenerateTextRequest.builder()
                .system("sys")
                .prompt("prompt")
                .messages(List.of(ModelMessage.user("u")))
                .maxOutputTokens(128)
                .temperature(0.5)
                .topP(0.9)
                .topK(40)
                .minP(0.1)
                .presencePenalty(0.2)
                .frequencyPenalty(0.3)
                .repetitionPenalty(1.1)
                .logprobs(true)
                .topLogprobs(3)
                .parallelToolCalls(true)
                .stopSequences(List.of("END"))
                .seed(42)
                .maxRetries(2)
                .reasoning(run.halo.aifoundation.chat.ReasoningOptions.enabled())
                .headers(Map.of("x-test", "1"))
                .metadata(Map.of("m", "1"))
                .context(Map.of("c", "1"))
                .output(run.halo.aifoundation.schema.OutputSpec.json())
                .tools(List.of())
                .toolChoice(run.halo.aifoundation.tool.ToolChoice.auto())
                .stopWhen(run.halo.aifoundation.chat.StopCondition.stepCountIs(2))
                .prepareStep(ctx -> null)
                .lifecycle(new run.halo.aifoundation.lifecycle.GenerationLifecycle() {})
                .toolCallRepair(ctx -> Mono.empty())
                .cancellationToken(new CancellationSource().token())
                .timeouts(
                        run.halo.aifoundation.chat.GenerationTimeouts.builder().build())
                .middleware(middleware)
                .build();

        var copyMethod = RagLanguageModelMiddleware.class.getDeclaredMethod("copyRequest", GenerateTextRequest.class);
        copyMethod.setAccessible(true);
        var copy = (GenerateTextRequest) copyMethod.invoke(middleware, original);

        assertThat(copy).isNotSameAs(original);
        for (var field : GenerateTextRequest.class.getDeclaredFields()) {
            if (java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                continue;
            }
            field.setAccessible(true);
            assertThat(field.get(copy))
                    .as("field %s should be copied", field.getName())
                    .isEqualTo(field.get(original));
        }
    }

    @Test
    void rejectsNegativeOptions() {
        assertThatThrownBy(() -> new RagLanguageModelMiddleware(
                        RagMiddlewareOptions.defaults(request -> Mono.empty()).toBuilder()
                                .maxResults(-1)
                                .build()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("maxResults");

        assertThatThrownBy(() -> new RagLanguageModelMiddleware(
                        RagMiddlewareOptions.defaults(request -> Mono.empty()).toBuilder()
                                .maxContextCharacters(-10)
                                .build()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("maxContextCharacters");
    }

    private RetrievedSource source(String id, String content) {
        return RetrievedSource.builder()
                .id(id)
                .title(id)
                .content(content)
                .visible(true)
                .usedForContext(true)
                .build();
    }

    private static final class StubLanguageModel implements LanguageModel {

        private final AtomicReference<GenerateTextRequest> capturedRequest;
        private final AtomicInteger calls;

        StubLanguageModel(AtomicReference<GenerateTextRequest> capturedRequest) {
            this(capturedRequest, new AtomicInteger());
        }

        StubLanguageModel(AtomicReference<GenerateTextRequest> capturedRequest, AtomicInteger calls) {
            this.capturedRequest = capturedRequest;
            this.calls = calls;
        }

        @Override
        public Mono<GenerateTextResult> generateText(String prompt) {
            return generateText(GenerateTextRequest.builder().prompt(prompt).build());
        }

        @Override
        public Mono<GenerateTextResult> generateText(GenerateTextRequest request) {
            calls.incrementAndGet();
            capturedRequest.set(request);
            return Mono.just(GenerateTextResult.builder()
                    .text("answer")
                    .finishReason(FinishReason.STOP)
                    .build());
        }

        @Override
        public StreamTextResult streamText(GenerateTextRequest request) {
            calls.incrementAndGet();
            capturedRequest.set(request);
            var full = Flux.just(
                    TextStreamPart.start("msg"),
                    TextStreamPart.startStep(0),
                    TextStreamPart.textStart("txt"),
                    TextStreamPart.textDelta("txt", "answer"),
                    TextStreamPart.textEnd("txt"),
                    TextStreamPart.finishStep(0, FinishReason.STOP, "stop", null, List.of(), null, null, Map.of()),
                    TextStreamPart.finish(FinishReason.STOP, "stop", null));
            return new StreamTextResult(
                    full,
                    Flux.just("answer"),
                    Flux.empty(),
                    Flux.empty(),
                    Mono.empty(),
                    Mono.just(GenerateTextResult.builder()
                            .text("answer")
                            .finishReason(FinishReason.STOP)
                            .build()));
        }
    }
}
