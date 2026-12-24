package run.halo.aifoundation.service.language.mapping;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.ai.chat.metadata.EmptyUsage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import run.halo.aifoundation.chat.FinishReason;
import run.halo.aifoundation.chat.GenerationRequestMetadata;
import run.halo.aifoundation.chat.GenerationResponseMetadata;
import run.halo.aifoundation.chat.GenerationWarning;
import run.halo.aifoundation.chat.LanguageModelUsage;
import run.halo.aifoundation.part.GenerationContentPart;
import run.halo.aifoundation.part.PartType;
import run.halo.aifoundation.part.ReasoningPart;
import run.halo.aifoundation.part.TextStreamPart;
import run.halo.aifoundation.provider.usage.ProviderUsage;
import run.halo.aifoundation.tool.ToolCall;

public final class LanguageModelResponseMapper {

    private final String providerType;
    private final LanguageModelMessageMapper messageMapper;

    public LanguageModelResponseMapper(String providerType, LanguageModelMessageMapper messageMapper) {
        this.providerType = providerType;
        this.messageMapper = messageMapper;
    }

    public String extractText(ChatResponse response) {
        var result = response.getResult();
        if (result == null || result.getOutput() == null || result.getOutput().getText() == null) {
            return "";
        }
        return result.getOutput().getText();
    }

    public String extractFinishReason(ChatResponse response) {
        var result = response.getResult();
        if (result == null || result.getMetadata() == null) {
            return null;
        }
        return result.getMetadata().getFinishReason();
    }

    public boolean isFinish(String rawFinishReason) {
        return rawFinishReason != null && !rawFinishReason.isBlank() && !"null".equalsIgnoreCase(rawFinishReason);
    }

    public FinishReason mapFinishReason(String rawFinishReason) {
        if (rawFinishReason == null || rawFinishReason.isBlank() || "null".equalsIgnoreCase(rawFinishReason)) {
            return FinishReason.UNKNOWN;
        }
        return switch (rawFinishReason.trim().toLowerCase()) {
            case "stop", "end_turn", "stop_sequence" -> FinishReason.STOP;
            case "length", "max_tokens", "max_output_tokens" -> FinishReason.LENGTH;
            case "content_filter", "safety", "refusal" -> FinishReason.CONTENT_FILTER;
            case "tool_calls", "tool-call", "tool_use" -> FinishReason.TOOL_CALLS;
            case "error" -> FinishReason.ERROR;
            default -> FinishReason.OTHER;
        };
    }

    public LanguageModelUsage mapUsage(ChatResponse response) {
        var metadata = response.getMetadata();
        if (metadata == null || metadata.getUsage() == null) {
            return null;
        }
        var usage = metadata.getUsage();
        if (usage instanceof EmptyUsage) {
            return null;
        }
        var input = usage.getPromptTokens();
        var output = usage.getCompletionTokens();
        var total = usage.getTotalTokens();
        if (!hasUsageData(input, output, total, usage.getNativeUsage())) {
            return null;
        }
        return LanguageModelUsage.builder()
                .inputTokens(input)
                .outputTokens(output)
                .reasoningTokens(usageReasoningTokens(usage))
                .totalTokens(total)
                .raw(usage.getNativeUsage())
                .build();
    }

    private Integer usageReasoningTokens(Usage usage) {
        if (usage instanceof ProviderUsage typed
                && typed.reasoningTokens() != null
                && typed.reasoningTokens() <= Integer.MAX_VALUE) {
            return typed.reasoningTokens().intValue();
        }
        return reasoningTokens(usage.getNativeUsage());
    }

    public Map<String, Object> mapMetadata(ChatResponse response) {
        var metadata = response.getMetadata();
        if (metadata == null) {
            return Map.of();
        }
        var map = new LinkedHashMap<String, Object>();
        metadata.entrySet().forEach(entry -> {
            if (!isNormalizedMetadataKey(entry.getKey())) {
                map.put(entry.getKey(), sanitizeValue(entry.getValue()));
            }
        });
        return map;
    }

    public List<GenerationContentPart> contentParts(String text, List<ReasoningPart> reasoning) {
        var content = new ArrayList<GenerationContentPart>();
        nullSafe(reasoning).stream().map(GenerationContentPart::reasoning).forEach(content::add);
        if (hasContent(text)) {
            content.add(GenerationContentPart.text(text));
        }
        return content;
    }

    public TextStreamPart streamPart(GenerationContentPart part) {
        if (PartType.isSource(part.getType())) {
            return TextStreamPart.source(part);
        }
        if (PartType.isFile(part.getType())) {
            return TextStreamPart.file(part);
        }
        return TextStreamPart.raw(Map.of("ignoredPartType", part.getType()));
    }

    public List<GenerationContentPart> sourceAndFileParts(ChatResponse response) {
        var metadata = responseMetadataValues(response);
        if (metadata.isEmpty()) {
            return List.of();
        }
        var parts = new ArrayList<GenerationContentPart>();
        addSourceParts(parts, metadata.get("sources"));
        addSourceParts(parts, metadata.get("source"));
        addFileParts(parts, metadata.get("files"));
        addFileParts(parts, metadata.get("file"));
        return parts;
    }

    public List<GenerationWarning> mapWarnings(ChatResponse response) {
        var warnings = warningValues(response);
        if (warnings == null) {
            return List.of();
        }
        if (warnings instanceof Collection<?> collection) {
            return mapWarningCollection(collection);
        }
        return List.of(mapWarning(warnings));
    }

    public GenerationRequestMetadata mapRequestMetadata(ChatResponse response) {
        var metadata = response.getMetadata();
        return GenerationRequestMetadata.builder()
                .model(metadata != null ? metadata.getModel() : null)
                .metadata(Map.of("providerType", providerType))
                .build();
    }

    public GenerationResponseMetadata mapResponseMetadata(
            ChatResponse response, String text, List<ReasoningPart> reasoning, List<ToolCall> toolCalls) {
        var metadata = response.getMetadata();
        return GenerationResponseMetadata.builder()
                .id(metadata != null ? metadata.getId() : null)
                .model(metadata != null ? metadata.getModel() : null)
                .messages(messageMapper.responseMessages(text, reasoning, toolCalls))
                .metadata(mapMetadata(response))
                .build();
    }

    public List<ReasoningPart> reasoningParts(String reasoning) {
        if (!hasText(reasoning)) {
            return List.of();
        }
        return List.of(ReasoningPart.builder()
                .text(reasoning)
                .providerMetadata(Map.of())
                .build());
    }

    public Map<String, Object> sanitizedRawDiagnostic(ChatResponse response) {
        var metadata = response.getMetadata();
        if (metadata == null) {
            return Map.of();
        }
        var raw = new LinkedHashMap<String, Object>();
        metadata.entrySet().forEach(entry -> {
            var key = entry.getKey();
            if (key != null && isRawDiagnosticKey(key)) {
                raw.put(key, sanitizeValue(entry.getValue()));
            }
        });
        return raw;
    }

    public Object sanitizeValue(Object value) {
        if (value instanceof Map<?, ?> map) {
            var sanitized = new LinkedHashMap<String, Object>();
            map.forEach((key, nestedValue) -> {
                var keyString = key != null ? key.toString() : "";
                sanitized.put(keyString, isSensitiveKey(keyString) ? "[REDACTED]" : sanitizeValue(nestedValue));
            });
            return sanitized;
        }
        if (value instanceof Collection<?> collection) {
            return collection.stream().map(this::sanitizeValue).toList();
        }
        return value;
    }

    @SuppressWarnings("unchecked")
    private GenerationWarning mapWarning(Object value) {
        if (value instanceof GenerationWarning warning) {
            return warning;
        }
        if (value instanceof Map<?, ?> map) {
            var code = map.get("code");
            var message = map.get("message");
            return GenerationWarning.builder()
                    .code(code != null ? code.toString() : null)
                    .message(message != null ? message.toString() : null)
                    .providerMetadata((Map<String, Object>) sanitizeValue(map))
                    .build();
        }
        return GenerationWarning.builder()
                .message(value != null ? value.toString() : null)
                .build();
    }

    private Map<String, Object> responseMetadataValues(ChatResponse response) {
        var values = new LinkedHashMap<String, Object>();
        if (response == null) {
            return values;
        }
        appendResponseMetadata(values, response);
        appendOutputMetadata(values, response);
        return values;
    }

    private void appendResponseMetadata(Map<String, Object> values, ChatResponse response) {
        if (response.getMetadata() == null) {
            return;
        }
        response.getMetadata().entrySet().forEach(entry -> values.put(entry.getKey(), sanitizeValue(entry.getValue())));
    }

    private void appendOutputMetadata(Map<String, Object> values, ChatResponse response) {
        var result = response.getResult();
        var output = result != null ? result.getOutput() : null;
        if (output != null && output.getMetadata() != null) {
            output.getMetadata().forEach((key, value) -> values.put(key, sanitizeValue(value)));
        }
    }

    private void addSourceParts(List<GenerationContentPart> parts, Object value) {
        for (var item : metadataItems(value)) {
            var id = stringValue(item.get("id"));
            var url = firstString(item, "url", "uri", "sourceUrl");
            var title = firstString(item, "title", "name");
            parts.add(GenerationContentPart.source(id, url, title, item));
        }
    }

    private void addFileParts(List<GenerationContentPart> parts, Object value) {
        for (var item : metadataItems(value)) {
            var id = stringValue(item.get("id"));
            var url = firstString(item, "url", "uri", "downloadUrl");
            var title = firstString(item, "title", "name", "filename");
            var mediaType = firstString(item, "mediaType", "mimeType", "contentType");
            var data = item.get("data");
            parts.add(GenerationContentPart.file(id, url, title, mediaType, data, item));
        }
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> metadataItems(Object value) {
        if (value instanceof Collection<?> collection) {
            return collection.stream()
                    .filter(Map.class::isInstance)
                    .map(item -> (Map<String, Object>) sanitizeValue(item))
                    .toList();
        }
        if (value instanceof Map<?, ?> map) {
            return List.of((Map<String, Object>) sanitizeValue(map));
        }
        return List.of();
    }

    private String firstString(Map<String, Object> map, String... keys) {
        for (var key : keys) {
            var value = stringValue(map.get(key));
            if (hasText(value)) {
                return value;
            }
        }
        return null;
    }

    private String stringValue(Object value) {
        return value != null ? value.toString() : null;
    }

    private Integer reasoningTokens(Object nativeUsage) {
        if (nativeUsage == null) {
            return null;
        }
        try {
            var completionTokenDetails =
                    nativeUsage.getClass().getMethod("completionTokenDetails").invoke(nativeUsage);
            if (completionTokenDetails == null) {
                return null;
            }
            var value = completionTokenDetails
                    .getClass()
                    .getMethod("reasoningTokens")
                    .invoke(completionTokenDetails);
            return value instanceof Integer integer ? integer : null;
        } catch (ReflectiveOperationException ignored) {
            return null;
        }
    }

    private boolean hasUsageData(Integer input, Integer output, Integer total, Object nativeUsage) {
        return input != null || output != null || total != null || nativeUsage != null;
    }

    private Object warningValues(ChatResponse response) {
        var metadata = response.getMetadata();
        if (metadata == null || !metadata.containsKey("warnings")) {
            return null;
        }
        return metadata.get("warnings");
    }

    private List<GenerationWarning> mapWarningCollection(Collection<?> collection) {
        return collection.stream().map(this::mapWarning).toList();
    }

    private boolean isRawDiagnosticKey(String key) {
        var normalized = key.toLowerCase();
        return normalized.contains("raw") || normalized.contains("native");
    }

    private boolean isSensitiveKey(String key) {
        var normalized = key.toLowerCase();
        return normalized.contains("apikey")
                || normalized.contains("api_key")
                || normalized.contains("authorization")
                || normalized.contains("token")
                || normalized.contains("secret")
                || normalized.contains("password");
    }

    private boolean isNormalizedMetadataKey(String key) {
        if (key == null) {
            return false;
        }
        return switch (key) {
            case "providerType", "id", "model", "reasoning", "reasoningContent", "reasoning_content" -> true;
            default -> false;
        };
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private boolean hasContent(String value) {
        return value != null && !value.isEmpty();
    }

    private <T> List<T> nullSafe(List<T> list) {
        return list != null ? list : List.of();
    }
}
