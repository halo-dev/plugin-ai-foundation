package run.halo.aifoundation.endpoint;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import run.halo.aifoundation.capability.CapabilitySource;
import run.halo.aifoundation.capability.LanguageCapability;
import run.halo.aifoundation.capability.ModelCapabilities;
import run.halo.aifoundation.capability.ModelCapabilitySources;
import run.halo.aifoundation.extension.AiModel;
import run.halo.aifoundation.extension.AiProvider;
import run.halo.aifoundation.extension.ModelParameterConstraints;
import run.halo.aifoundation.extension.ModelParameterProfile;
import run.halo.aifoundation.provider.AiProviderType;
import run.halo.aifoundation.provider.support.AdapterType;
import run.halo.aifoundation.provider.support.DiscoveredModel;
import run.halo.aifoundation.provider.support.DiscoveryConfidence;
import run.halo.aifoundation.provider.support.DiscoverySource;
import run.halo.aifoundation.provider.support.ModelFeature;
import run.halo.aifoundation.provider.support.ModelType;
import run.halo.aifoundation.setting.DefaultModelSlots;
import run.halo.app.extension.Metadata;

class ModelDiscoverySyncPlannerTest {

    private final ModelSyncMerger merger = new ModelSyncMerger();
    private final ModelDiscoverySyncPlanner planner = new ModelDiscoverySyncPlanner(merger);

    private AiProvider provider;
    private AiProviderType providerType;

    @BeforeEach
    void setUp() {
        provider = new AiProvider();
        var metadata = new Metadata();
        metadata.setName("sf-prod");
        provider.setMetadata(metadata);
        var spec = new AiProvider.AiProviderSpec();
        spec.setProviderType("siliconflow");
        spec.setDisplayName("SiliconFlow");
        provider.setSpec(spec);

        providerType = mock(AiProviderType.class);
        when(providerType.getProviderType()).thenReturn("siliconflow");
        when(providerType.getSupportedFeatures(any()))
                .thenReturn(List.of(
                        ModelFeature.STREAMING,
                        ModelFeature.VISION,
                        ModelFeature.AUDIO_INPUT,
                        ModelFeature.TOOL_CALL,
                        ModelFeature.STRUCTURED_OUTPUT,
                        ModelFeature.REASONING));
        when(providerType.recommendAdapterType(any(DiscoveredModel.class)))
                .thenReturn(Optional.of(AdapterType.OPENAI_CHAT));
    }

    @Test
    void plansNewChangedDisabledUpToDateAndMissingModels() {
        var discoveredNew = new DiscoveredModel(
                "deepseek-r1",
                "DeepSeek R1",
                ModelType.LANGUAGE,
                Set.of(ModelFeature.STREAMING, ModelFeature.REASONING),
                AdapterType.OPENAI_CHAT,
                DiscoverySource.REMOTE,
                DiscoveryConfidence.HIGH);

        var discoveredChanged = DiscoveredModel.builder()
                .modelId("qwen-72b")
                .displayName("Qwen 72B Official")
                .modelType(ModelType.LANGUAGE)
                .features(Set.of(ModelFeature.STREAMING, ModelFeature.TOOL_CALL, ModelFeature.VISION))
                .adapterType(AdapterType.OPENAI_CHAT)
                .source(DiscoverySource.REMOTE)
                .confidence(DiscoveryConfidence.HIGH)
                .capabilities(ModelCapabilities.builder()
                        .language(LanguageCapability.builder()
                                .imageInput(true)
                                .fileInput(false)
                                .build())
                        .sources(ModelCapabilitySources.builder()
                                .language(CapabilitySource.REMOTE)
                                .imageGeneration(CapabilitySource.UNKNOWN)
                                .build())
                        .build())
                .capabilitySources(ModelCapabilitySources.builder()
                        .language(CapabilitySource.REMOTE)
                        .imageGeneration(CapabilitySource.UNKNOWN)
                        .build())
                .catalogParameters(profile("qwen-72b", 8192L))
                .build();

        var discoveredUpToDate = new DiscoveredModel(
                "qwen-7b",
                "Qwen 7B",
                ModelType.LANGUAGE,
                Set.of(ModelFeature.STREAMING),
                AdapterType.OPENAI_CHAT,
                DiscoverySource.REMOTE,
                DiscoveryConfidence.HIGH);

        var discoveredDisabled = new DiscoveredModel(
                "bge-m3",
                "BGE M3",
                ModelType.EMBEDDING,
                Set.of(),
                AdapterType.OPENAI_EMBEDDING,
                DiscoverySource.REMOTE,
                DiscoveryConfidence.HIGH);

        // Local models
        var localChanged = localModel("m-qwen-72b", "qwen-72b", "My Qwen 72B", true, ModelType.LANGUAGE);
        localChanged.getSpec().setFeatures(List.of(ModelFeature.STREAMING));
        localChanged
                .getSpec()
                .setCapabilitySources(ModelCapabilitySources.builder()
                        .language(CapabilitySource.MANUAL)
                        .imageGeneration(CapabilitySource.UNKNOWN)
                        .build());
        localChanged
                .getSpec()
                .setCapabilities(ModelCapabilities.language(LanguageCapability.builder()
                        .imageInput(false)
                        .fileInput(false)
                        .build()));

        var localUpToDate = localModel("m-qwen-7b", "qwen-7b", "Qwen 7B", true, ModelType.LANGUAGE);
        localUpToDate.getSpec().setFeatures(List.of(ModelFeature.STREAMING));

        var localDisabled = localModel("m-bge-m3", "bge-m3", "BGE M3", false, ModelType.EMBEDDING);
        localDisabled.getSpec().setAdapterType(AdapterType.OPENAI_EMBEDDING);

        var localMissingRemote = localModel("m-old-v2", "deepseek-v2", "DeepSeek V2", true, ModelType.LANGUAGE);
        localMissingRemote.getSpec().setDiscoverySource(DiscoverySource.REMOTE);

        var localMissingManual = localModel("m-custom-ft", "ft:custom", "Custom FT", true, ModelType.LANGUAGE);
        localMissingManual.getSpec().setDiscoverySource(DiscoverySource.MANUAL);

        var slots = new DefaultModelSlots();
        slots.setLanguageModelName("m-old-v2");

        var response = planner.plan(
                provider,
                providerType,
                List.of(discoveredNew, discoveredChanged, discoveredUpToDate, discoveredDisabled),
                List.of(localChanged, localUpToDate, localDisabled, localMissingRemote, localMissingManual),
                slots,
                null);

        assertThat(response.summary()).isEqualTo(new ModelDiscoverySyncSummary(4, 1, 1, 1, 1, 2));

        var newItem = response.models().get(0);
        assertThat(newItem.syncStatus()).isEqualTo(ModelSyncStatus.NEW);
        assertThat(newItem.recommendedAction()).isEqualTo(ModelSyncAction.CREATE);
        assertThat(newItem.localModel()).isNull();

        var changedItem = response.models().get(1);
        assertThat(changedItem.syncStatus()).isEqualTo(ModelSyncStatus.CHANGED);
        assertThat(changedItem.recommendedAction()).isEqualTo(ModelSyncAction.UPDATE);
        assertThat(changedItem.localModel().manualCapabilityDomains()).containsExactly("language");
        assertThat(changedItem.changes())
                .extracting(
                        ModelSyncFieldChange::field,
                        ModelSyncFieldChange::protectedByManualOverride,
                        ModelSyncFieldChange::impact)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple(
                                "displayName", true, ModelSyncChangeImpact.OVERWRITE_MANUAL),
                        org.assertj.core.groups.Tuple.tuple("features", false, ModelSyncChangeImpact.SAFE),
                        org.assertj.core.groups.Tuple.tuple(
                                "capabilities.language", true, ModelSyncChangeImpact.OVERWRITE_MANUAL),
                        org.assertj.core.groups.Tuple.tuple("catalogParameters", false, ModelSyncChangeImpact.SAFE));

        var upToDateItem = response.models().get(2);
        assertThat(upToDateItem.syncStatus()).isEqualTo(ModelSyncStatus.UP_TO_DATE);
        assertThat(upToDateItem.recommendedAction()).isEqualTo(ModelSyncAction.NONE);
        assertThat(upToDateItem.changes()).isEmpty();

        var disabledItem = response.models().get(3);
        assertThat(disabledItem.localModel().enabled()).isFalse();
        assertThat(disabledItem.recommendedAction()).isEqualTo(ModelSyncAction.ENABLE);

        assertThat(response.missingModels()).hasSize(2);
        assertThat(response.missingModels().get(0).name()).isEqualTo("m-old-v2");
        assertThat(response.missingModels().get(0).likelyManual()).isFalse();
        assertThat(response.missingModels().get(0).referencedDefaultSlots()).containsExactly("language");

        assertThat(response.missingModels().get(1).name()).isEqualTo("m-custom-ft");
        assertThat(response.missingModels().get(1).likelyManual()).isTrue();
        assertThat(response.missingModels().get(1).referencedDefaultSlots()).isEmpty();
    }

    @Test
    void doesNotReportFalseDiffWhenLocalSetsReasoningHistoryOnly() {
        var discovered = DiscoveredModel.builder()
                .modelId("r1")
                .displayName("R1")
                .modelType(ModelType.LANGUAGE)
                .features(Set.of(ModelFeature.STREAMING))
                .adapterType(AdapterType.OPENAI_CHAT)
                .source(DiscoverySource.REMOTE)
                .confidence(DiscoveryConfidence.HIGH)
                .capabilities(ModelCapabilities.builder()
                        .language(LanguageCapability.builder().imageInput(false).build())
                        .build())
                .build();

        var local = localModel("m-r1", "r1", "R1", true, ModelType.LANGUAGE);
        local.getSpec().setFeatures(List.of(ModelFeature.STREAMING));
        local.getSpec()
                .setCapabilities(ModelCapabilities.builder()
                        .language(LanguageCapability.builder()
                                .imageInput(false)
                                .reasoningHistory(true)
                                .build())
                        .build());

        var response = planner.plan(provider, providerType, List.of(discovered), List.of(local), null, null);

        assertThat(response.models().get(0).syncStatus()).isEqualTo(ModelSyncStatus.UP_TO_DATE);
        assertThat(response.models().get(0).changes()).isEmpty();
    }

    @Test
    void doesNotEmitStructureDependentSafeDiffsWhenAdapterDiffers() {
        var discovered = DiscoveredModel.builder()
                .modelId("gpt-4o")
                .displayName("gpt-4o")
                .modelType(ModelType.LANGUAGE)
                .features(Set.of(ModelFeature.STREAMING, ModelFeature.VISION, ModelFeature.TOOL_CALL))
                .adapterType(AdapterType.OPENAI_RESPONSES)
                .source(DiscoverySource.REMOTE)
                .confidence(DiscoveryConfidence.HIGH)
                .capabilities(ModelCapabilities.builder()
                        .language(LanguageCapability.builder()
                                .imageInput(true)
                                .fileInput(true)
                                .inputMediaTypes(List.of("image/png", "application/pdf"))
                                .build())
                        .build())
                .build();

        var local = localModel("m-gpt-4o", "gpt-4o", "gpt-4o", true, ModelType.LANGUAGE);
        local.getSpec().setAdapterType(AdapterType.OPENAI_CHAT);
        local.getSpec().setFeatures(List.of(ModelFeature.STREAMING));

        var response = planner.plan(provider, providerType, List.of(discovered), List.of(local), null, null);

        assertThat(response.models().get(0).changes())
                .extracting(ModelSyncFieldChange::field, ModelSyncFieldChange::impact)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("adapterType", ModelSyncChangeImpact.BREAKING));
    }

    @Test
    void marksLocallyDisabledStreamingAsProtectedManualOverride() {
        var discovered = DiscoveredModel.builder()
                .modelId("gpt-4o")
                .displayName("gpt-4o")
                .modelType(ModelType.LANGUAGE)
                .features(Set.of(ModelFeature.STREAMING, ModelFeature.TOOL_CALL))
                .adapterType(AdapterType.OPENAI_CHAT)
                .source(DiscoverySource.REMOTE)
                .confidence(DiscoveryConfidence.HIGH)
                .build();

        var local = localModel("m-gpt-4o", "gpt-4o", "gpt-4o", true, ModelType.LANGUAGE);
        local.getSpec().setFeatures(List.of(ModelFeature.TOOL_CALL));

        var response = planner.plan(provider, providerType, List.of(discovered), List.of(local), null, null);

        assertThat(response.models().get(0).changes())
                .extracting(
                        ModelSyncFieldChange::field,
                        ModelSyncFieldChange::localValue,
                        ModelSyncFieldChange::discoveredValue,
                        ModelSyncFieldChange::protectedByManualOverride,
                        ModelSyncFieldChange::impact)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(
                        "streaming", "false", "true", true, ModelSyncChangeImpact.OVERWRITE_MANUAL));
    }

    private AiModel localModel(String name, String modelId, String displayName, boolean enabled, ModelType type) {
        var m = new AiModel();
        var meta = new Metadata();
        meta.setName(name);
        m.setMetadata(meta);
        var spec = new AiModel.AiModelSpec();
        spec.setProviderName("sf-prod");
        spec.setModelId(modelId);
        spec.setDisplayName(displayName);
        spec.setEnabled(enabled);
        spec.setModelType(type);
        spec.setAdapterType(AdapterType.OPENAI_CHAT);
        spec.setDiscoverySource(DiscoverySource.REMOTE);
        m.setSpec(spec);
        return m;
    }

    private ModelParameterProfile profile(String modelId, long maxOutput) {
        var p = new ModelParameterProfile();
        p.setProviderType("siliconflow");
        p.setModelId(modelId);
        p.setAdapterType(AdapterType.OPENAI_CHAT);
        var c = new ModelParameterConstraints();
        c.setOutputTokens(maxOutput);
        p.setConstraints(c);
        return p;
    }
}
