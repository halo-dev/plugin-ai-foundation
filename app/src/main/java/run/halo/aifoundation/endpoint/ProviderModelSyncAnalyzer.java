package run.halo.aifoundation.endpoint;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;
import run.halo.aifoundation.capability.CapabilityDomain;
import run.halo.aifoundation.capability.CapabilitySource;
import run.halo.aifoundation.capability.ImageGenerationCapability;
import run.halo.aifoundation.capability.InputSource;
import run.halo.aifoundation.capability.LanguageCapability;
import run.halo.aifoundation.capability.ModelCapabilitySources;
import run.halo.aifoundation.catalog.ModelCatalogMatch;
import run.halo.aifoundation.extension.AiModel;
import run.halo.aifoundation.extension.ModelParameterConstraints;
import run.halo.aifoundation.extension.ModelParameterMappings;
import run.halo.aifoundation.extension.ModelParameterProfile;
import run.halo.aifoundation.provider.support.AdapterType;
import run.halo.aifoundation.provider.support.DiscoverySource;
import run.halo.aifoundation.provider.support.ModelFeature;
import run.halo.aifoundation.provider.support.ModelType;

/** Correlates one discovery response with the saved models of the same provider. */
@Component
public class ProviderModelSyncAnalyzer {

    /** Adds saved-model sync state to discovered items and reports saved models that the provider no longer returns. */
    public DiscoveryAnalysis analyze(List<DiscoveredModelItem> discoveredModels, List<AiModel> savedModels) {
        Map<String, AiModel> savedByModelId = new LinkedHashMap<>();
        for (var saved : savedModels) {
            var spec = saved.getSpec();
            if (spec == null || spec.getModelId() == null || saved.getMetadata() == null) {
                continue;
            }
            savedByModelId.putIfAbsent(spec.getModelId(), saved);
        }
        Set<String> discoveredModelIds = discoveredModels.stream()
                .map(DiscoveredModelItem::modelId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        var items = discoveredModels.stream()
                .map(item -> withSyncState(item, savedByModelId.get(item.modelId())))
                .toList();
        var missing = savedByModelId.entrySet().stream()
                .filter(entry -> !discoveredModelIds.contains(entry.getKey()))
                .map(Map.Entry::getValue)
                .map(ProviderModelSyncAnalyzer::missingItem)
                .toList();
        return new DiscoveryAnalysis(items, missing);
    }

    private DiscoveredModelItem withSyncState(DiscoveredModelItem remote, @Nullable AiModel saved) {
        if (saved == null || saved.getSpec() == null) {
            return new DiscoveredModelItem(
                    remote.modelId(),
                    remote.displayName(),
                    remote.name(),
                    remote.modelType(),
                    remote.features(),
                    remote.source(),
                    remote.confidence(),
                    remote.adapterType(),
                    remote.capabilities(),
                    remote.capabilitySources(),
                    remote.catalogMatch(),
                    remote.catalogParameters(),
                    ModelSyncStatus.NEW,
                    null,
                    null,
                    null,
                    true,
                    List.of());
        }
        var spec = saved.getSpec();
        var enabled = spec.isEnabled();
        var syncable = isSyncable(spec);
        return new DiscoveredModelItem(
                remote.modelId(),
                remote.displayName(),
                saved.getMetadata() == null
                        ? remote.name()
                        : saved.getMetadata().getName(),
                remote.modelType(),
                remote.features(),
                remote.source(),
                remote.confidence(),
                remote.adapterType(),
                remote.capabilities(),
                remote.capabilitySources(),
                remote.catalogMatch(),
                remote.catalogParameters(),
                enabled ? ModelSyncStatus.EXISTING : ModelSyncStatus.DISABLED,
                saved.getMetadata() == null ? null : saved.getMetadata().getName(),
                enabled,
                spec.getDisplayName(),
                syncable,
                differences(remote, spec, syncable));
    }

    private static boolean isSyncable(AiModel.AiModelSpec spec) {
        var source = spec.getDiscoverySource();
        return source != null && source != DiscoverySource.MANUAL;
    }

    static List<ModelSyncDifference> differences(
            DiscoveredModelItem remote, AiModel.AiModelSpec saved, boolean syncable) {
        var differences = new ArrayList<ModelSyncDifference>();
        // Display name is administrator-owned: report the drift but never apply it.
        add(differences, "displayName", saved.getDisplayName(), remote.displayName(), false);
        add(differences, "modelType", value(saved.getModelType()), value(remote.modelType()), syncable);
        add(differences, "adapterType", value(saved.getAdapterType()), value(remote.adapterType()), syncable);

        var languageManual = isManual(saved, CapabilityDomain.LANGUAGE);
        var imageGenerationManual = isManual(saved, CapabilityDomain.IMAGE_GENERATION);
        var featuresApplied = syncable && !languageManual && !imageGenerationManual;
        add(differences, "features", features(saved.getFeatures()), features(remote.features()), featuresApplied);

        var remoteCapabilities = remote.capabilities();
        if (remoteCapabilities != null) {
            var languageApplied = syncable && !languageManual;
            addLanguageDifferences(differences, saved, remoteCapabilities.getLanguage(), languageApplied);
            var imageApplied = syncable && !imageGenerationManual;
            addImageDifferences(differences, saved, remoteCapabilities.getImageGeneration(), imageApplied);
        }
        addCatalogMatchDifferences(differences, saved.getCatalogMatch(), remote.catalogMatch(), syncable);
        addCatalogParameterDifferences(differences, saved.getCatalogParameters(), remote.catalogParameters(), syncable);
        return differences;
    }

    private static void addCatalogMatchDifferences(
            List<ModelSyncDifference> differences,
            @Nullable ModelCatalogMatch local,
            @Nullable ModelCatalogMatch remote,
            boolean applied) {
        add(differences, "catalogMatch", catalogMatchText(local), catalogMatchText(remote), applied);
    }

    private static void addCatalogParameterDifferences(
            List<ModelSyncDifference> differences,
            @Nullable ModelParameterProfile local,
            @Nullable ModelParameterProfile remote,
            boolean applied) {
        if (local == null && remote == null) {
            return;
        }
        int before = differences.size();
        var localConstraints = local == null ? null : local.getConstraints();
        var remoteConstraints = remote == null ? null : remote.getConstraints();
        add(
                differences,
                "catalogParameters.constraints.contextTokens",
                longText(localConstraints == null ? null : localConstraints.getContextTokens()),
                longText(remoteConstraints == null ? null : remoteConstraints.getContextTokens()),
                applied);
        add(
                differences,
                "catalogParameters.constraints.inputTokens",
                longText(localConstraints == null ? null : localConstraints.getInputTokens()),
                longText(remoteConstraints == null ? null : remoteConstraints.getInputTokens()),
                applied);
        add(
                differences,
                "catalogParameters.constraints.outputTokens",
                longText(localConstraints == null ? null : localConstraints.getOutputTokens()),
                longText(remoteConstraints == null ? null : remoteConstraints.getOutputTokens()),
                applied);

        addMapDifference(
                differences,
                "catalogParameters.constraints",
                otherConstraintEntries(localConstraints),
                otherConstraintEntries(remoteConstraints),
                applied);
        addMapDifference(
                differences,
                "catalogParameters.mappings",
                mappingEntries(local == null ? null : local.getMappings()),
                mappingEntries(remote == null ? null : remote.getMappings()),
                applied);
        addMapDifference(
                differences,
                "catalogParameters.featureEvidence",
                featureEvidenceEntries(local == null ? null : local.getFeatureEvidence()),
                featureEvidenceEntries(remote == null ? null : remote.getFeatureEvidence()),
                applied);

        var localBinding = catalogBindingText(local);
        var remoteBinding = catalogBindingText(remote);
        if (!Objects.equals(localBinding, remoteBinding)
                && ((local != null && remote != null) || differences.size() == before)) {
            add(differences, "catalogParameters.binding", localBinding, remoteBinding, applied);
        }
    }

    private static void addLanguageDifferences(
            List<ModelSyncDifference> differences,
            AiModel.AiModelSpec saved,
            @Nullable LanguageCapability remote,
            boolean applied) {
        var local =
                saved.getCapabilities() == null ? null : saved.getCapabilities().getLanguage();
        add(
                differences,
                "capabilities.language.imageInput",
                booleanText(local == null ? null : local.getImageInput()),
                booleanText(remote == null ? null : remote.getImageInput()),
                applied);
        add(
                differences,
                "capabilities.language.fileInput",
                booleanText(local == null ? null : local.getFileInput()),
                booleanText(remote == null ? null : remote.getFileInput()),
                applied);
        add(
                differences,
                "capabilities.language.reasoningHistory",
                booleanText(local == null ? null : local.getReasoningHistory()),
                booleanText(remote == null ? null : remote.getReasoningHistory()),
                applied);
        add(
                differences,
                "capabilities.language.inputMediaTypes",
                list(local == null ? null : local.getInputMediaTypes()),
                list(remote == null ? null : remote.getInputMediaTypes()),
                applied);
        add(
                differences,
                "capabilities.language.inputSources",
                list(
                        local == null || local.getInputSources() == null
                                ? null
                                : local.getInputSources().stream()
                                        .map(InputSource::getValue)
                                        .toList()),
                list(
                        remote == null || remote.getInputSources() == null
                                ? null
                                : remote.getInputSources().stream()
                                        .map(InputSource::getValue)
                                        .toList()),
                applied);
    }

    private static void addImageDifferences(
            List<ModelSyncDifference> differences,
            AiModel.AiModelSpec saved,
            @Nullable ImageGenerationCapability remote,
            boolean applied) {
        var local =
                saved.getCapabilities() == null ? null : saved.getCapabilities().getImageGeneration();
        add(
                differences,
                "capabilities.imageGeneration.textToImage",
                booleanText(local == null ? null : local.getTextToImage()),
                booleanText(remote == null ? null : remote.getTextToImage()),
                applied);
        add(
                differences,
                "capabilities.imageGeneration.imageToImage",
                booleanText(local == null ? null : local.getImageToImage()),
                booleanText(remote == null ? null : remote.getImageToImage()),
                applied);
        add(
                differences,
                "capabilities.imageGeneration.maskInput",
                booleanText(local == null ? null : local.getMaskInput()),
                booleanText(remote == null ? null : remote.getMaskInput()),
                applied);
        add(
                differences,
                "capabilities.imageGeneration.maxImagesPerCall",
                numberText(local == null ? null : local.getMaxImagesPerCall()),
                numberText(remote == null ? null : remote.getMaxImagesPerCall()),
                applied);
        add(
                differences,
                "capabilities.imageGeneration.sizes",
                list(local == null ? null : local.getSizes()),
                list(remote == null ? null : remote.getSizes()),
                applied);
        add(
                differences,
                "capabilities.imageGeneration.aspectRatios",
                list(local == null ? null : local.getAspectRatios()),
                list(remote == null ? null : remote.getAspectRatios()),
                applied);
        add(
                differences,
                "capabilities.imageGeneration.outputMediaTypes",
                list(local == null ? null : local.getOutputMediaTypes()),
                list(remote == null ? null : remote.getOutputMediaTypes()),
                applied);
    }

    private static boolean isManual(AiModel.AiModelSpec spec, CapabilityDomain domain) {
        ModelCapabilitySources sources = spec.getCapabilitySources();
        if (sources == null && spec.getCapabilities() != null) {
            sources = spec.getCapabilities().getSources();
        }
        return sources != null && sources.source(domain) == CapabilitySource.MANUAL;
    }

    private static void add(
            List<ModelSyncDifference> differences,
            String field,
            @Nullable String localValue,
            @Nullable String remoteValue,
            boolean applied) {
        var local = blankToNull(localValue);
        var remote = blankToNull(remoteValue);
        if (Objects.equals(local, remote)) {
            return;
        }
        differences.add(new ModelSyncDifference(field, local, remote, applied));
    }

    private static MissingRemoteModelItem missingItem(AiModel saved) {
        var spec = saved.getSpec();
        return new MissingRemoteModelItem(
                saved.getMetadata() == null ? null : saved.getMetadata().getName(),
                spec.getModelId(),
                spec.getDisplayName(),
                spec.getModelType(),
                spec.isEnabled());
    }

    @Nullable
    private static String value(@Nullable Enum<?> value) {
        if (value == null) {
            return null;
        }
        if (value instanceof ModelType modelType) {
            return modelType.getValue();
        }
        if (value instanceof AdapterType adapterType) {
            return adapterType.getValue();
        }
        return value.name();
    }

    @Nullable
    private static String features(@Nullable List<ModelFeature> features) {
        if (features == null || features.isEmpty()) {
            return null;
        }
        return features.stream()
                .map(ModelFeature::getValue)
                .sorted()
                .reduce((left, right) -> left + ", " + right)
                .orElse(null);
    }

    @Nullable
    private static String list(@Nullable List<String> values) {
        if (values == null || values.isEmpty()) {
            return null;
        }
        return String.join(", ", values);
    }

    @Nullable
    private static String booleanText(@Nullable Boolean value) {
        return value == null ? null : value.toString();
    }

    @Nullable
    private static String numberText(@Nullable Integer value) {
        return value == null ? null : value.toString();
    }

    @Nullable
    private static String longText(@Nullable Long value) {
        return value == null ? null : value.toString();
    }

    @Nullable
    private static String catalogMatchText(@Nullable ModelCatalogMatch match) {
        if (match == null) {
            return null;
        }
        var providerId = blankToNull(match.providerId());
        var modelId = blankToNull(match.modelId());
        var fields = sortedDistinctList(match.fields());
        if (providerId == null && modelId == null && fields == null) {
            return null;
        }
        var identity = providerId != null && modelId != null
                ? providerId + "/" + modelId
                : providerId != null ? providerId : modelId;
        if (fields == null) {
            return identity;
        }
        return identity == null ? fields : identity + " (" + fields + ")";
    }

    @Nullable
    private static String catalogBindingText(@Nullable ModelParameterProfile profile) {
        if (profile == null) {
            return null;
        }
        var parts = new ArrayList<String>();
        var providerType = blankToNull(profile.getProviderType());
        if (providerType != null) {
            parts.add(providerType);
        }
        var adapter = value(profile.getAdapterType());
        if (adapter != null) {
            parts.add(adapter);
        }
        var modelId = blankToNull(profile.getModelId());
        if (modelId != null) {
            parts.add(modelId);
        }
        var baseUrl = blankToNull(profile.getProviderBaseUrl());
        if (baseUrl != null) {
            parts.add(baseUrl);
        }
        return parts.isEmpty() ? null : String.join(" / ", parts);
    }

    private static Map<String, String> otherConstraintEntries(@Nullable ModelParameterConstraints constraints) {
        var entries = new LinkedHashMap<String, String>();
        if (constraints == null) {
            return entries;
        }
        putIfPresent(entries, "temperature", booleanText(constraints.getTemperature()));
        putIfPresent(entries, "topP", booleanText(constraints.getTopP()));
        putIfPresent(entries, "topK", booleanText(constraints.getTopK()));
        putIfPresent(entries, "toolCalling", booleanText(constraints.getToolCalling()));
        putIfPresent(entries, "structuredOutput", booleanText(constraints.getStructuredOutput()));
        putIfPresent(entries, "toolStrict", booleanText(constraints.getToolStrict()));
        putIfPresent(entries, "store", booleanText(constraints.getStore()));
        putIfPresent(entries, "streamUsage", booleanText(constraints.getStreamUsage()));
        putIfPresent(entries, "promptCacheKey", booleanText(constraints.getPromptCacheKey()));
        putIfPresent(entries, "toolChoices", sortedDistinctList(constraints.getToolChoices()));
        putIfPresent(entries, "serviceTiers", sortedDistinctList(constraints.getServiceTiers()));
        var reasoning = constraints.getReasoning();
        if (reasoning != null) {
            putIfPresent(entries, "reasoning.supported", booleanText(reasoning.getSupported()));
            putIfPresent(entries, "reasoning.toggle", booleanText(reasoning.getToggle()));
            putIfPresent(entries, "reasoning.efforts", sortedDistinctList(reasoning.getEfforts()));
            putIfPresent(entries, "reasoning.budgetMinimum", longText(reasoning.getBudgetMinimum()));
            putIfPresent(entries, "reasoning.budgetMaximum", longText(reasoning.getBudgetMaximum()));
        }
        return entries;
    }

    private static Map<String, String> mappingEntries(@Nullable ModelParameterMappings mappings) {
        var entries = new LinkedHashMap<String, String>();
        if (mappings == null) {
            return entries;
        }
        var language = mappings.getLanguage();
        if (language != null) {
            putSelection(entries, "language.maxOutputTokens", language.getMaxOutputTokens());
            putSelection(entries, "language.temperature", language.getTemperature());
            putSelection(entries, "language.topP", language.getTopP());
            putSelection(entries, "language.topK", language.getTopK());
            putSelection(entries, "language.minP", language.getMinP());
            putSelection(entries, "language.presencePenalty", language.getPresencePenalty());
            putSelection(entries, "language.frequencyPenalty", language.getFrequencyPenalty());
            putSelection(entries, "language.repetitionPenalty", language.getRepetitionPenalty());
            putSelection(entries, "language.stopSequences", language.getStopSequences());
            putSelection(entries, "language.seed", language.getSeed());
            putSelection(entries, "language.logprobs", language.getLogprobs());
            putSelection(entries, "language.topLogprobs", language.getTopLogprobs());
            putSelection(entries, "language.parallelToolCalls", language.getParallelToolCalls());
            putSelection(entries, "language.reasoning", language.getReasoning());
        }
        var embedding = mappings.getEmbedding();
        if (embedding != null) {
            putSelection(entries, "embedding.dimensions", embedding.getDimensions());
        }
        var rerank = mappings.getRerank();
        if (rerank != null) {
            putSelection(entries, "rerank.topN", rerank.getTopN());
        }
        var image = mappings.getImageGeneration();
        if (image != null) {
            putSelection(entries, "imageGeneration.n", image.getN());
            putSelection(entries, "imageGeneration.size", image.getSize());
            putSelection(entries, "imageGeneration.aspectRatio", image.getAspectRatio());
            putSelection(entries, "imageGeneration.seed", image.getSeed());
            putSelection(entries, "imageGeneration.responseFormat", image.getResponseFormat());
            putSelection(entries, "imageGeneration.negativePrompt", image.getNegativePrompt());
        }
        return entries;
    }

    private static void putSelection(
            Map<String, String> entries, String key, @Nullable ModelParameterMappings.Selection selection) {
        putIfPresent(entries, key, selectionText(selection));
    }

    @Nullable
    private static String selectionText(@Nullable ModelParameterMappings.Selection selection) {
        if (selection == null) {
            return null;
        }
        var mode = selection.getMode() == null ? ModelParameterMappings.Mode.INHERIT : selection.getMode();
        var template = blankToNull(selection.getTemplate());
        var field = blankToNull(selection.getField());
        var reasoning = reasoningMappingText(selection.getReasoningMapping());
        if (mode == ModelParameterMappings.Mode.INHERIT && template == null && field == null && reasoning == null) {
            return null;
        }
        if (mode == ModelParameterMappings.Mode.UNSUPPORTED && template == null && field == null && reasoning == null) {
            return "unsupported";
        }
        var parts = new ArrayList<String>();
        if (mode == ModelParameterMappings.Mode.TEMPLATE && template != null) {
            parts.add(template);
        } else {
            parts.add(mode.name().toLowerCase(Locale.ROOT) + (template != null ? ":" + template : ""));
        }
        if (field != null) {
            parts.add("field=" + field);
        }
        if (reasoning != null) {
            parts.add("reasoning={" + reasoning + "}");
        }
        return String.join(" ", parts);
    }

    @Nullable
    private static String reasoningMappingText(@Nullable ModelParameterMappings.ReasoningMapping mapping) {
        if (mapping == null) {
            return null;
        }
        var entries = new LinkedHashMap<String, String>();
        putIfPresent(entries, "enabled", reasoningValueText(mapping.getEnabled()));
        putIfPresent(entries, "disabled", reasoningValueText(mapping.getDisabled()));
        putIfPresent(entries, "low", reasoningValueText(mapping.getLow()));
        putIfPresent(entries, "medium", reasoningValueText(mapping.getMedium()));
        putIfPresent(entries, "high", reasoningValueText(mapping.getHigh()));
        if (entries.isEmpty()) {
            return null;
        }
        return entries.entrySet().stream()
                .map(entry -> entry.getKey() + "=" + entry.getValue())
                .collect(Collectors.joining(", "));
    }

    @Nullable
    private static String reasoningValueText(@Nullable ModelParameterMappings.ReasoningValueMapping value) {
        if (value == null) {
            return null;
        }
        var field = blankToNull(value.getField());
        var raw = blankToNull(value.getValue());
        var valueType = value.getValueType() == null
                ? null
                : value.getValueType().name().toLowerCase(Locale.ROOT);
        var additional = value.getAdditionalValues() == null
                ? List.<String>of()
                : value.getAdditionalValues().stream()
                        .map(ProviderModelSyncAnalyzer::reasoningValueText)
                        .filter(Objects::nonNull)
                        .toList();
        if (field == null && raw == null && valueType == null && additional.isEmpty()) {
            return null;
        }
        var base = (field == null ? "" : field)
                + (raw == null ? "" : ":" + raw)
                + (valueType == null ? "" : "(" + valueType + ")");
        if (additional.isEmpty()) {
            return base;
        }
        var extra = String.join("+", additional);
        return base.isEmpty() ? extra : base + "+" + extra;
    }

    private static Map<String, String> featureEvidenceEntries(@Nullable Map<ModelFeature, Boolean> evidence) {
        var entries = new TreeMap<String, String>();
        if (evidence == null || evidence.isEmpty()) {
            return entries;
        }
        evidence.forEach((feature, supported) -> {
            if (feature != null && supported != null) {
                entries.put(feature.getValue(), supported.toString());
            }
        });
        return entries;
    }

    private static void addMapDifference(
            List<ModelSyncDifference> differences,
            String field,
            Map<String, String> local,
            Map<String, String> remote,
            boolean applied) {
        if (local.equals(remote)) {
            return;
        }
        var keys = new LinkedHashSet<String>();
        keys.addAll(local.keySet());
        keys.addAll(remote.keySet());
        var diffKeys = keys.stream()
                .filter(key -> !Objects.equals(local.get(key), remote.get(key)))
                .toList();
        add(differences, field, formatMapEntries(local, diffKeys), formatMapEntries(remote, diffKeys), applied);
    }

    @Nullable
    private static String formatMapEntries(Map<String, String> map, List<String> keys) {
        var parts = keys.stream()
                .filter(map::containsKey)
                .map(key -> key + "=" + map.get(key))
                .toList();
        return parts.isEmpty() ? null : String.join(", ", parts);
    }

    private static void putIfPresent(Map<String, String> entries, String key, @Nullable String value) {
        var normalized = blankToNull(value);
        if (normalized != null) {
            entries.put(key, normalized);
        }
    }

    @Nullable
    private static String sortedDistinctList(@Nullable List<String> values) {
        if (values == null || values.isEmpty()) {
            return null;
        }
        var normalized = values.stream()
                .map(ProviderModelSyncAnalyzer::blankToNull)
                .filter(Objects::nonNull)
                .distinct()
                .sorted()
                .toList();
        return normalized.isEmpty() ? null : String.join(", ", normalized);
    }

    @Nullable
    private static String blankToNull(@Nullable String value) {
        return value == null || value.isBlank() ? null : value;
    }

    /** Result of correlating discovery output with saved models. */
    public record DiscoveryAnalysis(List<DiscoveredModelItem> models, List<MissingRemoteModelItem> missingModels) {}
}
