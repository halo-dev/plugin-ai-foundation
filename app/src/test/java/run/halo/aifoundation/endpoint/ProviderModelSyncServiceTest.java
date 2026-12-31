package run.halo.aifoundation.endpoint;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import run.halo.aifoundation.catalog.ModelCatalogEnricher;
import run.halo.aifoundation.catalog.ModelsDevCatalogService;
import run.halo.aifoundation.extension.AiModel;
import run.halo.aifoundation.extension.AiProvider;
import run.halo.aifoundation.provider.AiProviderType;
import run.halo.aifoundation.provider.support.AdapterType;
import run.halo.aifoundation.provider.support.DiscoveredModel;
import run.halo.aifoundation.provider.support.DiscoveryConfidence;
import run.halo.aifoundation.provider.support.DiscoverySource;
import run.halo.aifoundation.provider.support.ModelFeature;
import run.halo.aifoundation.provider.support.ModelType;
import run.halo.aifoundation.provider.support.SecretResolver;
import run.halo.aifoundation.setting.DefaultModelSlotStore;
import run.halo.aifoundation.setting.DefaultModelSlots;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.ReactiveExtensionClient;

class ProviderModelSyncServiceTest {

    private final ReactiveExtensionClient client = mock(ReactiveExtensionClient.class);
    private final SecretResolver secretResolver = mock(SecretResolver.class);
    private final ModelsDevCatalogService catalogService = mock(ModelsDevCatalogService.class);
    private final DefaultModelSlotStore slotStore = mock(DefaultModelSlotStore.class);
    private final AiModelWriteService writeService = mock(AiModelWriteService.class);
    private final ModelSyncMerger merger = new ModelSyncMerger();
    private final ModelDiscoverySyncPlanner planner = new ModelDiscoverySyncPlanner(merger);
    private ProviderModelSyncService syncService;

    private AiProvider provider;
    private AiProviderType providerType;

    @BeforeEach
    void setUp() {
        syncService = new ProviderModelSyncService(
                client,
                secretResolver,
                new ModelCatalogEnricher(catalogService),
                catalogService,
                slotStore,
                planner,
                merger,
                writeService);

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
                .thenReturn(List.of(ModelFeature.STREAMING, ModelFeature.TOOL_CALL, ModelFeature.REASONING));
        when(providerType.recommendAdapterType(any(ModelType.class))).thenReturn(Optional.of(AdapterType.OPENAI_CHAT));
        when(providerType.recommendAdapterType(any(DiscoveredModel.class)))
                .thenReturn(Optional.of(AdapterType.OPENAI_CHAT));
        when(slotStore.get()).thenReturn(Mono.just(new DefaultModelSlots()));
    }

    @Test
    void syncSkipsCreateWhenModelNotReturnedByRemoteDiscovery() {
        when(secretResolver.resolveApiKey(any())).thenReturn(Mono.just("sk-test"));
        when(providerType.discoverModels(provider, "sk-test"))
                .thenReturn(Mono.just(List.of(new DiscoveredModel(
                        "gpt-4o",
                        "GPT-4o",
                        ModelType.LANGUAGE,
                        Set.of(ModelFeature.STREAMING),
                        AdapterType.OPENAI_CHAT,
                        DiscoverySource.REMOTE,
                        DiscoveryConfidence.HIGH))));
        when(writeService.create(any(AiModel.class))).thenAnswer(inv -> {
            AiModel saved = inv.getArgument(0);
            saved.getMetadata().setName("saved-" + saved.getSpec().getModelId());
            return Mono.just(saved);
        });

        var request = new ProviderModelsSyncRequest(
                List.of(
                        new ProviderModelsSyncRequest.ModelSyncCreateItem(
                                "gpt-4o", null, ModelType.LANGUAGE, AdapterType.OPENAI_CHAT, List.of(), null),
                        new ProviderModelsSyncRequest.ModelSyncCreateItem(
                                "not-from-remote", null, ModelType.LANGUAGE, AdapterType.OPENAI_CHAT, List.of(), null)),
                List.of(),
                List.of(),
                List.of(),
                List.of());

        StepVerifier.create(syncService.syncModels(provider, providerType, request))
                .assertNext(response -> {
                    assertThat(response.created()).containsExactly("saved-gpt-4o");
                    assertThat(response.failed()).isEmpty();
                    assertThat(response.skipped()).hasSize(1);
                    assertThat(response.skipped().get(0).modelId()).isEqualTo("not-from-remote");
                    assertThat(response.skipped().get(0).action()).isEqualTo("create");
                    assertThat(response.skipped().get(0).reason())
                            .isEqualTo("Model was not returned by remote discovery");
                })
                .verifyComplete();

        var captor = org.mockito.ArgumentCaptor.forClass(AiModel.class);
        verify(writeService, times(1)).create(captor.capture());
        assertThat(captor.getValue().getSpec().getModelId()).isEqualTo("gpt-4o");
    }

    @Test
    void syncSkipsRemoteDiscoveryWhenOnlyEnablingDisablingOrDeleting() {
        var m1 = model("m1", "openai-prod", "gpt-4", false);
        var m2 = model("m2", "openai-prod", "gpt-3.5", true);
        var mOther = model("m3", "other-provider", "gpt-3.5", true);

        when(client.fetch(AiModel.class, "m1")).thenReturn(Mono.just(m1));
        when(client.fetch(AiModel.class, "m2")).thenReturn(Mono.just(m2));
        when(client.fetch(AiModel.class, "m3")).thenReturn(Mono.just(mOther));
        when(writeService.setEnabled("m1", true)).thenReturn(Mono.just(m1));
        when(writeService.delete("m2")).thenReturn(Mono.empty());

        var request = new ProviderModelsSyncRequest(List.of(), List.of(), List.of("m1"), List.of("m3"), List.of("m2"));

        StepVerifier.create(syncService.syncModels(provider, providerType, request))
                .assertNext(response -> {
                    assertThat(response.enabled()).containsExactly("m1");
                    assertThat(response.deleted()).containsExactly("m2");
                    assertThat(response.disabled()).isEmpty();
                    assertThat(response.failed()).hasSize(1);
                    assertThat(response.failed().get(0).name()).isEqualTo("m3");
                    assertThat(response.failed().get(0).action()).isEqualTo("disable");
                })
                .verifyComplete();

        verify(providerType, never()).discoverModels(any(), any());
    }

    @Test
    void syncHandlesDuplicateCreateAsSkippedAndUpdatesExisting() {
        when(secretResolver.resolveApiKey(any())).thenReturn(Mono.just("sk-test"));
        when(providerType.discoverModels(provider, "sk-test"))
                .thenReturn(Mono.just(List.of(
                        new DiscoveredModel(
                                "gpt-4o",
                                "GPT-4o",
                                ModelType.LANGUAGE,
                                Set.of(ModelFeature.STREAMING, ModelFeature.TOOL_CALL),
                                AdapterType.OPENAI_CHAT,
                                DiscoverySource.REMOTE,
                                DiscoveryConfidence.HIGH),
                        new DiscoveredModel(
                                "gpt-4-dup",
                                "GPT-4 Dup",
                                ModelType.LANGUAGE,
                                Set.of(ModelFeature.STREAMING),
                                AdapterType.OPENAI_CHAT,
                                DiscoverySource.REMOTE,
                                DiscoveryConfidence.HIGH))));

        var existing = model("m-gpt-4o", "openai-prod", "gpt-4o", true);
        existing.getSpec().setFeatures(List.of(ModelFeature.STREAMING));

        when(writeService.create(any(AiModel.class)))
                .thenReturn(Mono.error(new ResponseStatusException(HttpStatus.CONFLICT, "already exists")));
        when(client.fetch(AiModel.class, "m-gpt-4o")).thenReturn(Mono.just(existing));
        when(writeService.update(eq("m-gpt-4o"), any(AiModel.class))).thenAnswer(inv -> Mono.just(inv.getArgument(1)));

        var request = new ProviderModelsSyncRequest(
                List.of(new ProviderModelsSyncRequest.ModelSyncCreateItem(
                        "gpt-4-dup", null, ModelType.LANGUAGE, AdapterType.OPENAI_CHAT, List.of(), null)),
                List.of(new ProviderModelsSyncRequest.ModelSyncUpdateItem("m-gpt-4o", "gpt-4o", false, false, false)),
                List.of(),
                List.of(),
                List.of());

        StepVerifier.create(syncService.syncModels(provider, providerType, request))
                .assertNext(response -> {
                    assertThat(response.created()).isEmpty();
                    assertThat(response.updated()).containsExactly("m-gpt-4o");
                    assertThat(response.skipped()).hasSize(1);
                    assertThat(response.skipped().get(0).modelId()).isEqualTo("gpt-4-dup");
                    assertThat(response.failed()).isEmpty();
                })
                .verifyComplete();
    }

    @Test
    void syncRejectsUpdateWhenLocalModelIdDoesNotMatchRequestedModelId() {
        when(secretResolver.resolveApiKey(any())).thenReturn(Mono.just("sk-test"));
        when(providerType.discoverModels(provider, "sk-test"))
                .thenReturn(Mono.just(List.of(new DiscoveredModel(
                        "gpt-4o",
                        "GPT-4o",
                        ModelType.LANGUAGE,
                        Set.of(ModelFeature.STREAMING),
                        AdapterType.OPENAI_CHAT,
                        DiscoverySource.REMOTE,
                        DiscoveryConfidence.HIGH))));

        var existingOther = model("m-gpt-4-1", "openai-prod", "gpt-4.1", true);
        when(client.fetch(AiModel.class, "m-gpt-4-1")).thenReturn(Mono.just(existingOther));

        var request = new ProviderModelsSyncRequest(
                List.of(),
                List.of(new ProviderModelsSyncRequest.ModelSyncUpdateItem("m-gpt-4-1", "gpt-4o", true, false, false)),
                List.of(),
                List.of(),
                List.of());

        StepVerifier.create(syncService.syncModels(provider, providerType, request))
                .assertNext(response -> {
                    assertThat(response.updated()).isEmpty();
                    assertThat(response.failed()).hasSize(1);
                    assertThat(response.failed().get(0).name()).isEqualTo("m-gpt-4-1");
                    assertThat(response.failed().get(0).message()).contains("does not match requested modelId");
                })
                .verifyComplete();

        verify(writeService, never()).update(any(), any());
    }

    private AiModel model(String name, String providerName, String modelId, boolean enabled) {
        var m = new AiModel();
        var meta = new Metadata();
        meta.setName(name);
        m.setMetadata(meta);
        var spec = new AiModel.AiModelSpec();
        spec.setProviderName(providerName);
        spec.setModelId(modelId);
        spec.setDisplayName(modelId);
        spec.setEnabled(enabled);
        spec.setModelType(ModelType.LANGUAGE);
        spec.setAdapterType(AdapterType.OPENAI_CHAT);
        m.setSpec(spec);
        return m;
    }
}
