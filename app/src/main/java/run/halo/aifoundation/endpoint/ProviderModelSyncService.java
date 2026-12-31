package run.halo.aifoundation.endpoint;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.aifoundation.catalog.ModelCatalogEnricher;
import run.halo.aifoundation.catalog.ModelsDevCatalogService;
import run.halo.aifoundation.extension.AiModel;
import run.halo.aifoundation.extension.AiProvider;
import run.halo.aifoundation.provider.AiProviderType;
import run.halo.aifoundation.provider.support.DiscoveredModel;
import run.halo.aifoundation.provider.support.SecretResolver;
import run.halo.aifoundation.setting.DefaultModelSlotStore;
import run.halo.aifoundation.setting.DefaultModelSlots;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.app.extension.router.selector.SelectorUtil;

@Component
@RequiredArgsConstructor
class ProviderModelSyncService {

    private final ReactiveExtensionClient client;
    private final SecretResolver secretResolver;
    private final ModelCatalogEnricher catalogEnricher;
    private final ModelsDevCatalogService catalogService;
    private final DefaultModelSlotStore defaultModelSlotStore;
    private final ModelDiscoverySyncPlanner syncPlanner;
    private final ModelSyncMerger syncMerger;
    private final AiModelWriteService modelWriteService;

    Mono<ProviderModelDiscoveryResponse> discoverWithSync(AiProvider provider, AiProviderType providerType) {
        var providerName = provider.getMetadata().getName();
        var discoveredMono = discoverAndEnrich(provider, providerType);
        var localModelsMono = listProviderModels(providerName);
        var defaultSlotsMono = fetchDefaultSlots();

        return Mono.zip(discoveredMono, localModelsMono, defaultSlotsMono)
                .map(tuple -> syncPlanner.plan(
                        provider, providerType, tuple.getT1(), tuple.getT2(), tuple.getT3(), catalogService.status()));
    }

    Mono<ProviderModelsSyncResponse> syncModels(
            AiProvider provider, AiProviderType providerType, ProviderModelsSyncRequest request) {
        if (request == null) {
            return Mono.error(new ResponseStatusException(HttpStatus.BAD_REQUEST, "request body is required"));
        }
        var providerName = provider.getMetadata().getName();
        boolean needsDiscovery =
                !request.create().isEmpty() || !request.update().isEmpty();

        Mono<Map<String, DiscoveredModel>> discoveredMapMono = needsDiscovery
                ? discoverAndEnrich(provider, providerType).map(models -> {
                    var map = new LinkedHashMap<String, DiscoveredModel>();
                    for (var model : models) {
                        map.putIfAbsent(model.modelId(), model);
                    }
                    return map;
                })
                : Mono.just(Map.of());

        return discoveredMapMono.flatMap(discoveredMap -> executeSync(provider, providerType, request, discoveredMap));
    }

    private Mono<ProviderModelsSyncResponse> executeSync(
            AiProvider provider,
            AiProviderType providerType,
            ProviderModelsSyncRequest request,
            Map<String, DiscoveredModel> discoveredMap) {
        var providerName = provider.getMetadata().getName();
        var created = new ArrayList<String>();
        var updated = new ArrayList<String>();
        var enabled = new ArrayList<String>();
        var disabled = new ArrayList<String>();
        var deleted = new ArrayList<String>();
        var skipped = new ArrayList<ProviderModelsSyncResponse.ModelSyncSkippedItem>();
        var failed = new ArrayList<ProviderModelsSyncResponse.ModelSyncFailureItem>();

        Mono<Void> createFlow = Flux.fromIterable(request.create())
                .concatMap(item -> {
                    if (item == null || item.modelId() == null || item.modelId().isBlank()) {
                        failed.add(new ProviderModelsSyncResponse.ModelSyncFailureItem(
                                null, null, "create", "modelId is required"));
                        return Mono.empty();
                    }
                    var discovered = discoveredMap.get(item.modelId());
                    if (discovered == null) {
                        skipped.add(new ProviderModelsSyncResponse.ModelSyncSkippedItem(
                                item.modelId(), null, "create", "Model was not returned by remote discovery"));
                        return Mono.empty();
                    }
                    var newModel = syncMerger.buildNewModel(provider, providerType, item, discovered);
                    return modelWriteService
                            .create(newModel)
                            .doOnSuccess(
                                    saved -> created.add(saved.getMetadata().getName()))
                            .onErrorResume(error -> {
                                if (error instanceof ResponseStatusException rse
                                        && rse.getStatusCode().value() == HttpStatus.CONFLICT.value()) {
                                    skipped.add(new ProviderModelsSyncResponse.ModelSyncSkippedItem(
                                            item.modelId(), null, "create", "Model already exists"));
                                } else {
                                    failed.add(new ProviderModelsSyncResponse.ModelSyncFailureItem(
                                            item.modelId(), null, "create", AiModelWriteService.errorMessage(error)));
                                }
                                return Mono.empty();
                            })
                            .then();
                })
                .then();

        Mono<Void> updateFlow = Flux.fromIterable(request.update())
                .concatMap(item -> {
                    if (item == null
                            || item.name() == null
                            || item.name().isBlank()
                            || item.modelId() == null
                            || item.modelId().isBlank()) {
                        failed.add(new ProviderModelsSyncResponse.ModelSyncFailureItem(
                                item != null ? item.modelId() : null,
                                item != null ? item.name() : null,
                                "update",
                                "name and modelId are required"));
                        return Mono.empty();
                    }
                    var discovered = discoveredMap.get(item.modelId());
                    if (discovered == null) {
                        failed.add(new ProviderModelsSyncResponse.ModelSyncFailureItem(
                                item.modelId(), item.name(), "update", "Model was not returned by remote discovery"));
                        return Mono.empty();
                    }
                    return client.fetch(AiModel.class, item.name())
                            .switchIfEmpty(Mono.error(new ResponseStatusException(
                                    HttpStatus.NOT_FOUND, "Model not found: " + item.name())))
                            .flatMap(existing -> {
                                if (existing.getSpec() == null
                                        || !Objects.equals(
                                                providerName, existing.getSpec().getProviderName())) {
                                    return Mono.error(new ResponseStatusException(
                                            HttpStatus.BAD_REQUEST,
                                            "Model does not belong to provider: " + providerName));
                                }
                                if (!Objects.equals(
                                        item.modelId(), existing.getSpec().getModelId())) {
                                    return Mono.error(new ResponseStatusException(
                                            HttpStatus.BAD_REQUEST,
                                            "Model '" + item.name() + "' has modelId '"
                                                    + existing.getSpec().getModelId()
                                                    + "', which does not match requested modelId '"
                                                    + item.modelId() + "'"));
                                }
                                var result = syncMerger.mergeExistingModel(
                                        existing, discovered, provider, providerType, item);
                                if (!result.changed()) {
                                    skipped.add(new ProviderModelsSyncResponse.ModelSyncSkippedItem(
                                            item.modelId(),
                                            item.name(),
                                            "update",
                                            "No applicable changes (protected by manual overrides)"));
                                    return Mono.empty();
                                }
                                return modelWriteService
                                        .update(item.name(), result.merged())
                                        .doOnSuccess(saved ->
                                                updated.add(saved.getMetadata().getName()));
                            })
                            .onErrorResume(error -> {
                                failed.add(new ProviderModelsSyncResponse.ModelSyncFailureItem(
                                        item.modelId(),
                                        item.name(),
                                        "update",
                                        AiModelWriteService.errorMessage(error)));
                                return Mono.empty();
                            })
                            .then();
                })
                .then();

        Mono<Void> enableFlow = Flux.fromIterable(uniqueNonBlank(request.enableNames()))
                .concatMap(name -> toggleBelongingModel(providerName, name, true)
                        .doOnSuccess(ignored -> enabled.add(name))
                        .onErrorResume(error -> {
                            failed.add(new ProviderModelsSyncResponse.ModelSyncFailureItem(
                                    null, name, "enable", AiModelWriteService.errorMessage(error)));
                            return Mono.empty();
                        }))
                .then();

        Mono<Void> disableFlow = Flux.fromIterable(uniqueNonBlank(request.disableNames()))
                .concatMap(name -> toggleBelongingModel(providerName, name, false)
                        .doOnSuccess(ignored -> disabled.add(name))
                        .onErrorResume(error -> {
                            failed.add(new ProviderModelsSyncResponse.ModelSyncFailureItem(
                                    null, name, "disable", AiModelWriteService.errorMessage(error)));
                            return Mono.empty();
                        }))
                .then();

        Mono<Void> deleteFlow = Flux.fromIterable(uniqueNonBlank(request.deleteNames()))
                .concatMap(name -> deleteBelongingModel(providerName, name)
                        .doOnSuccess(ignored -> deleted.add(name))
                        .onErrorResume(error -> {
                            failed.add(new ProviderModelsSyncResponse.ModelSyncFailureItem(
                                    null, name, "delete", AiModelWriteService.errorMessage(error)));
                            return Mono.empty();
                        }))
                .then();

        return createFlow
                .then(updateFlow)
                .then(enableFlow)
                .then(disableFlow)
                .then(deleteFlow)
                .then(Mono.fromSupplier(() -> new ProviderModelsSyncResponse(
                        providerName,
                        List.copyOf(created),
                        List.copyOf(updated),
                        List.copyOf(enabled),
                        List.copyOf(disabled),
                        List.copyOf(deleted),
                        List.copyOf(skipped),
                        List.copyOf(failed))));
    }

    private Mono<Void> toggleBelongingModel(String providerName, String name, boolean enabled) {
        return verifyProviderOwnership(providerName, name)
                .then(Mono.defer(() -> modelWriteService.setEnabled(name, enabled)))
                .then();
    }

    private Mono<Void> deleteBelongingModel(String providerName, String name) {
        return verifyProviderOwnership(providerName, name).then(Mono.defer(() -> modelWriteService.delete(name)));
    }

    private Mono<Void> verifyProviderOwnership(String providerName, String name) {
        return client.fetch(AiModel.class, name)
                .switchIfEmpty(
                        Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND, "Model not found: " + name)))
                .flatMap(existing -> {
                    if (existing.getSpec() == null
                            || !Objects.equals(providerName, existing.getSpec().getProviderName())) {
                        return Mono.error(new ResponseStatusException(
                                HttpStatus.BAD_REQUEST, "Model does not belong to provider: " + providerName));
                    }
                    return Mono.empty();
                });
    }

    private Mono<List<DiscoveredModel>> discoverAndEnrich(AiProvider provider, AiProviderType providerType) {
        var secretName = provider.getSpec().getApiKeySecretName();
        return secretResolver
                .resolveApiKey(secretName)
                .flatMap(apiKey -> providerType.discoverModels(provider, apiKey))
                .map(models -> catalogEnricher.enrich(provider, providerType, models));
    }

    private Mono<List<AiModel>> listProviderModels(String providerName) {
        var listOptions = SelectorUtil.labelAndFieldSelectorToListOptions(
                List.of(), List.of("spec.providerName=" + providerName));
        var flux = client.listAll(AiModel.class, listOptions, Sort.unsorted());
        return flux == null ? Mono.just(List.of()) : flux.collectList();
    }

    private Mono<DefaultModelSlots> fetchDefaultSlots() {
        var mono = defaultModelSlotStore.get();
        return mono == null ? Mono.just(new DefaultModelSlots()) : mono.defaultIfEmpty(new DefaultModelSlots());
    }

    private List<String> uniqueNonBlank(List<String> names) {
        var set = new LinkedHashSet<String>();
        for (var name : names) {
            if (name != null && !name.isBlank()) {
                set.add(name.trim());
            }
        }
        return List.copyOf(set);
    }
}
