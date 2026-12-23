package run.halo.aifoundation.ui;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Hooks;
import run.halo.aifoundation.chat.FinishReason;
import run.halo.aifoundation.chat.GenerationRequestMetadata;
import run.halo.aifoundation.chat.GenerationResponseMetadata;
import run.halo.aifoundation.chat.GenerationWarning;
import run.halo.aifoundation.chat.LanguageModelUsage;
import run.halo.aifoundation.tool.ToolInputAvailableContext;
import run.halo.aifoundation.tool.ToolInputDeltaContext;
import run.halo.aifoundation.tool.ToolInputStartContext;

class UIMessageApiDefectsRegressionTest {

    @Test
    void transportCodecRoundTripsFinishPayloadsAndTransientDataFlags() {
        var usage = LanguageModelUsage.builder()
                .inputTokens(12)
                .outputTokens(8)
                .reasoningTokens(3)
                .totalTokens(20)
                .build();
        var warning = GenerationWarning.builder()
                .code("test-warning")
                .message("Heads up")
                .providerMetadata(Map.of("source", "unit"))
                .build();
        var request = GenerationRequestMetadata.builder()
                .id("req-1")
                .model("gpt-4.1")
                .metadata(Map.of("providerType", "openai"))
                .build();
        var response = GenerationResponseMetadata.builder()
                .id("resp-1")
                .model("gpt-4.1")
                .timestamp(Instant.parse("2026-01-01T00:00:00Z"))
                .messages(List.of(run.halo.aifoundation.message.ModelMessage.assistant("Hi")))
                .headers(Map.of("x-request-id", List.of("hdr-1")))
                .metadata(Map.of("providerType", "openai"))
                .build();

        var finishStep = UIMessageChunks.finishStep(
                0, FinishReason.STOP, "stop", usage, List.of(warning), request, response, Map.of("p", "v"));
        assertThat(UIMessageTransportCodec.chunkFromMap(UIMessageTransportCodec.chunkToMap(finishStep)))
                .isEqualTo(finishStep);

        var finishStepFromMaps = UIMessageTransportCodec.chunkFromMap(Map.of(
                "type", "finish-step",
                "stepIndex", 0,
                "finishReason", "stop",
                "rawFinishReason", "stop",
                "usage", Map.of("inputTokens", 12, "outputTokens", 8, "reasoningTokens", 3, "totalTokens", 20),
                "warnings",
                        List.of(Map.of(
                                "code", "test-warning",
                                "message", "Heads up",
                                "providerMetadata", Map.of("source", "unit"))),
                "request", Map.of("id", "req-1", "model", "gpt-4.1", "metadata", Map.of("providerType", "openai")),
                "response",
                        Map.of(
                                "id",
                                "resp-1",
                                "model",
                                "gpt-4.1",
                                "timestamp",
                                "2026-01-01T00:00:00Z",
                                "messages",
                                List.of(Map.of(
                                        "role", "assistant", "content", List.of(Map.of("type", "text", "text", "Hi")))),
                                "headers",
                                Map.of("x-request-id", List.of("hdr-1")),
                                "metadata",
                                Map.of("providerType", "openai")),
                "providerMetadata", Map.of("p", "v")));
        assertThat(finishStepFromMaps).isEqualTo(finishStep);

        var finish = UIMessageChunks.finish(FinishReason.STOP, "stop", usage, Map.of("done", true));
        assertThat(UIMessageTransportCodec.chunkFromMap(UIMessageTransportCodec.chunkToMap(finish)))
                .isEqualTo(finish);

        var finishFromMap = UIMessageTransportCodec.chunkFromMap(Map.of(
                "type", "finish",
                "finishReason", "stop",
                "rawFinishReason", "stop",
                "usage", Map.of("inputTokens", 12, "outputTokens", 8, "reasoningTokens", 3, "totalTokens", 20),
                "messageMetadata", Map.of("done", true)));
        assertThat(finishFromMap).isEqualTo(finish);

        var transientChunk = UIMessageTransportCodec.chunkFromMap(
                Map.of("type", "data", "name", "status", "data", "working", "transient", true));
        assertThat(transientChunk).isEqualTo(UIMessageChunks.data("status", "working", true));

        var transientPart = new DataPart("data-status", "id-1", "status", "working", true);
        assertThat(UIMessageTransportCodec.partFromMap(UIMessageTransportCodec.partToMap(transientPart)))
                .isEqualTo(transientPart);
    }

    @Test
    void transportCodecThrowsInvalidExceptionInsteadOfNpeOnNullToolState() {
        var nullStatePart =
                new ToolPart("tool-weather", "call-1", "weather", null, null, null, null, null, null, Map.of());
        assertThatThrownBy(() -> UIMessageTransportCodec.partToMap(nullStatePart))
                .isInstanceOf(InvalidUIMessageException.class);

        var nullStateChunk =
                new ToolChunk("tool-weather", "call-1", "weather", null, null, null, null, null, null, Map.of());
        assertThatThrownBy(() -> UIMessageTransportCodec.chunkToMap(nullStateChunk))
                .isInstanceOf(InvalidUIMessageException.class);

        assertThatThrownBy(() -> UIMessageTransportCodec.partFromMap(
                        Map.of("type", "data-foo", "id", "1", "name", "bar", "data", "x")))
                .isInstanceOf(InvalidUIMessageException.class);
        assertThatThrownBy(() -> UIMessageTransportCodec.chunkFromMap(
                        Map.of("type", "data-foo", "id", "1", "name", "bar", "data", "x")))
                .isInstanceOf(InvalidUIMessageException.class);
    }

    @Test
    void chunkValidatorAllowsWhitespaceToolInputDeltaAndRejectsEmpty() {
        assertThat(UIMessageChunkValidator.safeValidate(UIMessageChunks.toolInputDelta("call-1", " ")))
                .isEmpty();
        assertThat(UIMessageChunkValidator.safeValidate(UIMessageChunks.toolInputDelta("call-1", "\n")))
                .isEmpty();
        assertThat(UIMessageChunkValidator.safeValidate(UIMessageChunks.toolInputDelta("call-1", "")))
                .extracting(UIMessageValidationIssue::code)
                .containsExactly("chunk.tool.input-delta.required");
    }

    @Test
    void chunkReducerPreservesReasoningMetadataAndClearsStaleToolOutputOnError() {
        var reducer = new UIMessageChunkReducer();
        reducer.accept(UIMessageChunks.reasoningDelta("r-1", "step 1", Map.of("signature", "sig-1")));
        reducer.accept(UIMessageChunks.reasoningDelta("r-1", " step 2", Map.of()));
        reducer.accept(UIMessageChunks.reasoningDelta("r-1", " step 3", null));

        var reasoning = (ReasoningPart) reducer.parts().getFirst();
        assertThat(reasoning.text()).isEqualTo("step 1 step 2 step 3");
        assertThat(reasoning.providerMetadata()).containsEntry("signature", "sig-1");

        reducer.accept(UIMessageChunks.toolInputAvailable("call-1", "search", Map.of("q", "halo"), Map.of()));
        reducer.accept(UIMessageChunks.toolOutputAvailable("call-1", "search", Map.of("hits", 3), Map.of()));
        reducer.accept(UIMessageChunks.toolOutputError("call-1", "search", "timeout", Map.of()));

        var failedTool = (ToolPart) reducer.parts().get(1);
        assertThat(failedTool.state()).isEqualTo(ToolPartState.OUTPUT_ERROR);
        assertThat(failedTool.output()).isNull();
        assertThat(failedTool.errorText()).isEqualTo("timeout");

        reducer.accept(UIMessageChunks.toolOutputAvailable("call-1", "search", Map.of("hits", 5), Map.of()));
        var recoveredTool = (ToolPart) reducer.parts().get(1);
        assertThat(recoveredTool.state()).isEqualTo(ToolPartState.OUTPUT_AVAILABLE);
        assertThat(recoveredTool.output()).isEqualTo(Map.of("hits", 5));
        assertThat(recoveredTool.errorText()).isNull();
    }

    @Test
    void toolInputContextsAcceptNullMapValues() {
        var mapWithNull = new LinkedHashMap<String, Object>();
        mapWithNull.put("optional", null);
        mapWithNull.put("city", "Hangzhou");

        var start = ToolInputStartContext.builder()
                .toolCallId("call-1")
                .toolName("weather")
                .requestContext(mapWithNull)
                .providerMetadata(mapWithNull)
                .build();
        var delta = ToolInputDeltaContext.builder()
                .toolCallId("call-1")
                .toolName("weather")
                .inputTextDelta(" ")
                .requestContext(mapWithNull)
                .providerMetadata(mapWithNull)
                .build();
        var available = ToolInputAvailableContext.builder()
                .toolCallId("call-1")
                .toolName("weather")
                .input(mapWithNull)
                .requestContext(mapWithNull)
                .providerMetadata(mapWithNull)
                .build();

        assertThat(start.getRequestContext()).containsEntry("optional", null).containsEntry("city", "Hangzhou");
        assertThat(delta.getProviderMetadata()).containsEntry("optional", null);
        assertThat(available.getInput()).containsEntry("optional", null).containsEntry("city", "Hangzhou");
    }

    @Test
    void createWithOptionsDoesNotDropErrorWhenTerminateOnErrorTriggers() {
        var dropped = new AtomicReference<Throwable>();
        var readErrors = new AtomicInteger();
        Hooks.onErrorDropped(dropped::set);
        try {
            var chunks = UIMessageStreams.createWithOptions(options -> options.terminateOnError(true)
                            .onReadError(error -> readErrors.incrementAndGet())
                            .execute(writer -> writer.merge(Flux.just(UIMessageChunks.toolInputDelta("call-1", "x")))))
                    .chunks()
                    .collectList()
                    .block();

            assertThat(chunks).hasSize(1);
            assertThat(readErrors).hasValue(1);
            assertThat(dropped.get()).isNull();
        } finally {
            Hooks.resetOnErrorDropped();
        }
    }

    @Test
    void createWithOptionsReportsFinishHandlerFailureToReadErrorHandler() {
        var dropped = new AtomicReference<Throwable>();
        var captured = new AtomicReference<Throwable>();
        Hooks.onErrorDropped(dropped::set);
        try {
            UIMessageStreams.createWithOptions(options -> options.onReadError(captured::set)
                            .onFinish(finish -> {
                                throw new IllegalStateException("persist failed");
                            })
                            .execute(writer -> writer.writeText("hello")))
                    .chunks()
                    .collectList()
                    .block();

            assertThat(captured.get()).isInstanceOf(IllegalStateException.class).hasMessage("persist failed");
            assertThat(dropped.get()).isNull();
        } finally {
            Hooks.resetOnErrorDropped();
        }
    }
}
