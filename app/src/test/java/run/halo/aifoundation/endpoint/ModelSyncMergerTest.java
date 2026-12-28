package run.halo.aifoundation.endpoint;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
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
import run.halo.aifoundation.extension.ModelParameterMappings;
import run.halo.aifoundation.provider.AiProviderType;
import run.halo.aifoundation.provider.support.AdapterType;
import run.halo.aifoundation.provider.support.DiscoveredModel;
import run.halo.aifoundation.provider.support.DiscoveryConfidence;
import run.halo.aifoundation.provider.support.DiscoverySource;
import run.halo.aifoundation.provider.support.ModelFeature;
import run.halo.aifoundation.provider.support.ModelType;
import run.halo.app.extension.Metadata;

class ModelSyncMergerTest {

    private final ModelSyncMerger merger = new ModelSyncMerger();
    private AiProvider provider;
    private AiProviderType providerType;

    @BeforeEach
    void setUp() {
        provider = new AiProvider();
        var meta = new Metadata();
        meta.setName("openai-prod");
        provider.setMetadata(meta);
        var spec = new AiProvider.AiProviderSpec();
        spec.setProviderType("openai");
        spec.setDisplayName("OpenAI");
        provider.setSpec(spec);

        providerType = mock(AiProviderType.class);
        when(providerType.getProviderType()).thenReturn("openai");
        when(providerType.getSupportedFeatures(any()))
                .thenReturn(List.of(
                        ModelFeature.STREAMING,
                        ModelFeature.VISION,
                        ModelFeature.AUDIO_INPUT,
                        ModelFeature.TOOL_CALL,
                        ModelFeature.STRUCTURED_OUTPUT,
                        ModelFeature.REASONING));
        when(providerType.recommendAdapterType(any(ModelType.class))).thenReturn(Optional.of(AdapterType.OPENAI_CHAT));
        when(providerType.recommendAdapterType(any(DiscoveredModel.class)))
                .thenReturn(Optional.of(AdapterType.OPENAI_CHAT));
    }

    @Test
    void mergePreservesAdminOwnedFieldsAndManualCapabilitiesByDefault() {
        var existing = new AiModel();
        var meta = new Metadata();
        meta.setName("openai-prod-gpt-4o-1234");
        existing.setMetadata(meta);

        var mappings = new ModelParameterMappings();
        var constraints = new ModelParameterConstraints();
        constraints.setToolCalling(false);

        var spec = new AiModel.AiModelSpec();
        spec.setProviderName("openai-prod");
        spec.setModelId("gpt-4o");
        spec.setDisplayName("Admin Custom Name");
        spec.setEnabled(false);
        spec.setModelType(ModelType.LANGUAGE);
        spec.setAdapterType(AdapterType.OPENAI_CHAT);
        spec.setFeatures(List.of(ModelFeature.STREAMING));
        spec.setDiscoverySource(DiscoverySource.REMOTE);
        spec.setCapabilitySources(ModelCapabilitySources.builder()
                .language(CapabilitySource.MANUAL)
                .imageGeneration(CapabilitySource.UNKNOWN)
                .build());
        spec.setCapabilities(ModelCapabilities.language(LanguageCapability.builder()
                .imageInput(false)
                .reasoningHistory(true)
                .build()));
        spec.setParameterMappings(mappings);
        spec.setParameterConstraints(constraints);
        spec.setNativeOptions(Map.of("service_tier", "default"));
        existing.setSpec(spec);

        var discovered = DiscoveredModel.builder()
                .modelId("gpt-4o")
                .displayName("GPT-4o Official")
                .modelType(ModelType.LANGUAGE)
                .features(Set.of(
                        ModelFeature.STREAMING,
                        ModelFeature.VISION,
                        ModelFeature.TOOL_CALL,
                        ModelFeature.STRUCTURED_OUTPUT))
                .adapterType(AdapterType.OPENAI_RESPONSES)
                .source(DiscoverySource.REMOTE)
                .confidence(DiscoveryConfidence.HIGH)
                .capabilities(ModelCapabilities.builder()
                        .language(LanguageCapability.builder()
                                .imageInput(true)
                                .fileInput(true)
                                .build())
                        .build())
                .capabilitySources(ModelCapabilitySources.builder()
                        .language(CapabilitySource.REMOTE)
                        .imageGeneration(CapabilitySource.UNKNOWN)
                        .build())
                .build();

        var result = merger.mergeExistingModel(
                existing,
                discovered,
                provider,
                providerType,
                new ProviderModelsSyncRequest.ModelSyncUpdateItem(
                        "openai-prod-gpt-4o-1234", "gpt-4o", false, false, false));

        assertThat(result.changed()).isTrue();
        var merged = result.merged().getSpec();
        // Admin-owned fields untouched
        assertThat(merged.isEnabled()).isFalse();
        assertThat(merged.getDisplayName()).isEqualTo("Admin Custom Name");
        assertThat(merged.getAdapterType()).isEqualTo(AdapterType.OPENAI_CHAT);
        assertThat(merged.getParameterMappings()).isSameAs(mappings);
        assertThat(merged.getParameterConstraints()).isSameAs(constraints);
        assertThat(merged.getNativeOptions()).containsEntry("service_tier", "default");
        // Manual language capability protected -> imageInput stays false, VISION stays absent
        assertThat(merged.getCapabilities().getLanguage().getImageInput()).isFalse();
        assertThat(merged.getCapabilities().getLanguage().getReasoningHistory()).isTrue();
        assertThat(merged.getCapabilitySources().getLanguage()).isEqualTo(CapabilitySource.MANUAL);
        // toolCalling=false constraint keeps TOOL_CALL off, while STRUCTURED_OUTPUT is safely added
        assertThat(merged.getFeatures())
                .containsExactlyInAnyOrder(ModelFeature.STREAMING, ModelFeature.STRUCTURED_OUTPUT);
    }

    @Test
    void mergeOverwritesManualFieldsOnlyWhenExplicitlyRequested() {
        var existing = new AiModel();
        var meta = new Metadata();
        meta.setName("m1");
        existing.setMetadata(meta);
        var spec = new AiModel.AiModelSpec();
        spec.setProviderName("openai-prod");
        spec.setModelId("gpt-4o");
        spec.setDisplayName("Old Custom Name");
        spec.setEnabled(true);
        spec.setModelType(ModelType.LANGUAGE);
        spec.setAdapterType(AdapterType.OPENAI_CHAT);
        spec.setFeatures(List.of(ModelFeature.STREAMING));
        spec.setCapabilitySources(ModelCapabilitySources.builder()
                .language(CapabilitySource.MANUAL)
                .imageGeneration(CapabilitySource.UNKNOWN)
                .build());
        spec.setCapabilities(ModelCapabilities.language(LanguageCapability.builder()
                .imageInput(false)
                .reasoningHistory(true)
                .build()));
        existing.setSpec(spec);

        var discovered = DiscoveredModel.builder()
                .modelId("gpt-4o")
                .displayName("GPT-4o Official")
                .modelType(ModelType.LANGUAGE)
                .features(Set.of(ModelFeature.STREAMING, ModelFeature.VISION))
                .adapterType(AdapterType.OPENAI_RESPONSES)
                .source(DiscoverySource.REMOTE)
                .confidence(DiscoveryConfidence.HIGH)
                .capabilities(ModelCapabilities.builder()
                        .language(LanguageCapability.builder().imageInput(true).build())
                        .build())
                .capabilitySources(ModelCapabilitySources.builder()
                        .language(CapabilitySource.REMOTE)
                        .imageGeneration(CapabilitySource.UNKNOWN)
                        .build())
                .build();

        var result = merger.mergeExistingModel(
                existing,
                discovered,
                provider,
                providerType,
                new ProviderModelsSyncRequest.ModelSyncUpdateItem("m1", "gpt-4o", true, true, true));

        assertThat(result.changed()).isTrue();
        var merged = result.merged().getSpec();
        assertThat(merged.getDisplayName()).isEqualTo("GPT-4o Official");
        assertThat(merged.getAdapterType()).isEqualTo(AdapterType.OPENAI_RESPONSES);
        assertThat(merged.getCapabilities().getLanguage().getImageInput()).isTrue();
        assertThat(merged.getCapabilities().getLanguage().getReasoningHistory()).isTrue();
        assertThat(merged.getCapabilitySources().getLanguage()).isEqualTo(CapabilitySource.REMOTE);
        assertThat(merged.getFeatures()).containsExactlyInAnyOrder(ModelFeature.STREAMING, ModelFeature.VISION);
    }

    @Test
    void buildNewModelPersistsManualFeatureOverrideInConstraints() {
        var discovered = new DiscoveredModel(
                "gpt-4o",
                "GPT-4o",
                ModelType.LANGUAGE,
                Set.of(ModelFeature.STREAMING, ModelFeature.TOOL_CALL),
                AdapterType.OPENAI_CHAT,
                DiscoverySource.REMOTE,
                DiscoveryConfidence.HIGH);

        var created = merger.buildNewModel(
                provider,
                providerType,
                new ProviderModelsSyncRequest.ModelSyncCreateItem(
                        "gpt-4o",
                        null,
                        ModelType.LANGUAGE,
                        AdapterType.OPENAI_CHAT,
                        List.of(ModelFeature.STREAMING),
                        null),
                discovered);

        assertThat(created.getSpec().getFeatures()).containsExactly(ModelFeature.STREAMING);
        assertThat(created.getSpec().getParameterConstraints()).isNotNull();
        assertThat(created.getSpec().getParameterConstraints().getToolCalling()).isFalse();
    }
}
