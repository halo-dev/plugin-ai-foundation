package run.halo.aifoundation.endpoint;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;
import run.halo.aifoundation.capability.ImageGenerationCapability;
import run.halo.aifoundation.capability.LanguageCapability;
import run.halo.aifoundation.catalog.ModelCatalogStatus;
import run.halo.aifoundation.extension.AiModel;
import run.halo.aifoundation.extension.AiProvider;
import run.halo.aifoundation.extension.ModelParameterProfile;
import run.halo.aifoundation.provider.AiProviderType;
import run.halo.aifoundation.provider.support.AdapterType;
import run.halo.aifoundation.provider.support.DiscoveredModel;
import run.halo.aifoundation.provider.support.DiscoverySource;
import run.halo.aifoundation.provider.support.ModelFeature;
import run.halo.aifoundation.setting.DefaultModelSlots;

@Component
@RequiredArgsConstructor
class ModelDiscoverySyncPlanner {

    private final ModelSyncMerger merger;

    ProviderModelDiscoveryResponse plan(
            AiProvider provider,
            AiProviderType providerType,
            List<DiscoveredModel> discoveredModels,
            List<AiModel> localModels,
            @Nullable DefaultModelSlots defaultSlots,
            @Nullable ModelCatalogStatus catalogStatus) {
        var providerName = provider.getMetadata().getName();
        var localByModelId = new LinkedHashMap<String, AiModel>();
        for (var model : localModels) {
            if (model.getSpec() != null && model.getSpec().getModelId() != null) {
                localByModelId.putIfAbsent(model.getSpec().getModelId(), model);
            }
        }
        var slotsByModelName = indexDefaultSlots(defaultSlots);

        var items = new ArrayList<DiscoveredModelItem>(discoveredModels.size());
        var discoveredIds = new LinkedHashSet<String>();
        int newCount = 0;
        int changedCount = 0;
        int disabledLocalCount = 0;
        int upToDateCount = 0;

        for (var dm : discoveredModels) {
            discoveredIds.add(dm.modelId());
            var effectiveAdapter = merger.resolveEffectiveAdapter(dm, providerType);
            var local = localByModelId.get(dm.modelId());

            if (local == null) {
                newCount++;
                items.add(new DiscoveredModelItem(
                        dm.modelId(),
                        dm.displayName(),
                        "",
                        dm.modelType(),
                        dm.features().stream().toList(),
                        dm.source(),
                        dm.confidence(),
                        effectiveAdapter,
                        dm.capabilities(),
                        dm.capabilitySources(),
                        dm.catalogMatch(),
                        dm.catalogParameters(),
                        ModelSyncStatus.NEW,
                        null,
                        List.of(),
                        ModelSyncAction.CREATE));
                continue;
            }

            var spec = local.getSpec();
            var manualDomains = manualDomainsOf(spec);
            var localSummary = new LocalModelSummary(
                    local.getMetadata().getName(),
                    spec.getDisplayName(),
                    spec.isEnabled(),
                    spec.getModelType(),
                    spec.getAdapterType(),
                    spec.getDiscoverySource() != null ? spec.getDiscoverySource() : DiscoverySource.MANUAL,
                    manualDomains);

            var changes = detectChanges(provider, providerType, local, dm, effectiveAdapter);
            var syncStatus = changes.isEmpty() ? ModelSyncStatus.UP_TO_DATE : ModelSyncStatus.CHANGED;
            var recommendedAction = !spec.isEnabled()
                    ? ModelSyncAction.ENABLE
                    : (changes.isEmpty() ? ModelSyncAction.NONE : ModelSyncAction.UPDATE);

            if (!spec.isEnabled()) {
                disabledLocalCount++;
            } else if (syncStatus == ModelSyncStatus.CHANGED) {
                changedCount++;
            } else {
                upToDateCount++;
            }

            items.add(new DiscoveredModelItem(
                    dm.modelId(),
                    dm.displayName(),
                    local.getMetadata().getName(),
                    dm.modelType(),
                    dm.features().stream().toList(),
                    dm.source(),
                    dm.confidence(),
                    effectiveAdapter,
                    dm.capabilities(),
                    dm.capabilitySources(),
                    dm.catalogMatch(),
                    dm.catalogParameters(),
                    syncStatus,
                    localSummary,
                    changes,
                    recommendedAction));
        }

        var missingModels = new ArrayList<MissingLocalModelItem>();
        for (var local : localModels) {
            var spec = local.getSpec();
            if (spec == null || spec.getModelId() == null || discoveredIds.contains(spec.getModelId())) {
                continue;
            }
            var source = spec.getDiscoverySource() != null ? spec.getDiscoverySource() : DiscoverySource.MANUAL;
            var name = local.getMetadata().getName();
            missingModels.add(new MissingLocalModelItem(
                    name,
                    spec.getModelId(),
                    spec.getDisplayName(),
                    spec.isEnabled(),
                    spec.getModelType(),
                    spec.getAdapterType(),
                    source,
                    source == DiscoverySource.MANUAL,
                    slotsByModelName.getOrDefault(name, List.of())));
        }

        var summary = new ModelDiscoverySyncSummary(
                items.size(), newCount, changedCount, disabledLocalCount, upToDateCount, missingModels.size());
        return new ProviderModelDiscoveryResponse(providerName, items, catalogStatus, missingModels, summary);
    }

    private List<ModelSyncFieldChange> detectChanges(
            AiProvider provider,
            AiProviderType providerType,
            AiModel local,
            DiscoveredModel dm,
            @Nullable AdapterType effectiveAdapter) {
        var spec = local.getSpec();
        var changes = new ArrayList<ModelSyncFieldChange>();

        if (dm.modelType() != null && spec.getModelType() != dm.modelType()) {
            changes.add(new ModelSyncFieldChange(
                    "modelType",
                    spec.getModelType() != null ? spec.getModelType().getValue() : null,
                    dm.modelType().getValue(),
                    false,
                    ModelSyncChangeImpact.BREAKING));
        }

        if (effectiveAdapter != null && spec.getAdapterType() != effectiveAdapter) {
            changes.add(new ModelSyncFieldChange(
                    "adapterType",
                    spec.getAdapterType() != null ? spec.getAdapterType().getValue() : null,
                    effectiveAdapter.getValue(),
                    false,
                    ModelSyncChangeImpact.BREAKING));
        }

        if (dm.displayName() != null
                && !dm.displayName().isBlank()
                && !Objects.equals(spec.getDisplayName(), dm.displayName())) {
            changes.add(new ModelSyncFieldChange(
                    "displayName",
                    spec.getDisplayName(),
                    dm.displayName(),
                    true,
                    ModelSyncChangeImpact.OVERWRITE_MANUAL));
        }

        // Only evaluate structure-dependent diffs when local structure matches discovered structure.
        if (!merger.isStructureCompatible(spec.getModelType(), spec.getAdapterType(), dm, providerType)) {
            return List.copyOf(changes);
        }

        if (merger.isStreamingProtected(spec, dm, providerType, spec.getAdapterType())) {
            changes.add(new ModelSyncFieldChange(
                    "streaming", "false", "true", true, ModelSyncChangeImpact.OVERWRITE_MANUAL));
        }

        var effectiveCatalogProfile = merger.compatibleCatalogParameters(
                dm.catalogParameters(),
                provider,
                providerType,
                spec.getModelId(),
                spec.getModelType(),
                spec.getAdapterType());
        var featureCtx = new ModelSyncMerger.FeatureMergeContext(
                spec,
                dm,
                provider,
                providerType,
                spec.getModelType(),
                spec.getAdapterType(),
                effectiveCatalogProfile != null ? effectiveCatalogProfile : spec.getCatalogParameters(),
                false);
        var desiredFeatures = merger.computeMergedFeatures(featureCtx);
        if (!merger.sameFeatureSet(spec.getFeatures(), desiredFeatures)) {
            changes.add(new ModelSyncFieldChange(
                    "features",
                    formatFeatures(spec.getFeatures()),
                    formatFeatures(desiredFeatures),
                    false,
                    ModelSyncChangeImpact.SAFE));
        }

        if (spec.getModelType() == run.halo.aifoundation.provider.support.ModelType.LANGUAGE
                && dm.capabilities() != null
                && dm.capabilities().getLanguage() != null) {
            var localLang =
                    spec.getCapabilities() != null ? spec.getCapabilities().getLanguage() : null;
            var desiredLang =
                    merger.normalizeLanguageForComparison(dm.capabilities().getLanguage(), localLang);
            if (!Objects.equals(localLang, desiredLang)) {
                var isManual = merger.isLanguageDomainManual(spec);
                changes.add(new ModelSyncFieldChange(
                        "capabilities.language",
                        summarizeLanguageCapability(localLang),
                        summarizeLanguageCapability(desiredLang),
                        isManual,
                        isManual ? ModelSyncChangeImpact.OVERWRITE_MANUAL : ModelSyncChangeImpact.SAFE));
            }
        }

        if (spec.getModelType() == run.halo.aifoundation.provider.support.ModelType.IMAGE_GENERATION
                && dm.capabilities() != null
                && dm.capabilities().getImageGeneration() != null) {
            var localImg =
                    spec.getCapabilities() != null ? spec.getCapabilities().getImageGeneration() : null;
            var desiredImg = dm.capabilities().getImageGeneration();
            if (!Objects.equals(localImg, desiredImg)) {
                var isManual = merger.isImageDomainManual(spec);
                changes.add(new ModelSyncFieldChange(
                        "capabilities.imageGeneration",
                        summarizeImageCapability(localImg),
                        summarizeImageCapability(desiredImg),
                        isManual,
                        isManual ? ModelSyncChangeImpact.OVERWRITE_MANUAL : ModelSyncChangeImpact.SAFE));
            }
        }

        if (effectiveCatalogProfile != null && !Objects.equals(spec.getCatalogParameters(), effectiveCatalogProfile)) {
            changes.add(new ModelSyncFieldChange(
                    "catalogParameters",
                    summarizeCatalogParameters(spec.getCatalogParameters()),
                    summarizeCatalogParameters(effectiveCatalogProfile),
                    false,
                    ModelSyncChangeImpact.SAFE));
        }

        return List.copyOf(changes);
    }

    private List<String> manualDomainsOf(AiModel.AiModelSpec spec) {
        var domains = new ArrayList<String>();
        if (merger.isLanguageDomainManual(spec)) {
            domains.add("language");
        }
        if (merger.isImageDomainManual(spec)) {
            domains.add("image-generation");
        }
        return List.copyOf(domains);
    }

    private Map<String, List<String>> indexDefaultSlots(@Nullable DefaultModelSlots slots) {
        var map = new HashMap<String, List<String>>();
        if (slots == null) {
            return map;
        }
        addSlot(map, slots.getLanguageModelName(), "language");
        addSlot(map, slots.getEmbeddingModelName(), "embedding");
        addSlot(map, slots.getRerankModelName(), "rerank");
        addSlot(map, slots.getImageGenerationModelName(), "image-generation");
        addSlot(map, slots.getDecisionModelName(), "decision");
        return map;
    }

    private void addSlot(Map<String, List<String>> map, @Nullable String modelName, String slotKey) {
        if (modelName == null || modelName.isBlank()) {
            return;
        }
        map.computeIfAbsent(modelName, ignored -> new ArrayList<>()).add(slotKey);
    }

    private String formatFeatures(@Nullable List<ModelFeature> features) {
        if (features == null || features.isEmpty()) {
            return "";
        }
        return features.stream()
                .distinct()
                .sorted(Comparator.comparing(ModelFeature::ordinal))
                .map(ModelFeature::getValue)
                .collect(Collectors.joining(","));
    }

    private String summarizeLanguageCapability(@Nullable LanguageCapability cap) {
        if (cap == null) {
            return "未知";
        }
        var parts = new ArrayList<String>();
        if (cap.getImageInput() != null) {
            parts.add("图片输入: " + (cap.getImageInput() ? "支持" : "不支持"));
        }
        if (cap.getFileInput() != null) {
            parts.add("文件输入: " + (cap.getFileInput() ? "支持" : "不支持"));
        }
        if (cap.getInputMediaTypes() != null && !cap.getInputMediaTypes().isEmpty()) {
            parts.add("媒体类型: " + String.join(", ", cap.getInputMediaTypes()));
        }
        return parts.isEmpty() ? "未知" : String.join(" · ", parts);
    }

    private String summarizeImageCapability(@Nullable ImageGenerationCapability cap) {
        if (cap == null) {
            return "未知";
        }
        var parts = new ArrayList<String>();
        if (cap.getTextToImage() != null) {
            parts.add("文生图: " + (cap.getTextToImage() ? "支持" : "不支持"));
        }
        if (cap.getImageToImage() != null) {
            parts.add("图生图: " + (cap.getImageToImage() ? "支持" : "不支持"));
        }
        if (cap.getMaskInput() != null) {
            parts.add("蒙版编辑: " + (cap.getMaskInput() ? "支持" : "不支持"));
        }
        if (cap.getOutputMediaTypes() != null && !cap.getOutputMediaTypes().isEmpty()) {
            parts.add("输出格式: " + String.join(", ", cap.getOutputMediaTypes()));
        }
        return parts.isEmpty() ? "未知" : String.join(" · ", parts);
    }

    private String summarizeCatalogParameters(@Nullable ModelParameterProfile profile) {
        if (profile == null) {
            return "无目录参数";
        }
        var c = profile.getConstraints();
        if (c == null) {
            return "已匹配目录映射";
        }
        var parts = new ArrayList<String>();
        if (c.getContextTokens() != null) {
            parts.add("上下文: " + c.getContextTokens());
        }
        if (c.getOutputTokens() != null) {
            parts.add("最大输出: " + c.getOutputTokens());
        }
        if (c.getToolCalling() != null) {
            parts.add("工具调用: " + (c.getToolCalling() ? "支持" : "不支持"));
        }
        if (c.getStructuredOutput() != null) {
            parts.add("结构化输出: " + (c.getStructuredOutput() ? "支持" : "不支持"));
        }
        if (c.getReasoning() != null && c.getReasoning().getSupported() != null) {
            parts.add("推理: " + (c.getReasoning().getSupported() ? "支持" : "不支持"));
        }
        return parts.isEmpty() ? "已匹配目录参数" : String.join(" · ", parts);
    }
}
