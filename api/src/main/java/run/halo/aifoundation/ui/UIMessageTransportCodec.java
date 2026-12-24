package run.halo.aifoundation.ui;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import run.halo.aifoundation.chat.FinishReason;
import run.halo.aifoundation.chat.GenerationRequestMetadata;
import run.halo.aifoundation.chat.GenerationResponseMetadata;
import run.halo.aifoundation.chat.GenerationWarning;
import run.halo.aifoundation.chat.LanguageModelUsage;
import run.halo.aifoundation.exception.InvalidMediaContentException;
import run.halo.aifoundation.media.DataContent;
import run.halo.aifoundation.message.ModelMessage;
import run.halo.aifoundation.message.ModelMessagePart;
import run.halo.aifoundation.message.ModelMessageRole;

/**
 * Framework-neutral transport codec for UI message maps.
 *
 * <p>This codec does not parse or write JSON. Callers remain responsible for using their HTTP framework or JSON library
 * to turn request bodies into map/list structures. The codec only maps those transport structures to typed UI Message
 * API values.
 */
public final class UIMessageTransportCodec {

    private UIMessageTransportCodec() {}

    /**
     * Decodes a stream chunk from a transport map.
     *
     * @param map transport map
     * @return typed stream chunk
     */
    public static UIMessageChunk chunkFromMap(Map<String, Object> map) {
        if (map == null) {
            throw invalid("transport.chunk.required", "UI message chunk must not be null");
        }
        var type = stringValue(map.get("type"));
        if (type == null || type.isBlank()) {
            throw invalid("transport.chunk.type.required", "UI message chunk transport value must include type");
        }
        if (type.startsWith("data-")) {
            return dataChunk(
                    type,
                    stringValue(map.get("id")),
                    stringValue(map.get("name")),
                    map.get("data"),
                    transientValue(map));
        }
        return switch (type) {
            case UIMessageChunkType.START ->
                new StartChunk(stringValue(map.get("messageId")), map.get("messageMetadata"));
            case UIMessageChunkType.START_STEP -> UIMessageChunks.startStep(integerValue(map.get("stepIndex")));
            case UIMessageChunkType.TEXT_START -> UIMessageChunks.textStart(stringValue(map.get("id")));
            case UIMessageChunkType.TEXT_DELTA ->
                UIMessageChunks.textDelta(stringValue(map.get("id")), stringValue(map.get("delta")));
            case UIMessageChunkType.TEXT_END -> UIMessageChunks.textEnd(stringValue(map.get("id")));
            case UIMessageChunkType.REASONING_START -> UIMessageChunks.reasoningStart(stringValue(map.get("id")));
            case UIMessageChunkType.REASONING_DELTA ->
                UIMessageChunks.reasoningDelta(
                        stringValue(map.get("id")),
                        stringValue(map.get("delta")),
                        objectMap(map.get("providerMetadata")));
            case UIMessageChunkType.REASONING_END -> UIMessageChunks.reasoningEnd(stringValue(map.get("id")));
            case UIMessageChunkType.DATA -> {
                var name = stringValue(map.get("name"));
                yield dataChunk(dataTypeOrInvalid(name), name, name, map.get("data"), transientValue(map));
            }
            case UIMessageChunkType.MESSAGE_METADATA -> UIMessageChunks.messageMetadata(map.get("messageMetadata"));
            case UIMessageChunkType.SOURCE_URL ->
                UIMessageChunks.sourceUrl(
                        stringValue(map.get("sourceId")), stringValue(map.get("url")),
                        stringValue(map.get("title")), objectMap(map.get("providerMetadata")));
            case UIMessageChunkType.SOURCE_DOCUMENT ->
                UIMessageChunks.sourceDocument(
                        stringValue(map.get("sourceId")),
                        stringValue(map.get("mediaType")),
                        stringValue(map.get("title")),
                        stringValue(map.get("filename")),
                        objectMap(map.get("providerMetadata")));
            case UIMessageChunkType.FILE ->
                UIMessageChunks.file(
                        fileIdValue(map),
                        stringValue(map.get("url")),
                        stringValue(map.get("title")),
                        stringValue(map.get("mediaType")),
                        map.get("data"),
                        objectMap(map.get("providerMetadata")));
            case UIMessageChunkType.TOOL_INPUT_START ->
                UIMessageChunks.toolInputStart(stringValue(map.get("toolCallId")), stringValue(map.get("toolName")));
            case UIMessageChunkType.TOOL_INPUT_DELTA ->
                UIMessageChunks.toolInputDelta(
                        stringValue(map.get("toolCallId")), stringValue(map.get("inputTextDelta")));
            case UIMessageChunkType.TOOL_INPUT_AVAILABLE ->
                UIMessageChunks.toolInputAvailable(
                        stringValue(map.get("toolCallId")), stringValue(map.get("toolName")),
                        map.get("input"), objectMap(map.get("providerMetadata")));
            case UIMessageChunkType.TOOL_INPUT_ERROR ->
                UIMessageChunks.toolInputError(
                        stringValue(map.get("toolCallId")), stringValue(map.get("toolName")),
                        stringValue(map.get("errorText")), objectMap(map.get("providerMetadata")));
            case UIMessageChunkType.TOOL_OUTPUT_AVAILABLE ->
                UIMessageChunks.toolOutputAvailable(
                        stringValue(map.get("toolCallId")), stringValue(map.get("toolName")),
                        map.get("output"), objectMap(map.get("providerMetadata")));
            case UIMessageChunkType.TOOL_OUTPUT_ERROR ->
                UIMessageChunks.toolOutputError(
                        stringValue(map.get("toolCallId")), stringValue(map.get("toolName")),
                        stringValue(map.get("errorText")), objectMap(map.get("providerMetadata")));
            case UIMessageChunkType.TOOL_APPROVAL_REQUEST ->
                UIMessageChunks.toolApprovalRequest(
                        stringValue(map.get("approvalId")),
                        stringValue(map.get("toolCallId")),
                        stringValue(map.get("toolName")),
                        map.get("input"),
                        objectMap(map.get("providerMetadata")));
            case UIMessageChunkType.TOOL_APPROVAL_RESPONSE ->
                UIMessageChunks.toolApprovalResponse(
                        stringValue(map.get("approvalId")), stringValue(map.get("toolCallId")),
                        stringValue(map.get("toolName")), booleanValue(map.get("approved")),
                        stringValue(map.get("reason")), objectMap(map.get("providerMetadata")));
            case UIMessageChunkType.FINISH_STEP ->
                UIMessageChunks.finishStep(
                        integerValue(map.get("stepIndex")),
                        finishReasonValue(map.get("finishReason")),
                        stringValue(map.get("rawFinishReason")),
                        usageValue(map.get("usage")),
                        warningsValue(map.get("warnings")),
                        requestMetadataValue(map.get("request")),
                        responseMetadataValue(map.get("response")),
                        objectMap(map.get("providerMetadata")));
            case UIMessageChunkType.FINISH ->
                UIMessageChunks.finish(
                        finishReasonValue(map.get("finishReason")),
                        stringValue(map.get("rawFinishReason")),
                        usageValue(map.get("usage")),
                        map.get("messageMetadata"));
            case UIMessageChunkType.ERROR ->
                new ErrorChunk(
                        stringValue(map.get("errorText")),
                        integerValue(map.get("stepIndex")),
                        objectMap(map.get("metadata")));
            case UIMessageChunkType.ABORT -> UIMessageChunks.abort();
            default -> {
                if (type.startsWith("tool-")) {
                    yield new ToolChunk(
                            type,
                            stringValue(map.get("toolCallId")),
                            stringValue(map.get("toolName")),
                            toolStateValue(map.get("state")),
                            map.get("input"),
                            stringValue(map.get("inputTextDelta")),
                            map.get("output"),
                            stringValue(map.get("errorText")),
                            approvalValue(map.get("approval")),
                            objectMap(map.get("providerMetadata")));
                }
                throw invalid("transport.chunk.type.unsupported", "Unsupported UI message chunk type: " + type);
            }
        };
    }

    /**
     * Encodes a stream chunk as a transport map.
     *
     * @param chunk typed stream chunk
     * @return transport map
     */
    public static Map<String, Object> chunkToMap(UIMessageChunk chunk) {
        if (chunk == null) {
            throw invalid("transport.chunk.required", "UI message chunk must not be null");
        }
        var map = new LinkedHashMap<String, Object>();
        put(map, "type", chunk.type());
        switch (chunk) {
            case StartChunk start -> {
                put(map, "messageId", start.messageId());
                put(map, "messageMetadata", start.messageMetadata());
            }
            case StartStepChunk startStep -> put(map, "stepIndex", startStep.stepIndex());
            case TextStartChunk text -> put(map, "id", text.id());
            case TextDeltaChunk text -> {
                put(map, "id", text.id());
                put(map, "delta", text.delta());
            }
            case TextEndChunk text -> put(map, "id", text.id());
            case ReasoningStartChunk reasoning -> put(map, "id", reasoning.id());
            case ReasoningDeltaChunk reasoning -> {
                put(map, "id", reasoning.id());
                put(map, "delta", reasoning.delta());
                put(map, "providerMetadata", nonEmpty(reasoning.providerMetadata()));
            }
            case ReasoningEndChunk reasoning -> put(map, "id", reasoning.id());
            case DataChunk data -> {
                put(map, "id", data.id());
                put(map, "name", data.name());
                put(map, "data", data.data());
                put(map, "transient", data.transientData() ? true : null);
            }
            case MessageMetadataChunk metadata -> put(map, "messageMetadata", metadata.messageMetadata());
            case SourceUrlChunk source -> {
                put(map, "sourceId", source.sourceId());
                put(map, "url", source.url());
                put(map, "title", source.title());
                put(map, "providerMetadata", nonEmpty(source.providerMetadata()));
            }
            case SourceDocumentChunk source -> {
                put(map, "sourceId", source.sourceId());
                put(map, "mediaType", source.mediaType());
                put(map, "title", source.title());
                put(map, "filename", source.filename());
                put(map, "providerMetadata", nonEmpty(source.providerMetadata()));
            }
            case FileChunk file -> {
                put(map, "fileId", file.fileId());
                put(map, "url", file.url());
                put(map, "title", file.title());
                put(map, "mediaType", file.mediaType());
                put(map, "data", file.data());
                put(map, "providerMetadata", nonEmpty(file.providerMetadata()));
            }
            case ToolInputStartChunk tool -> {
                put(map, "toolCallId", tool.toolCallId());
                put(map, "toolName", tool.toolName());
            }
            case ToolInputDeltaChunk tool -> {
                put(map, "toolCallId", tool.toolCallId());
                put(map, "inputTextDelta", tool.inputTextDelta());
            }
            case ToolInputAvailableChunk tool -> {
                put(map, "toolCallId", tool.toolCallId());
                put(map, "toolName", tool.toolName());
                put(map, "input", tool.input());
                put(map, "providerMetadata", nonEmpty(tool.providerMetadata()));
            }
            case ToolInputErrorChunk tool -> {
                put(map, "toolCallId", tool.toolCallId());
                put(map, "toolName", tool.toolName());
                put(map, "errorText", tool.errorText());
                put(map, "providerMetadata", nonEmpty(tool.providerMetadata()));
            }
            case ToolOutputAvailableChunk tool -> {
                put(map, "toolCallId", tool.toolCallId());
                put(map, "toolName", tool.toolName());
                put(map, "output", tool.output());
                put(map, "providerMetadata", nonEmpty(tool.providerMetadata()));
            }
            case ToolOutputErrorChunk tool -> {
                put(map, "toolCallId", tool.toolCallId());
                put(map, "toolName", tool.toolName());
                put(map, "errorText", tool.errorText());
                put(map, "providerMetadata", nonEmpty(tool.providerMetadata()));
            }
            case ToolApprovalRequestChunk tool -> {
                put(map, "approvalId", tool.approvalId());
                put(map, "toolCallId", tool.toolCallId());
                put(map, "toolName", tool.toolName());
                put(map, "input", tool.input());
                put(map, "providerMetadata", nonEmpty(tool.providerMetadata()));
            }
            case ToolApprovalResponseChunk tool -> {
                put(map, "approvalId", tool.approvalId());
                put(map, "toolCallId", tool.toolCallId());
                put(map, "toolName", tool.toolName());
                put(map, "approved", tool.approved());
                put(map, "reason", tool.reason());
                put(map, "providerMetadata", nonEmpty(tool.providerMetadata()));
            }
            case ToolChunk tool -> {
                if (tool.state() == null) {
                    throw invalid("transport.tool.state.required", "Tool chunk state must not be null");
                }
                put(map, "toolCallId", tool.toolCallId());
                put(map, "toolName", tool.toolName());
                put(map, "state", tool.state().value());
                put(map, "input", tool.input());
                put(map, "inputTextDelta", tool.inputTextDelta());
                put(map, "output", tool.output());
                put(map, "errorText", tool.errorText());
                put(map, "approval", approvalToMap(tool.approval()));
                put(map, "providerMetadata", nonEmpty(tool.providerMetadata()));
            }
            case FinishStepChunk finish -> {
                put(map, "stepIndex", finish.stepIndex());
                put(map, "finishReason", finishReasonValue(finish.finishReason()));
                put(map, "rawFinishReason", finish.rawFinishReason());
                put(map, "usage", finish.usage());
                put(map, "warnings", finish.warnings());
                put(map, "request", finish.request());
                put(map, "response", finish.response());
                put(map, "providerMetadata", nonEmpty(finish.providerMetadata()));
            }
            case FinishChunk finish -> {
                put(map, "finishReason", finishReasonValue(finish.finishReason()));
                put(map, "rawFinishReason", finish.rawFinishReason());
                put(map, "usage", finish.usage());
                put(map, "messageMetadata", finish.messageMetadata());
            }
            case ErrorChunk error -> {
                put(map, "errorText", error.errorText());
                put(map, "stepIndex", error.stepIndex());
                put(map, "metadata", nonEmpty(error.metadata()));
            }
            case AbortChunk ignored -> {}
        }
        return Map.copyOf(map);
    }

    /**
     * Decodes a persisted part from a transport map.
     *
     * @param map transport map
     * @return typed UI message part
     * @throws InvalidUIMessageException when the transport value is invalid
     */
    public static UIMessagePart partFromMap(Map<String, Object> map) {
        if (map == null) {
            throw invalid("transport.part.required", "UI message part must not be null");
        }
        var type = stringValue(map.get("type"));
        if (type == null || type.isBlank()) {
            throw invalid("transport.part.type.required", "UI message part transport value must include type");
        }
        if (type.startsWith("data-")) {
            return dataPart(
                    type,
                    stringValue(map.get("id")),
                    stringValue(map.get("name")),
                    map.get("data"),
                    transientValue(map));
        }
        if (type.startsWith("tool-")) {
            var toolName = stringValue(map.get("toolName"));
            return new ToolPart(
                    type,
                    stringValue(map.get("toolCallId")),
                    toolName,
                    toolStateValue(map.get("state")),
                    map.get("input"),
                    stringValue(map.get("inputText")),
                    map.get("output"),
                    stringValue(map.get("errorText")),
                    approvalValue(map.get("approval")),
                    objectMap(map.get("providerMetadata")));
        }
        return switch (type) {
            case UIMessageChunkType.STEP_START -> UIMessageParts.stepStart();
            case UIMessageChunkType.TEXT ->
                UIMessageParts.text(stringValue(map.get("id")), stringValue(map.get("text")));
            case UIMessageChunkType.REASONING ->
                UIMessageParts.reasoning(
                        stringValue(map.get("id")),
                        stringValue(map.get("text")),
                        objectMap(map.get("providerMetadata")));
            case UIMessageChunkType.DATA -> {
                var name = stringValue(map.get("name"));
                yield dataPart(dataTypeOrInvalid(name), name, name, map.get("data"), transientValue(map));
            }
            case UIMessageChunkType.SOURCE_URL ->
                UIMessageParts.sourceUrl(
                        stringValue(map.get("sourceId")), stringValue(map.get("url")),
                        stringValue(map.get("title")), objectMap(map.get("providerMetadata")));
            case UIMessageChunkType.SOURCE_DOCUMENT ->
                UIMessageParts.sourceDocument(
                        stringValue(map.get("sourceId")),
                        stringValue(map.get("mediaType")),
                        stringValue(map.get("title")),
                        stringValue(map.get("filename")),
                        objectMap(map.get("providerMetadata")));
            case UIMessageChunkType.FILE ->
                UIMessageParts.file(
                        fileIdValue(map),
                        stringValue(map.get("url")),
                        stringValue(map.get("title")),
                        stringValue(map.get("mediaType")),
                        map.get("data"),
                        objectMap(map.get("providerMetadata")));
            default -> throw invalid("transport.part.type.unsupported", "Unsupported UI message part type: " + type);
        };
    }

    /**
     * Encodes one persisted UI message part as a transport map.
     *
     * @param part typed part
     * @return transport map
     */
    public static Map<String, Object> partToMap(UIMessagePart part) {
        if (part == null) {
            throw invalid("transport.part.required", "UI message part must not be null");
        }
        var map = new LinkedHashMap<String, Object>();
        put(map, "type", part.type());
        switch (part) {
            case StepStartPart ignored -> {}
            case TextPart text -> {
                put(map, "id", text.id());
                put(map, "text", text.text());
            }
            case ReasoningPart reasoning -> {
                put(map, "id", reasoning.id());
                put(map, "text", reasoning.text());
                put(map, "providerMetadata", nonEmpty(reasoning.providerMetadata()));
            }
            case DataPart data -> {
                put(map, "id", data.id());
                put(map, "name", data.name());
                put(map, "data", data.data());
                put(map, "transient", data.transientData() ? true : null);
            }
            case ToolPart tool -> {
                if (tool.state() == null) {
                    throw invalid("transport.tool.state.required", "Tool part state must not be null");
                }
                put(map, "toolCallId", tool.toolCallId());
                put(map, "toolName", tool.toolName());
                put(map, "state", tool.state().value());
                put(map, "input", tool.input());
                put(map, "inputText", tool.inputText());
                put(map, "output", tool.output());
                put(map, "errorText", tool.errorText());
                put(map, "approval", approvalToMap(tool.approval()));
                put(map, "providerMetadata", nonEmpty(tool.providerMetadata()));
            }
            case SourceUrlPart source -> {
                put(map, "sourceId", source.sourceId());
                put(map, "url", source.url());
                put(map, "title", source.title());
                put(map, "providerMetadata", nonEmpty(source.providerMetadata()));
            }
            case SourceDocumentPart source -> {
                put(map, "sourceId", source.sourceId());
                put(map, "mediaType", source.mediaType());
                put(map, "title", source.title());
                put(map, "filename", source.filename());
                put(map, "providerMetadata", nonEmpty(source.providerMetadata()));
            }
            case FilePart file -> {
                put(map, "fileId", file.fileId());
                put(map, "url", file.url());
                put(map, "title", file.title());
                put(map, "mediaType", file.mediaType());
                put(map, "data", file.data());
                put(map, "providerMetadata", nonEmpty(file.providerMetadata()));
            }
        }
        return Map.copyOf(map);
    }

    /**
     * Decodes a UI message with map metadata.
     *
     * @param map transport map
     * @return typed UI message
     */
    public static UIMessage<Map<String, Object>> messageFromMap(Map<String, Object> map) {
        return messageFromMap(map, UIMessageTransportCodec::objectMap);
    }

    /**
     * Decodes a UI message with caller-defined metadata mapping.
     *
     * @param map transport map
     * @param metadataMapper metadata mapper
     * @param <M> metadata type
     * @return typed UI message
     */
    public static <M> UIMessage<M> messageFromMap(Map<String, Object> map, Function<Object, M> metadataMapper) {
        if (map == null) {
            throw invalid("transport.message.required", "UI message must not be null");
        }
        var id = stringValue(map.get("id"));
        if (id == null || id.isBlank()) {
            throw invalid("transport.message.id.required", "UI message id must not be blank");
        }
        var role = roleValue(map.get("role"));
        var partsValue = map.get("parts");
        if (!(partsValue instanceof List<?> partValues)) {
            throw invalid("transport.message.parts.required", "UI message parts must be a list");
        }
        var parts = new ArrayList<UIMessagePart>();
        for (var partValue : partValues) {
            parts.add(partFromMap(objectMap(partValue)));
        }
        return new UIMessage<>(id, role, parts, metadataMapper.apply(map.get("metadata")));
    }

    /**
     * Encodes a UI message as a transport map.
     *
     * @param message typed UI message
     * @return transport map
     */
    public static Map<String, Object> messageToMap(UIMessage<?> message) {
        if (message == null) {
            throw invalid("transport.message.required", "UI message must not be null");
        }
        var map = new LinkedHashMap<String, Object>();
        put(map, "id", message.id());
        put(map, "role", roleValue(message.role()));
        put(
                map,
                "parts",
                message.parts().stream().map(UIMessageTransportCodec::partToMap).toList());
        put(map, "metadata", message.metadata());
        return Map.copyOf(map);
    }

    /**
     * Decodes a chat request with map metadata.
     *
     * @param map transport map
     * @return typed chat request
     */
    public static UIMessageChatRequest<Map<String, Object>> chatRequestFromMap(Map<String, Object> map) {
        return chatRequestFromMap(map, UIMessageTransportCodec::objectMap);
    }

    /**
     * Decodes a chat request with caller-defined metadata mapping.
     *
     * @param map transport map
     * @param metadataMapper metadata mapper
     * @param <M> metadata type
     * @return typed chat request
     */
    public static <M> UIMessageChatRequest<M> chatRequestFromMap(
            Map<String, Object> map, Function<Object, M> metadataMapper) {
        if (map == null) {
            throw invalid("transport.chat-request.required", "UI message chat request must not be null");
        }
        var id = stringValue(map.get("id"));
        if (id == null || id.isBlank()) {
            throw invalid("transport.chat-request.id.required", "UI message chat request id must not be blank");
        }
        var messagesValue = map.get("messages");
        if (!(messagesValue instanceof List<?> messageValues)) {
            throw invalid(
                    "transport.chat-request.messages.required", "UI message chat request messages must be a list");
        }
        var messages = new ArrayList<UIMessage<M>>();
        for (var messageValue : messageValues) {
            messages.add(messageFromMap(objectMap(messageValue), metadataMapper));
        }
        var triggerValue = stringValue(map.get("trigger"));
        var trigger = triggerValue != null ? triggerValue(triggerValue) : UIMessageChatTrigger.SUBMIT_MESSAGE;
        return new UIMessageChatRequest<>(id, messages, trigger, stringValue(map.get("messageId")));
    }

    /**
     * Encodes a chat request as a transport map.
     *
     * @param request typed chat request
     * @return transport map
     */
    public static Map<String, Object> chatRequestToMap(UIMessageChatRequest<?> request) {
        if (request == null) {
            throw invalid("transport.chat-request.required", "UI message chat request must not be null");
        }
        var map = new LinkedHashMap<String, Object>();
        put(map, "id", request.id());
        put(
                map,
                "messages",
                request.messages().stream()
                        .map(UIMessageTransportCodec::messageToMap)
                        .toList());
        if (request.trigger() == null) {
            throw invalid(
                    "transport.chat-request.trigger.required", "UI message chat request trigger must not be null");
        }
        put(map, "trigger", request.trigger().value());
        put(map, "messageId", request.messageId());
        return Map.copyOf(map);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> objectMap(Object value) {
        if (value == null) {
            return Map.of();
        }
        if (value instanceof Map<?, ?> map) {
            var converted = new LinkedHashMap<String, Object>();
            map.forEach((key, item) -> converted.put(String.valueOf(key), item));
            return Map.copyOf(converted);
        }
        throw invalid("transport.map.required", "Expected a map transport value");
    }

    private static UIMessageRole roleValue(Object value) {
        var role = stringValue(value);
        if (role == null || role.isBlank()) {
            throw invalid("transport.message.role.required", "UI message role must not be blank");
        }
        try {
            return UIMessageRole.valueOf(role.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw invalid("transport.message.role.unsupported", "Unsupported UI message role: " + role);
        }
    }

    private static String roleValue(UIMessageRole role) {
        if (role == null) {
            throw invalid("transport.message.role.required", "UI message role must not be null");
        }
        return role.name().toLowerCase(Locale.ROOT);
    }

    private static UIMessageChatTrigger triggerValue(String value) {
        try {
            return UIMessageChatTrigger.fromValue(value);
        } catch (IllegalArgumentException e) {
            throw invalid("transport.chat-request.trigger.unsupported", e.getMessage());
        }
    }

    private static String stringValue(Object value) {
        return value != null ? String.valueOf(value) : null;
    }

    private static String fileIdValue(Map<String, Object> map) {
        var fileId = stringValue(map.get("fileId"));
        return fileId != null ? fileId : stringValue(map.get("id"));
    }

    private static Integer integerValue(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return Integer.valueOf(String.valueOf(value));
        } catch (NumberFormatException e) {
            throw invalid("transport.integer.invalid", "Expected an integer transport value");
        }
    }

    private static Boolean booleanValue(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Boolean bool) {
            return bool;
        }
        var text = String.valueOf(value);
        if ("true".equalsIgnoreCase(text)) {
            return true;
        }
        if ("false".equalsIgnoreCase(text)) {
            return false;
        }
        throw invalid("transport.boolean.invalid", "Expected a boolean transport value");
    }

    private static boolean transientValue(Map<String, Object> map) {
        if (map.containsKey("transient")) {
            return booleanValueOrDefault(map.get("transient"), false);
        }
        return booleanValueOrDefault(map.get("transientData"), false);
    }

    private static LanguageModelUsage usageValue(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LanguageModelUsage usage) {
            return usage;
        }
        var map = objectMap(value);
        return LanguageModelUsage.builder()
                .inputTokens(integerValue(map.get("inputTokens")))
                .outputTokens(integerValue(map.get("outputTokens")))
                .reasoningTokens(integerValue(map.get("reasoningTokens")))
                .totalTokens(integerValue(map.get("totalTokens")))
                .raw(map.get("raw"))
                .build();
    }

    private static List<GenerationWarning> warningsValue(Object value) {
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof List<?> items)) {
            throw invalid("transport.warnings.invalid", "Expected warnings to be a list");
        }
        var warnings = new ArrayList<GenerationWarning>();
        for (var item : items) {
            if (item == null) {
                continue;
            }
            if (item instanceof GenerationWarning warning) {
                warnings.add(warning);
            } else {
                var map = objectMap(item);
                warnings.add(GenerationWarning.builder()
                        .code(stringValue(map.get("code")))
                        .message(stringValue(map.get("message")))
                        .providerMetadata(
                                map.containsKey("providerMetadata") ? objectMap(map.get("providerMetadata")) : null)
                        .build());
            }
        }
        return List.copyOf(warnings);
    }

    private static GenerationRequestMetadata requestMetadataValue(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof GenerationRequestMetadata request) {
            return request;
        }
        var map = objectMap(value);
        return GenerationRequestMetadata.builder()
                .id(stringValue(map.get("id")))
                .model(stringValue(map.get("model")))
                .metadata(map.containsKey("metadata") ? objectMap(map.get("metadata")) : null)
                .build();
    }

    private static GenerationResponseMetadata responseMetadataValue(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof GenerationResponseMetadata response) {
            return response;
        }
        var map = objectMap(value);
        return GenerationResponseMetadata.builder()
                .id(stringValue(map.get("id")))
                .model(stringValue(map.get("model")))
                .timestamp(instantValue(map.get("timestamp")))
                .messages(modelMessagesValue(map.get("messages")))
                .headers(headersValue(map.get("headers")))
                .body(map.get("body"))
                .metadata(map.containsKey("metadata") ? objectMap(map.get("metadata")) : null)
                .build();
    }

    private static Instant instantValue(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Instant instant) {
            return instant;
        }
        try {
            return Instant.parse(String.valueOf(value));
        } catch (DateTimeParseException e) {
            throw invalid("transport.timestamp.invalid", "Expected an ISO-8601 timestamp transport value");
        }
    }

    private static DataChunk dataChunk(String type, String id, String name, Object data, boolean transientData) {
        try {
            return new DataChunk(type, id, name, data, transientData);
        } catch (IllegalArgumentException e) {
            throw invalid("transport.data.invalid", e.getMessage());
        }
    }

    private static DataPart dataPart(String type, String id, String name, Object data, boolean transientData) {
        try {
            return new DataPart(type, id, name, data, transientData);
        } catch (IllegalArgumentException e) {
            throw invalid("transport.data.invalid", e.getMessage());
        }
    }

    private static String dataTypeOrInvalid(String name) {
        try {
            return UIMessageDynamicNames.dataType(name);
        } catch (IllegalArgumentException e) {
            throw invalid("transport.data.invalid", e.getMessage());
        }
    }

    private static List<ModelMessage> modelMessagesValue(Object value) {
        if (value == null) {
            return null;
        }
        if (!(value instanceof List<?> items)) {
            throw invalid("transport.response.messages.invalid", "Expected response messages to be a list");
        }
        var messages = new ArrayList<ModelMessage>(items.size());
        for (var item : items) {
            if (item == null) {
                continue;
            }
            if (item instanceof ModelMessage message) {
                messages.add(message);
            } else {
                messages.add(modelMessageValue(item));
            }
        }
        return List.copyOf(messages);
    }

    private static ModelMessage modelMessageValue(Object value) {
        var map = objectMap(value);
        var roleText = stringValue(map.get("role"));
        if (roleText == null || roleText.isBlank()) {
            throw invalid("transport.response.message.role.required", "Response message role must not be blank");
        }
        ModelMessageRole role;
        try {
            role = ModelMessageRole.valueOf(roleText.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw invalid(
                    "transport.response.message.role.unsupported", "Unsupported response message role: " + roleText);
        }
        var contentValue = map.get("content");
        List<ModelMessagePart> parts = List.of();
        if (contentValue != null) {
            if (!(contentValue instanceof List<?> contentItems)) {
                throw invalid(
                        "transport.response.message.content.invalid", "Expected response message content to be a list");
            }
            var decoded = new ArrayList<ModelMessagePart>(contentItems.size());
            for (var item : contentItems) {
                if (item == null) {
                    continue;
                }
                if (item instanceof ModelMessagePart part) {
                    decoded.add(part);
                } else {
                    decoded.add(modelMessagePartValue(item));
                }
            }
            parts = List.copyOf(decoded);
        }
        return new ModelMessage(role, parts);
    }

    private static ModelMessagePart modelMessagePartValue(Object value) {
        var map = objectMap(value);
        try {
            return ModelMessagePart.builder()
                    .type(stringValue(map.get("type")))
                    .text(stringValue(map.get("text")))
                    .media(dataContentValue(map.get("media")))
                    .signature(stringValue(map.get("signature")))
                    .approvalId(stringValue(map.get("approvalId")))
                    .toolCallId(stringValue(map.get("toolCallId")))
                    .toolName(stringValue(map.get("toolName")))
                    .stepIndex(integerValue(map.get("stepIndex")))
                    .input(map.get("input") != null ? objectMap(map.get("input")) : null)
                    .result(map.get("result"))
                    .errorText(stringValue(map.get("errorText")))
                    .approved(booleanValue(map.get("approved")))
                    .reason(stringValue(map.get("reason")))
                    .providerMetadata(
                            map.get("providerMetadata") != null ? objectMap(map.get("providerMetadata")) : null)
                    .build();
        } catch (IllegalArgumentException | InvalidMediaContentException e) {
            throw invalid("transport.response.message.part.invalid", e.getMessage());
        }
    }

    private static DataContent dataContentValue(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof DataContent content) {
            return content;
        }
        var map = objectMap(value);
        return DataContent.builder()
                .url(stringValue(map.get("url")))
                .data(stringValue(map.get("data")))
                .mediaType(stringValue(map.get("mediaType")))
                .filename(stringValue(map.get("filename")))
                .build();
    }

    private static Map<String, List<String>> headersValue(Object value) {
        if (value == null) {
            return null;
        }
        var map = objectMap(value);
        var headers = new LinkedHashMap<String, List<String>>();
        map.forEach((key, rawValues) -> {
            if (rawValues instanceof List<?> list) {
                headers.put(
                        key,
                        list.stream().map(UIMessageTransportCodec::stringValue).toList());
            } else if (rawValues != null) {
                headers.put(key, List.of(String.valueOf(rawValues)));
            }
        });
        return Map.copyOf(headers);
    }

    private static boolean booleanValueOrDefault(Object value, boolean defaultValue) {
        var parsed = booleanValue(value);
        return parsed != null ? parsed : defaultValue;
    }

    private static FinishReason finishReasonValue(Object value) {
        var text = stringValue(value);
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return FinishReason.valueOf(text.trim().replace('-', '_').toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw invalid("transport.finish-reason.unsupported", "Unsupported finish reason: " + text);
        }
    }

    private static String finishReasonValue(FinishReason value) {
        return value != null ? value.name().toLowerCase(Locale.ROOT).replace('_', '-') : null;
    }

    private static ToolPartState toolStateValue(Object value) {
        var text = stringValue(value);
        if (text == null || text.isBlank()) {
            throw invalid("transport.tool.state.required", "Tool part state must not be blank");
        }
        try {
            return ToolPartState.fromValue(text);
        } catch (IllegalArgumentException e) {
            throw invalid("transport.tool.state.unsupported", e.getMessage());
        }
    }

    private static ToolApproval approvalValue(Object value) {
        if (value == null) {
            return null;
        }
        var map = objectMap(value);
        return new ToolApproval(
                stringValue(map.get("id")), booleanValue(map.get("approved")), stringValue(map.get("reason")));
    }

    private static Map<String, Object> approvalToMap(ToolApproval approval) {
        if (approval == null) {
            return null;
        }
        var map = new LinkedHashMap<String, Object>();
        put(map, "id", approval.id());
        put(map, "approved", approval.approved());
        put(map, "reason", approval.reason());
        return map.isEmpty() ? null : Map.copyOf(map);
    }

    private static Map<String, Object> nonEmpty(Map<String, Object> map) {
        return map != null && !map.isEmpty() ? map : null;
    }

    private static void put(Map<String, Object> map, String key, Object value) {
        if (value != null) {
            map.put(key, value);
        }
    }

    private static InvalidUIMessageException invalid(String code, String message) {
        return new InvalidUIMessageException(
                List.of(new UIMessageValidationIssue(null, null, null, null, code, message)));
    }
}
