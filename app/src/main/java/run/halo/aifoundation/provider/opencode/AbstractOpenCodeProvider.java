package run.halo.aifoundation.provider.opencode;

import java.net.URI;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.embedding.EmbeddingModel;
import reactor.core.publisher.Mono;
import run.halo.aifoundation.capability.CapabilitySource;
import run.halo.aifoundation.capability.DecisionCapability;
import run.halo.aifoundation.capability.InputSource;
import run.halo.aifoundation.capability.LanguageCapability;
import run.halo.aifoundation.capability.ModelCapabilities;
import run.halo.aifoundation.capability.ModelCapabilitySources;
import run.halo.aifoundation.decision.DecisionQuestionType;
import run.halo.aifoundation.extension.AiProvider;
import run.halo.aifoundation.provider.AbstractAiProviderType;
import run.halo.aifoundation.provider.mapping.DefaultParameterMapping;
import run.halo.aifoundation.provider.mapping.ModelParameter;
import run.halo.aifoundation.provider.protocol.chatcompletions.ChatCompletionsOptions;
import run.halo.aifoundation.provider.support.AdapterProtocol;
import run.halo.aifoundation.provider.support.AdapterType;
import run.halo.aifoundation.provider.support.DiscoveredModel;
import run.halo.aifoundation.provider.support.DiscoveryConfidence;
import run.halo.aifoundation.provider.support.DiscoverySource;
import run.halo.aifoundation.provider.support.EmbeddingModelProviderOptions;
import run.halo.aifoundation.provider.support.LanguageModelProviderOptions;
import run.halo.aifoundation.provider.support.ModelFeature;
import run.halo.aifoundation.provider.support.ModelType;
import run.halo.aifoundation.provider.support.ProviderDecisionClient;
import run.halo.aifoundation.provider.support.ProviderFeatureSets;
import run.halo.aifoundation.provider.support.ProviderModelRef;
import run.halo.aifoundation.provider.support.ReasoningControlOptions;
import run.halo.aifoundation.provider.support.StructuredOutputSupport;

/** Shared OpenCode Zen and OpenCode Go gateway integration. */
@Slf4j
public abstract class AbstractOpenCodeProvider extends AbstractAiProviderType {

    @Override
    public boolean isBuiltIn() {
        return true;
    }

    @Override
    public boolean requiresBaseUrl() {
        return false;
    }

    @Override
    public String getIconUrl() {
        return "/plugins/ai-foundation/assets/static/brands/opencode.png";
    }

    @Override
    public String getWebsiteUrl() {
        return "https://opencode.ai";
    }

    @Override
    public String getCompletionsPath() {
        return "/openai/v1/chat/completions";
    }

    @Override
    public String getChatEndpointPath() {
        return "/openai/v1/chat/completions";
    }

    @Override
    public String getEmbeddingEndpointPath() {
        return "/openai/v1/embeddings";
    }

    @Override
    public List<AdapterType> getSupportedAdapterTypes() {
        return List.of(
                AdapterType.OPENCODE_RESPONSES,
                AdapterType.OPENCODE_CHAT,
                AdapterType.OPENCODE_MESSAGES,
                AdapterType.OPENCODE_EMBEDDING,
                AdapterType.OPENCODE_SYSTEM_ONE);
    }

    @Override
    public List<ModelFeature> getSupportedFeatures() {
        return ProviderFeatureSets.ALL;
    }

    @Override
    public List<ModelFeature> getSupportedFeatures(AdapterType adapterType) {
        return switch (adapterType) {
            case OPENCODE_RESPONSES, OPENCODE_CHAT -> ProviderFeatureSets.ALL;
            case OPENCODE_MESSAGES -> ProviderFeatureSets.VISION_REASONING;
            default -> List.of();
        };
    }

    @Override
    protected String defaultReasoningMappingTemplate() {
        return "reasoning.responses-effort";
    }

    @Override
    protected String defaultReasoningMappingTemplate(AdapterType adapterType) {
        return switch (adapterType) {
            case OPENCODE_RESPONSES -> "reasoning.responses-effort";
            case OPENCODE_CHAT -> "reasoning.effort";
            case OPENCODE_MESSAGES -> "reasoning.opencode-messages";
            default -> null;
        };
    }

    @Override
    public Map<ModelParameter, DefaultParameterMapping> getDefaultParameterMappings() {
        var defaults = new EnumMap<ModelParameter, DefaultParameterMapping>(ModelParameter.class);
        defaults.putAll(super.getDefaultParameterMappings());
        defaults.put(
                ModelParameter.MAX_OUTPUT_TOKENS, DefaultParameterMapping.template("openai.max-completion-tokens"));
        return Map.copyOf(defaults);
    }

    @Override
    public ChatModel buildChatModel(AiProvider provider, String apiKey, String modelId) {
        return new OpenCodeResponsesModel(
                languageOptions(provider, apiKey, modelId, AdapterType.OPENCODE_RESPONSES),
                webClientBuilder(provider),
                getProviderType());
    }

    @Override
    public ChatModel buildChatModel(AiProvider provider, String apiKey, ProviderModelRef model) {
        var resolved = resolveModel(model);
        var options = languageOptions(provider, apiKey, resolved.modelId(), resolved.adapterType());
        return switch (resolved.adapterType()) {
            case OPENCODE_RESPONSES ->
                new OpenCodeResponsesModel(options, webClientBuilder(provider), getProviderType());
            case OPENCODE_CHAT -> new OpenCodeChatModel(options, webClientBuilder(provider), getProviderType());
            case OPENCODE_MESSAGES -> new OpenCodeMessagesModel(options, webClientBuilder(provider), getProviderType());
            default ->
                throw new IllegalArgumentException("Unsupported OpenCode language adapter: " + resolved.adapterType());
        };
    }

    @Override
    public EmbeddingModel buildEmbeddingModel(AiProvider provider, String apiKey, String modelId) {
        var options = OpenCodeEmbeddingOptions.builder()
                .baseUrl(endpointResolver(provider).openaiBaseUrl())
                .apiKey(apiKey)
                .model(modelId)
                .customHeaders(OpenCodeHeaders.defaults())
                .build();
        return new OpenCodeEmbeddingModel(getProviderType(), options, webClientBuilder(provider));
    }

    @Override
    public LanguageModelProviderOptions languageModelProviderOptions() {
        return languageModelProviderOptions(true);
    }

    @Override
    public LanguageModelProviderOptions languageModelProviderOptions(AdapterType adapterType) {
        if (adapterType == AdapterType.OPENCODE_MESSAGES) {
            return languageModelProviderOptions(false);
        }
        return languageModelProviderOptions();
    }

    private LanguageModelProviderOptions languageModelProviderOptions(boolean nativeStrictToolSchemas) {
        var reasoning = ReasoningControlOptions.unsupported();
        var optionsFactory =
                chatCompletionsOptionsFactory(reasoning, nativeStrictToolSchemas, StructuredOutputSupport.JSON_SCHEMA);
        return chatCompletionsProviderOptionsBuilder()
                .reasoningHistorySupported(true)
                .streamToolCallsForReasoning(true)
                .requestHeadersSupported(true)
                .seedSupported(true)
                .nativeStrictToolSchemas(nativeStrictToolSchemas)
                .structuredOutputSupport(StructuredOutputSupport.JSON_SCHEMA)
                .chatOptionsFactory(optionsFactory::basic)
                .toolCallingChatOptionsFactory(optionsFactory::toolCalling)
                .structuredOutputChatOptionsFactory(optionsFactory::structured)
                .reasoningControlOptions(reasoning)
                .reasoningContentExtractor(this::reasoningContent)
                .build();
    }

    @Override
    public EmbeddingModelProviderOptions embeddingModelProviderOptions() {
        return new EmbeddingModelProviderOptions(OpenCodeEmbeddingOptionsFactory::build);
    }

    @Override
    public DecisionCapability decisionCapabilities() {
        return DecisionCapability.builder()
                .questionTypes(
                        List.of(DecisionQuestionType.YES_NO, DecisionQuestionType.CHOICE, DecisionQuestionType.SCORE))
                .structuredState(true)
                .maxChoiceOptions(255)
                .maxScoreLevels(10)
                .choiceProbabilities(true)
                .choiceConfidence(true)
                .scoreProbabilities(true)
                .scoreConfidence(true)
                .scoreLegend(true)
                .build();
    }

    @Override
    public ProviderDecisionClient buildDecisionClient(AiProvider provider, String apiKey, ProviderModelRef model) {
        var resolved = resolveModel(model);
        if (resolved.adapterType() != AdapterType.OPENCODE_SYSTEM_ONE) {
            throw new IllegalArgumentException("Unsupported OpenCode decision adapter: " + resolved.adapterType());
        }
        validateNativeModelOptions(resolved);
        return new OpenCodeDecisionClient(
                getProviderType(),
                endpointResolver(provider).systemOneBaseUrl(),
                apiKey,
                resolved.modelId(),
                webClientBuilder(provider));
    }

    @Override
    public void validateNativeModelOptions(ProviderModelRef model) {
        super.validateNativeModelOptions(model);
        if (model.modelType() == ModelType.DECISION
                && model.nativeOptions() != null
                && !model.nativeOptions().isEmpty()) {
            throw new IllegalArgumentException("OpenCode decision models do not accept native options");
        }
    }

    @Override
    public Mono<List<DiscoveredModel>> discoverModels(AiProvider provider, String apiKey) {
        var endpoint = endpointResolver(provider).modelsUrl();
        return getDiscoveryJson(
                        provider,
                        apiKey,
                        ignored -> URI.create(endpoint),
                        request -> request.header(OpenCodeHeaders.USER_AGENT_HEADER, OpenCodeHeaders.USER_AGENT))
                .map(root -> {
                    var data = listValue(root, "data");
                    if (data == null) {
                        log.warn("OpenCode model catalog is missing data for provider type {}", getProviderType());
                        return List.<DiscoveredModel>of();
                    }
                    var models = new LinkedHashMap<String, DiscoveredModel>();
                    for (var item : data) {
                        if (!(item instanceof Map<?, ?> node)) {
                            continue;
                        }
                        var discovered = discoveredModel(node);
                        if (discovered != null) {
                            models.putIfAbsent(discovered.modelType() + ":" + discovered.modelId(), discovered);
                        }
                    }
                    return List.copyOf(models.values());
                });
    }

    protected OpenCodeEndpointResolver endpointResolver(AiProvider provider) {
        return new OpenCodeEndpointResolver(resolveBaseUrl(provider));
    }

    private ChatCompletionsOptions languageOptions(
            AiProvider provider, String apiKey, String modelId, AdapterType adapterType) {
        var resolver = endpointResolver(provider);
        var baseUrl =
                adapterType == AdapterType.OPENCODE_MESSAGES ? resolver.anthropicBaseUrl() : resolver.openaiBaseUrl();
        var endpointPath = switch (adapterType) {
            case OPENCODE_RESPONSES -> "/responses";
            case OPENCODE_MESSAGES -> "/messages";
            default -> "/chat/completions";
        };
        return ChatCompletionsOptions.builder()
                .baseUrl(baseUrl)
                .endpointPath(endpointPath)
                .apiKey(apiKey)
                .model(modelId)
                .customHeaders(OpenCodeHeaders.language())
                .build();
    }

    private DiscoveredModel discoveredModel(Map<?, ?> node) {
        var modelId = stringValue(node, "id");
        if (modelId.isBlank()) {
            return null;
        }
        var type = stringValue(node, "type").toLowerCase(Locale.ROOT);
        return switch (type) {
            case "chat" -> languageModel(node, modelId);
            case "embedding" -> typedModel(node, modelId, ModelType.EMBEDDING, AdapterType.OPENCODE_EMBEDDING);
            case "decision" -> typedModel(node, modelId, ModelType.DECISION, AdapterType.OPENCODE_SYSTEM_ONE);
            default -> null;
        };
    }

    private DiscoveredModel languageModel(Map<?, ?> node, String modelId) {
        var adapterType = languageAdapter(node);
        var features = new LinkedHashSet<ModelFeature>();
        features.add(ModelFeature.STREAMING);
        var evidence = new EnumMap<ModelFeature, Boolean>(ModelFeature.class);
        var capabilities = mapValue(node.get("capabilities"));
        if (capabilities != null) {
            recordFeature(evidence, features, capabilities, "tools", ModelFeature.TOOL_CALL);
            recordBoolean(evidence, features, capabilities, "structured_output", ModelFeature.STRUCTURED_OUTPUT);
            if (capabilities.get("reasoning") instanceof Map<?, ?> reasoning
                    && reasoning.get("supported") instanceof Boolean value) {
                evidence.put(ModelFeature.REASONING, value);
                if (value) {
                    features.add(ModelFeature.REASONING);
                }
            }
        }
        var modalities = mapValue(node.get("modalities"));
        var inputs = strings(modalities != null ? modalities.get("input") : null);
        var mediaTypes = new LinkedHashSet<String>();
        var hasImage = false;
        var hasAudio = false;
        var hasPdf = false;
        if (inputs != null) {
            for (var input : inputs) {
                var normalized = input.toLowerCase(Locale.ROOT);
                if ("image".equals(normalized) || normalized.startsWith("image/")) {
                    hasImage = true;
                    mediaTypes.add("image".equals(normalized) ? "image/*" : normalized);
                } else if (("audio".equals(normalized) || normalized.startsWith("audio/"))
                        && adapterType.getProtocol() == AdapterProtocol.CHAT_COMPLETIONS) {
                    hasAudio = true;
                    mediaTypes.add("audio".equals(normalized) ? "audio/*" : normalized);
                } else if (("application/pdf".equals(normalized) || "pdf".equals(normalized))
                        && adapterType.getProtocol() == AdapterProtocol.RESPONSES) {
                    hasPdf = true;
                    mediaTypes.add("application/pdf");
                }
            }
        }
        var language = LanguageCapability.builder();
        var hasDeclaredCapabilities = capabilities != null || inputs != null;
        if (inputs != null) {
            evidence.put(ModelFeature.VISION, hasImage);
            evidence.put(ModelFeature.AUDIO_INPUT, hasAudio);
            if (hasImage) {
                features.add(ModelFeature.VISION);
            }
            if (hasAudio) {
                features.add(ModelFeature.AUDIO_INPUT);
            }
            language.imageInput(hasImage)
                    .fileInput(hasAudio || hasPdf)
                    .inputMediaTypes(List.copyOf(mediaTypes))
                    .inputSources(mediaTypes.isEmpty() ? List.of() : List.of(InputSource.DATA));
        }
        if (evidence.containsKey(ModelFeature.REASONING)) {
            language.reasoningHistory(Boolean.TRUE.equals(evidence.get(ModelFeature.REASONING)));
        }
        var builder = DiscoveredModel.builder()
                .modelId(modelId)
                .displayName(stringValue(node, "name"))
                .modelType(ModelType.LANGUAGE)
                .features(Set.copyOf(features))
                .featureEvidence(Map.copyOf(evidence))
                .adapterType(adapterType)
                .source(DiscoverySource.REMOTE)
                .confidence(DiscoveryConfidence.HIGH);
        if (hasDeclaredCapabilities) {
            builder.capabilities(ModelCapabilities.builder()
                            .language(language.build())
                            .build())
                    .capabilitySources(ModelCapabilitySources.builder()
                            .language(CapabilitySource.REMOTE)
                            .build());
        }
        return builder.build();
    }

    private AdapterType languageAdapter(Map<?, ?> node) {
        var recommended = stringValue(node, "recommended_api");
        var adapter = switch (recommended) {
            case "responses" -> AdapterType.OPENCODE_RESPONSES;
            case "messages" -> AdapterType.OPENCODE_MESSAGES;
            case "chat-completions" -> AdapterType.OPENCODE_CHAT;
            default -> null;
        };
        if (adapter != null) {
            return adapter;
        }
        var api = mapValue(node.get("api"));
        if (api != null) {
            if (api.containsKey("chat-completions")) {
                return AdapterType.OPENCODE_CHAT;
            }
            if (api.containsKey("responses")) {
                return AdapterType.OPENCODE_RESPONSES;
            }
            if (api.containsKey("messages")) {
                return AdapterType.OPENCODE_MESSAGES;
            }
        }
        return AdapterType.OPENCODE_CHAT;
    }

    private DiscoveredModel typedModel(Map<?, ?> node, String modelId, ModelType modelType, AdapterType adapterType) {
        return DiscoveredModel.builder()
                .modelId(modelId)
                .displayName(stringValue(node, "name"))
                .modelType(modelType)
                .adapterType(adapterType)
                .source(DiscoverySource.REMOTE)
                .confidence(DiscoveryConfidence.HIGH)
                .build();
    }

    private void recordFeature(
            Map<ModelFeature, Boolean> evidence,
            Set<ModelFeature> features,
            Map<?, ?> capabilities,
            String field,
            ModelFeature feature) {
        if (capabilities.get(field) instanceof Map<?, ?> descriptor
                && descriptor.get("supported") instanceof Boolean value) {
            evidence.put(feature, value);
            if (value) {
                features.add(feature);
            }
        }
    }

    private void recordBoolean(
            Map<ModelFeature, Boolean> evidence,
            Set<ModelFeature> features,
            Map<?, ?> capabilities,
            String field,
            ModelFeature feature) {
        if (capabilities.get(field) instanceof Boolean value) {
            evidence.put(feature, value);
            if (value) {
                features.add(feature);
            }
        }
    }

    private Map<?, ?> mapValue(Object value) {
        return value instanceof Map<?, ?> map ? map : null;
    }

    private List<String> strings(Object value) {
        if (!(value instanceof List<?> list)) {
            return null;
        }
        var values = new ArrayList<String>();
        for (var item : list) {
            if (item == null) {
                continue;
            }
            values.add(item.toString());
        }
        return values;
    }

    private String reasoningContent(AssistantMessage message) {
        if (message == null || message.getMetadata() == null) {
            return null;
        }
        for (var key : List.of("reasoningContent", "reasoning_content", "reasoning")) {
            var value = message.getMetadata().get(key);
            if (value != null && !value.toString().isBlank()) {
                return value.toString();
            }
        }
        return null;
    }
}
