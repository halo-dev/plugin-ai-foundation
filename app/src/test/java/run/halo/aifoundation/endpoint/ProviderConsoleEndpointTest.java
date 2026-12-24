package run.halo.aifoundation.endpoint;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.aifoundation.catalog.ModelCatalogEnricher;
import run.halo.aifoundation.catalog.ModelCatalogStatus;
import run.halo.aifoundation.catalog.ModelsDevCatalogService;
import run.halo.aifoundation.extension.AiModel;
import run.halo.aifoundation.extension.AiProvider;
import run.halo.aifoundation.extension.ModelParameterMappings;
import run.halo.aifoundation.provider.AiProviderType;
import run.halo.aifoundation.provider.mapping.ParameterMappingTemplateRegistry;
import run.halo.aifoundation.provider.mapping.ParameterMappingValidator;
import run.halo.aifoundation.provider.support.AdapterType;
import run.halo.aifoundation.provider.support.DiscoveredModel;
import run.halo.aifoundation.provider.support.DiscoveryConfidence;
import run.halo.aifoundation.provider.support.DiscoverySource;
import run.halo.aifoundation.provider.support.ModelFeature;
import run.halo.aifoundation.provider.support.ModelType;
import run.halo.aifoundation.provider.support.ProviderClientCache;
import run.halo.aifoundation.provider.support.SecretResolver;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.ReactiveExtensionClient;

class ProviderConsoleEndpointTest {

    private final ReactiveExtensionClient client = mock(ReactiveExtensionClient.class);
    private final ProviderClientCache providerClientCache = mock(ProviderClientCache.class);
    private final SecretResolver secretResolver = mock(SecretResolver.class);
    private final ModelsDevCatalogService catalogService = mock(ModelsDevCatalogService.class);
    private AiProviderType openAiType;

    private WebTestClient webTestClient;

    @BeforeEach
    void setUp() {
        // Simulate "openai" as a known provider type
        openAiType = mock(AiProviderType.class);
        when(openAiType.getProviderType()).thenReturn("openai");
        when(openAiType.requiresBaseUrl()).thenReturn(false);
        when(openAiType.getSupportedAdapterTypes())
                .thenReturn(List.of(
                        AdapterType.OPENAI_CHAT,
                        AdapterType.OPENAI_EMBEDDING,
                        AdapterType.RERANK,
                        AdapterType.OPENAI_IMAGE));
        when(providerClientCache.getProviderTypeMap()).thenReturn(Map.of("openai", openAiType));
        when(providerClientCache.getProviderType("openai")).thenReturn(openAiType);

        var parameterMappingValidator = new ParameterMappingValidator(new ParameterMappingTemplateRegistry());
        var endpoint = new ProviderConsoleEndpoint(
                client,
                providerClientCache,
                secretResolver,
                parameterMappingValidator,
                new ModelCatalogEnricher(catalogService),
                catalogService,
                new ProviderModelSyncAnalyzer(),
                new ProviderModelSyncService(
                        client,
                        new ModelConsoleModelValidator(
                                client,
                                providerClientCache,
                                parameterMappingValidator,
                                mock(run.halo.aifoundation.provider.mapping.EffectiveParameterMappingResolver.class))));
        webTestClient = WebTestClient.bindToRouterFunction(endpoint.endpoint())
                .configureClient()
                .build();
    }

    @Test
    void refreshingCatalogNeverReadsOrWritesSavedModels() {
        var status = new ModelCatalogStatus(
                ModelsDevCatalogService.SOURCE_URL,
                java.time.Instant.parse("2026-10-26T10:00:00Z"),
                null,
                true,
                false,
                false,
                null);
        when(catalogService.refresh()).thenReturn(Mono.just(status));
        webTestClient
                .post()
                .uri("/model-catalog/refresh")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.available")
                .isEqualTo(true)
                .jsonPath("$.sourceUrl")
                .isEqualTo(ModelsDevCatalogService.SOURCE_URL);
        verifyNoInteractions(client, secretResolver);
    }

    // ---- list ----

    @Test
    void list_returnsAllProviders() {
        when(client.listAll(eq(AiProvider.class), any(), any()))
                .thenReturn(Flux.just(provider("openai-prod", "openai"), provider("ollama-local", "ollama")));

        webTestClient
                .get()
                .uri("/providers")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBodyList(AiProvider.class)
                .hasSize(2);
    }

    // ---- create ----

    @Test
    void create_validProvider_returns200() {
        var p = provider("new-provider", "openai");
        when(client.create(any(AiProvider.class))).thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        webTestClient
                .post()
                .uri("/providers")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(p)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody(AiProvider.class)
                .consumeWith(response -> assertThat(
                                response.getResponseBody().getSpec().getProviderType())
                        .isEqualTo("openai"));
    }

    @Test
    void create_validProxyConfig_returns200() {
        var p = provider("new-provider", "openai");
        p.getSpec().setProxyHost("127.0.0.1");
        p.getSpec().setProxyPort(7890);
        when(client.create(any(AiProvider.class))).thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        webTestClient
                .post()
                .uri("/providers")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(p)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody(AiProvider.class)
                .consumeWith(response -> {
                    var spec = response.getResponseBody().getSpec();
                    assertThat(spec.getProxyHost()).isEqualTo("127.0.0.1");
                    assertThat(spec.getProxyPort()).isEqualTo(7890);
                });
    }

    @Test
    void create_validParameterMapping_returns200() {
        var p = provider("new-provider", "openai");
        var mappings = new ModelParameterMappings();
        var language = new ModelParameterMappings.LanguageMappings();
        language.setMaxOutputTokens(template("openai.max-completion-tokens"));
        mappings.setLanguage(language);
        p.getSpec().setParameterMappings(mappings);
        when(client.create(any(AiProvider.class))).thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        webTestClient
                .post()
                .uri("/providers")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(p)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.spec.parameterMappings.language.maxOutputTokens.template")
                .isEqualTo("openai.max-completion-tokens");
    }

    @Test
    void create_unknownParameterMappingTemplate_returns400() {
        var p = provider("bad-provider", "openai");
        var mappings = new ModelParameterMappings();
        var language = new ModelParameterMappings.LanguageMappings();
        language.setMaxOutputTokens(template("unknown-template"));
        mappings.setLanguage(language);
        p.getSpec().setParameterMappings(mappings);

        webTestClient
                .post()
                .uri("/providers")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(p)
                .exchange()
                .expectStatus()
                .isBadRequest();
    }

    @Test
    void create_invalidReasoningValue_returns400() {
        var p = provider("bad-provider", "openai");
        var selection = template("reasoning.thinking-budget");
        var value = new ModelParameterMappings.ReasoningValueMapping();
        value.setField("thinking_budget");
        value.setValueType(ModelParameterMappings.ValueType.INTEGER);
        value.setValue("not-an-integer");
        var reasoning = new ModelParameterMappings.ReasoningMapping();
        reasoning.setLow(value);
        selection.setReasoningMapping(reasoning);
        var mappings = new ModelParameterMappings();
        var language = new ModelParameterMappings.LanguageMappings();
        language.setReasoning(selection);
        mappings.setLanguage(language);
        p.getSpec().setParameterMappings(mappings);

        webTestClient
                .post()
                .uri("/providers")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(p)
                .exchange()
                .expectStatus()
                .isBadRequest();
    }

    @Test
    void create_endpointPaths_normalizesRelativePaths() {
        var p = provider("new-provider", "openai");
        p.getSpec().setChatEndpointPath("compatible/chat");
        p.getSpec().setEmbeddingEndpointPath("/compatible/embeddings");
        p.getSpec().setRerankEndpointPath("compatible/rerank");
        p.getSpec().setImageEndpointPath(" ");
        when(client.create(any(AiProvider.class))).thenAnswer(invocation -> Mono.just(invocation.getArgument(0)));

        webTestClient
                .post()
                .uri("/providers")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(p)
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody(AiProvider.class)
                .consumeWith(response -> {
                    var spec = response.getResponseBody().getSpec();
                    assertThat(spec.getChatEndpointPath()).isEqualTo("/compatible/chat");
                    assertThat(spec.getEmbeddingEndpointPath()).isEqualTo("/compatible/embeddings");
                    assertThat(spec.getRerankEndpointPath()).isEqualTo("/compatible/rerank");
                    assertThat(spec.getImageEndpointPath()).isNull();
                });
    }

    @Test
    void create_absoluteEndpointPath_returns400() {
        var p = provider("bad-provider", "openai");
        p.getSpec().setRerankEndpointPath("https://example.com/rerank");

        webTestClient
                .post()
                .uri("/providers")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(p)
                .exchange()
                .expectStatus()
                .isBadRequest();
    }

    @Test
    void create_proxyHostWithoutProxyPort_returns400() {
        var p = provider("bad-provider", "openai");
        p.getSpec().setProxyHost("127.0.0.1");

        webTestClient
                .post()
                .uri("/providers")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(p)
                .exchange()
                .expectStatus()
                .isBadRequest();
    }

    @Test
    void create_proxyPortWithoutProxyHost_returns400() {
        var p = provider("bad-provider", "openai");
        p.getSpec().setProxyPort(7890);

        webTestClient
                .post()
                .uri("/providers")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(p)
                .exchange()
                .expectStatus()
                .isBadRequest();
    }

    @Test
    void create_blankProxyHostWithProxyPort_returns400() {
        var p = provider("bad-provider", "openai");
        p.getSpec().setProxyHost(" ");
        p.getSpec().setProxyPort(7890);

        webTestClient
                .post()
                .uri("/providers")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(p)
                .exchange()
                .expectStatus()
                .isBadRequest();
    }

    @Test
    void create_invalidProxyPort_returns400() {
        var p = provider("bad-provider", "openai");
        p.getSpec().setProxyHost("127.0.0.1");
        p.getSpec().setProxyPort(0);

        webTestClient
                .post()
                .uri("/providers")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(p)
                .exchange()
                .expectStatus()
                .isBadRequest();
    }

    @Test
    void create_unsupportedProviderType_returns400() {
        var p = provider("bad-provider", "unknown-ai");

        webTestClient
                .post()
                .uri("/providers")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(p)
                .exchange()
                .expectStatus()
                .isBadRequest();
    }

    @Test
    void create_nullProviderType_returns400() {
        var p = provider("bad-provider", null);

        webTestClient
                .post()
                .uri("/providers")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(p)
                .exchange()
                .expectStatus()
                .isBadRequest();
    }

    @Test
    void create_nullSpec_returns400() {
        var p = new AiProvider();
        var metadata = new Metadata();
        metadata.setName("no-spec");
        p.setMetadata(metadata);
        // spec is null

        webTestClient
                .post()
                .uri("/providers")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(p)
                .exchange()
                .expectStatus()
                .isBadRequest();
    }

    @Test
    void create_emptyBody_returns400() {
        webTestClient
                .post()
                .uri("/providers")
                .contentType(MediaType.APPLICATION_JSON)
                .exchange()
                .expectStatus()
                .isBadRequest();
    }

    @Test
    void update_emptyBody_returns400() {
        webTestClient
                .put()
                .uri("/providers/openai-prod")
                .contentType(MediaType.APPLICATION_JSON)
                .exchange()
                .expectStatus()
                .isBadRequest();
    }

    // ---- delete ----

    @Test
    void delete_noAssociatedModels_returns204() {
        var p = provider("openai-prod", "openai");
        when(client.listAll(eq(AiModel.class), any(), isNull())).thenReturn(Flux.empty());
        when(client.fetch(AiProvider.class, "openai-prod")).thenReturn(Mono.just(p));
        when(client.delete(p)).thenReturn(Mono.just(p));

        webTestClient
                .delete()
                .uri("/providers/openai-prod")
                .exchange()
                .expectStatus()
                .isNoContent();
    }

    @Test
    void delete_withAssociatedModels_returns204() {
        var p = provider("openai-prod", "openai");
        var model = model("openai-prod", "gpt-4");
        when(client.listAll(eq(AiModel.class), any(), isNull())).thenReturn(Flux.just(model));
        when(client.fetch(AiProvider.class, "openai-prod")).thenReturn(Mono.just(p));
        when(client.delete(model)).thenReturn(Mono.just(model));
        when(client.delete(p)).thenReturn(Mono.just(p));

        webTestClient
                .delete()
                .uri("/providers/openai-prod")
                .exchange()
                .expectStatus()
                .isNoContent();

        verify(client).delete(model);
        verify(client).delete(p);
    }

    @Test
    void delete_providerNotFound_returns404() {
        when(client.listAll(eq(AiModel.class), any(), isNull())).thenReturn(Flux.empty());
        when(client.fetch(AiProvider.class, "missing")).thenReturn(Mono.empty());

        webTestClient
                .delete()
                .uri("/providers/missing")
                .exchange()
                .expectStatus()
                .isNotFound();
    }

    @Test
    void delete_partialModelFailure_returnsConflictWithDeletedAndFailedLists() {
        var p = provider("openai-prod", "openai");
        var first = model("openai-prod", "gpt-4");
        var failing = model("openai-prod", "gpt-4-turbo");
        var last = model("openai-prod", "gpt-4o");
        when(client.fetch(AiProvider.class, "openai-prod")).thenReturn(Mono.just(p));
        when(client.listAll(eq(AiModel.class), any(), isNull())).thenReturn(Flux.just(first, failing, last));
        when(client.delete(first)).thenReturn(Mono.just(first));
        when(client.delete(failing)).thenReturn(Mono.error(new IllegalStateException("delete failed")));
        when(client.delete(last)).thenReturn(Mono.just(last));

        webTestClient
                .delete()
                .uri("/providers/openai-prod")
                .exchange()
                .expectStatus()
                .isEqualTo(409)
                .expectBody()
                .jsonPath("$.providerName")
                .isEqualTo("openai-prod")
                .jsonPath("$.providerDeleted")
                .isEqualTo(false)
                .jsonPath("$.deletedModels[0]")
                .isEqualTo(first.getMetadata().getName())
                .jsonPath("$.deletedModels[1]")
                .isEqualTo(last.getMetadata().getName())
                .jsonPath("$.failedModels[0].name")
                .isEqualTo(failing.getMetadata().getName())
                .jsonPath("$.failedModels[0].message")
                .isEqualTo("delete failed");

        verify(client, never()).delete(p);
        verify(client).delete(last);
    }

    // ---- discover models ----

    @Test
    void discoverModels_returnsCandidateProfiles() {
        var provider = provider("openai-prod", "openai");
        when(client.fetch(AiProvider.class, "openai-prod")).thenReturn(Mono.just(provider));
        when(secretResolver.resolveApiKey(isNull())).thenReturn(Mono.just("sk-test"));
        when(openAiType.discoverModels(provider, "sk-test"))
                .thenReturn(Mono.just(List.of(
                        new DiscoveredModel(
                                "gpt-4",
                                "gpt-4",
                                ModelType.LANGUAGE,
                                Set.of(ModelFeature.STREAMING),
                                AdapterType.OPENAI_CHAT,
                                DiscoverySource.RULE,
                                DiscoveryConfidence.LOW),
                        new DiscoveredModel(
                                "text-embedding-3-small",
                                "text-embedding-3-small",
                                ModelType.EMBEDDING,
                                Set.of(),
                                null,
                                DiscoverySource.RULE,
                                DiscoveryConfidence.LOW))));
        when(openAiType.recommendAdapterType(any(DiscoveredModel.class)))
                .thenReturn(Optional.of(AdapterType.OPENAI_EMBEDDING));
        when(client.listAll(eq(AiModel.class), any(), any())).thenReturn(Flux.empty());

        webTestClient
                .get()
                .uri("/providers/openai-prod/discover-models")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.providerName")
                .isEqualTo("openai-prod")
                .jsonPath("$.models[0].modelId")
                .isEqualTo("gpt-4")
                .jsonPath("$.models[0].modelType")
                .isEqualTo("language")
                .jsonPath("$.models[0].features[0]")
                .isEqualTo("streaming")
                .jsonPath("$.models[0].source")
                .isEqualTo("rule")
                .jsonPath("$.models[0].confidence")
                .isEqualTo("low")
                .jsonPath("$.models[0].adapterType")
                .isEqualTo("openai-chat")
                .jsonPath("$.models[0].syncStatus")
                .isEqualTo("new")
                .jsonPath("$.models[0].syncable")
                .isEqualTo(true)
                .jsonPath("$.models[0].localModelName")
                .doesNotExist()
                .jsonPath("$.missingModels")
                .isEmpty()
                .jsonPath("$.models[1].modelId")
                .isEqualTo("text-embedding-3-small")
                .jsonPath("$.models[1].modelType")
                .isEqualTo("embedding")
                .jsonPath("$.models[1].adapterType")
                .isEqualTo("openai-embedding");
    }

    @Test
    void discoverModels_reportsSavedStateDifferencesAndMissingModels() {
        var provider = provider("openai-prod", "openai");
        when(client.fetch(AiProvider.class, "openai-prod")).thenReturn(Mono.just(provider));
        when(secretResolver.resolveApiKey(isNull())).thenReturn(Mono.just("sk-test"));
        when(openAiType.discoverModels(provider, "sk-test"))
                .thenReturn(Mono.just(List.of(new DiscoveredModel(
                        "gpt-4",
                        "gpt-4",
                        ModelType.LANGUAGE,
                        Set.of(ModelFeature.STREAMING),
                        AdapterType.OPENAI_CHAT,
                        DiscoverySource.RULE,
                        DiscoveryConfidence.LOW))));
        var saved = model("openai-prod", "gpt-4", false);
        saved.getSpec().setDisplayName("My GPT");
        saved.getSpec().setDiscoverySource(DiscoverySource.RULE);
        saved.getSpec().setModelType(ModelType.EMBEDDING);
        saved.getSpec().setFeatures(List.of());
        var missing = model("openai-prod", "retired-model", true);
        when(client.listAll(eq(AiModel.class), any(), any())).thenReturn(Flux.just(saved, missing));

        webTestClient
                .get()
                .uri("/providers/openai-prod/discover-models")
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.models[0].syncStatus")
                .isEqualTo("disabled")
                .jsonPath("$.models[0].localModelName")
                .isEqualTo("openai-prod-gpt-4")
                .jsonPath("$.models[0].localDisplayName")
                .isEqualTo("My GPT")
                .jsonPath("$.models[0].syncable")
                .isEqualTo(true)
                .jsonPath("$.models[0].differences[?(@.field == 'displayName')].applied")
                .isEqualTo(List.of(false))
                .jsonPath("$.models[0].differences[?(@.field == 'modelType')].applied")
                .isEqualTo(List.of(true))
                .jsonPath("$.missingModels[0].modelId")
                .isEqualTo("retired-model")
                .jsonPath("$.missingModels[0].enabled")
                .isEqualTo(true);
    }

    @Test
    void syncModels_returnsPerOperationOutcome() {
        var provider = provider("openai-prod", "openai");
        when(client.fetch(AiProvider.class, "openai-prod")).thenReturn(Mono.just(provider));

        webTestClient
                .post()
                .uri("/providers/openai-prod/sync-models")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(new ModelSyncRequest(
                        List.of(new ModelSyncOperation(ModelSyncAction.IGNORE, "gpt-4", "saved-gpt-4", null, null))))
                .exchange()
                .expectStatus()
                .isOk()
                .expectBody()
                .jsonPath("$.providerName")
                .isEqualTo("openai-prod")
                .jsonPath("$.results[0].action")
                .isEqualTo("ignore")
                .jsonPath("$.results[0].outcome")
                .isEqualTo("skipped");
    }

    @Test
    void syncModels_providerNotFound_returns404() {
        when(client.fetch(AiProvider.class, "missing")).thenReturn(Mono.empty());

        webTestClient
                .post()
                .uri("/providers/missing/sync-models")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(new ModelSyncRequest(List.of()))
                .exchange()
                .expectStatus()
                .isNotFound();
    }

    @Test
    void syncModels_emptyBody_returns400() {
        webTestClient
                .post()
                .uri("/providers/openai-prod/sync-models")
                .contentType(MediaType.APPLICATION_JSON)
                .exchange()
                .expectStatus()
                .isBadRequest();
    }

    @Test
    void discoverModels_missingSpec_returns400() {
        var provider = new AiProvider();
        var metadata = new Metadata();
        metadata.setName("broken");
        provider.setMetadata(metadata);
        when(client.fetch(AiProvider.class, "broken")).thenReturn(Mono.just(provider));

        webTestClient
                .get()
                .uri("/providers/broken/discover-models")
                .exchange()
                .expectStatus()
                .isBadRequest();
    }

    @Test
    void connectivity_unknownProviderType_returns400() {
        var provider = provider("broken", "unknown-ai");
        when(client.fetch(AiProvider.class, "broken")).thenReturn(Mono.just(provider));
        when(secretResolver.resolveApiKey(isNull())).thenReturn(Mono.just("sk-test"));

        webTestClient
                .post()
                .uri("/providers/broken/connectivity")
                .exchange()
                .expectStatus()
                .isBadRequest();
    }

    @Test
    void connectivity_nullProviderType_returns400() {
        var provider = provider("broken", null);
        when(client.fetch(AiProvider.class, "broken")).thenReturn(Mono.just(provider));
        when(secretResolver.resolveApiKey(isNull())).thenReturn(Mono.just("sk-test"));

        webTestClient
                .post()
                .uri("/providers/broken/connectivity")
                .exchange()
                .expectStatus()
                .isBadRequest();
    }

    @Test
    void connectivity_missingSpec_returns400() {
        var provider = new AiProvider();
        var metadata = new Metadata();
        metadata.setName("broken");
        provider.setMetadata(metadata);
        when(client.fetch(AiProvider.class, "broken")).thenReturn(Mono.just(provider));

        webTestClient
                .post()
                .uri("/providers/broken/connectivity")
                .exchange()
                .expectStatus()
                .isBadRequest();
    }

    // ---- helpers ----

    private AiProvider provider(String name, String providerType) {
        var p = new AiProvider();
        var metadata = new Metadata();
        metadata.setName(name);
        p.setMetadata(metadata);
        var spec = new AiProvider.AiProviderSpec();
        spec.setProviderType(providerType);
        spec.setDisplayName(name);
        spec.setEnabled(true);
        p.setSpec(spec);
        return p;
    }

    private ModelParameterMappings.Selection template(String id) {
        var selection = new ModelParameterMappings.Selection();
        selection.setMode(ModelParameterMappings.Mode.TEMPLATE);
        selection.setTemplate(id);
        return selection;
    }

    private AiModel model(String providerName, String modelId) {
        var m = new AiModel();
        var metadata = new Metadata();
        metadata.setName(providerName + "-" + modelId);
        m.setMetadata(metadata);
        var spec = new AiModel.AiModelSpec();
        spec.setProviderName(providerName);
        spec.setModelId(modelId);
        m.setSpec(spec);
        return m;
    }

    private AiModel model(String providerName, String modelId, boolean enabled) {
        var m = model(providerName, modelId);
        m.getSpec().setEnabled(enabled);
        return m;
    }
}
