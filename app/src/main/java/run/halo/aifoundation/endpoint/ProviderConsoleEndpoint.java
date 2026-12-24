package run.halo.aifoundation.endpoint;

import static org.springdoc.core.fn.builders.apiresponse.Builder.responseBuilder;
import static org.springdoc.core.fn.builders.parameter.Builder.parameterBuilder;
import static org.springdoc.core.fn.builders.requestbody.Builder.requestBodyBuilder;
import static org.springdoc.webflux.core.fn.SpringdocRouteBuilder.route;

import io.swagger.v3.oas.annotations.enums.ParameterIn;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.reactive.function.server.ServerResponse;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;
import run.halo.aifoundation.catalog.ModelCatalogEnricher;
import run.halo.aifoundation.catalog.ModelCatalogStatus;
import run.halo.aifoundation.catalog.ModelsDevCatalogService;
import run.halo.aifoundation.extension.AiModel;
import run.halo.aifoundation.extension.AiProvider;
import run.halo.aifoundation.provider.AiProviderType;
import run.halo.aifoundation.provider.mapping.ParameterMappingValidator;
import run.halo.aifoundation.provider.support.ProviderClientCache;
import run.halo.aifoundation.provider.support.SecretResolver;
import run.halo.aifoundation.provider.support.UriReferencePolicy;
import run.halo.app.core.extension.endpoint.CustomEndpoint;
import run.halo.app.extension.GroupVersion;
import run.halo.app.extension.ListOptions;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.app.extension.router.selector.SelectorUtil;

@Slf4j
@Component
@RequiredArgsConstructor
public class ProviderConsoleEndpoint implements CustomEndpoint {

    private static final UriReferencePolicy ABSOLUTE_ENDPOINT_REFERENCES =
            UriReferencePolicy.allowing("http://", "https://", "//");

    private final ReactiveExtensionClient client;
    private final ProviderClientCache providerClientCache;
    private final SecretResolver secretResolver;
    private final ParameterMappingValidator parameterMappingValidator;
    private final ModelCatalogEnricher catalogEnricher;
    private final ModelsDevCatalogService catalogService;
    private final ProviderModelSyncAnalyzer syncAnalyzer;
    private final ProviderModelSyncService syncService;

    @Override
    public RouterFunction<ServerResponse> endpoint() {
        final var tag = "console.api.aifoundation.halo.run/v1alpha1/Provider";
        return route().GET(
                        "model-catalog",
                        request -> ServerResponse.ok().bodyValue(catalogService.status()),
                        builder -> builder.operationId("GetModelCatalogStatus")
                                .description("Read the locally cached models.dev catalog status.")
                                .tag(tag)
                                .response(responseBuilder().implementation(ModelCatalogStatus.class)))
                .POST(
                        "model-catalog/refresh",
                        request -> catalogService
                                .refresh()
                                .flatMap(status -> ServerResponse.ok().bodyValue(status)),
                        builder -> builder.operationId("RefreshModelCatalog")
                                .description(
                                        "Refresh third-party capability metadata; " + "never updates saved models.")
                                .tag(tag)
                                .response(responseBuilder().implementation(ModelCatalogStatus.class)))
                .GET(
                        "providers",
                        this::listProviders,
                        builder -> builder.operationId("ListProviders")
                                .description("List all AI providers.")
                                .tag(tag)
                                .response(responseBuilder().implementationArray(AiProvider.class)))
                .GET(
                        "providers/{name}",
                        this::getProvider,
                        builder -> builder.operationId("GetProvider")
                                .description("Get an AI provider by name.")
                                .tag(tag)
                                .parameter(parameterBuilder()
                                        .name("name")
                                        .in(ParameterIn.PATH)
                                        .description("Provider name")
                                        .implementation(String.class)
                                        .required(true))
                                .response(responseBuilder().implementation(AiProvider.class)))
                .POST(
                        "providers",
                        this::createProvider,
                        builder -> builder.operationId("CreateProvider")
                                .description("Create a new AI provider.")
                                .tag(tag)
                                .requestBody(requestBodyBuilder().required(true).implementation(AiProvider.class))
                                .response(responseBuilder().implementation(AiProvider.class)))
                .PUT(
                        "providers/{name}",
                        this::updateProvider,
                        builder -> builder.operationId("UpdateProvider")
                                .description("Update an AI provider.")
                                .tag(tag)
                                .parameter(parameterBuilder()
                                        .name("name")
                                        .in(ParameterIn.PATH)
                                        .description("Provider name")
                                        .implementation(String.class)
                                        .required(true))
                                .requestBody(requestBodyBuilder().required(true).implementation(AiProvider.class))
                                .response(responseBuilder().implementation(AiProvider.class)))
                .DELETE(
                        "providers/{name}",
                        this::deleteProvider,
                        builder -> builder.operationId("DeleteProvider")
                                .description("Delete an AI provider.")
                                .tag(tag)
                                .parameter(parameterBuilder()
                                        .name("name")
                                        .in(ParameterIn.PATH)
                                        .description("Provider name")
                                        .implementation(String.class)
                                        .required(true))
                                .response(responseBuilder().implementation(Void.class)))
                .GET(
                        "providers/{name}/discover-models",
                        this::discoverModels,
                        builder -> builder.operationId("DiscoverProviderModels")
                                .description("Discover remote models for a provider.")
                                .tag(tag)
                                .parameter(parameterBuilder()
                                        .name("name")
                                        .in(ParameterIn.PATH)
                                        .description("Provider name")
                                        .implementation(String.class)
                                        .required(true))
                                .response(responseBuilder().implementation(ProviderModelDiscoveryResponse.class)))
                .POST(
                        "providers/{name}/sync-models",
                        this::syncModels,
                        builder -> builder.operationId("SyncProviderModels")
                                .description("Apply batch create, update, enable, disable, and ignore operations to "
                                        + "saved models of a provider without overwriting administrator-maintained "
                                        + "fields.")
                                .tag(tag)
                                .parameter(parameterBuilder()
                                        .name("name")
                                        .in(ParameterIn.PATH)
                                        .description("Provider name")
                                        .implementation(String.class)
                                        .required(true))
                                .requestBody(requestBodyBuilder().required(true).implementation(ModelSyncRequest.class))
                                .response(responseBuilder().implementation(ModelSyncResponse.class)))
                .POST(
                        "providers/{name}/connectivity",
                        this::testConnectivity,
                        builder -> builder.operationId("TestProviderConnectivity")
                                .description("Test provider connectivity.")
                                .tag(tag)
                                .parameter(parameterBuilder()
                                        .name("name")
                                        .in(ParameterIn.PATH)
                                        .description("Provider name")
                                        .implementation(String.class)
                                        .required(true))
                                .response(responseBuilder().implementation(Map.class)))
                .build();
    }

    @Override
    public GroupVersion groupVersion() {
        return GroupVersion.parseAPIVersion("console.api.aifoundation.halo.run/v1alpha1");
    }

    private Mono<ServerResponse> listProviders(ServerRequest request) {
        return client.listAll(
                        AiProvider.class,
                        new ListOptions(),
                        Sort.by("metadata.creationTimestamp").descending())
                .collectList()
                .flatMap(providers -> ServerResponse.ok().bodyValue(providers));
    }

    private Mono<ServerResponse> getProvider(ServerRequest request) {
        var name = request.pathVariable("name");
        return client.fetch(AiProvider.class, name)
                .switchIfEmpty(
                        Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND, "Provider not found: " + name)))
                .flatMap(provider -> ServerResponse.ok().bodyValue(provider));
    }

    private Mono<ServerResponse> createProvider(ServerRequest request) {
        return requireBody(request.bodyToMono(AiProvider.class))
                .flatMap(provider -> validateAndSaveProvider(provider, null))
                .flatMap(created -> ServerResponse.ok().bodyValue(created));
    }

    private Mono<ServerResponse> updateProvider(ServerRequest request) {
        var name = request.pathVariable("name");
        return requireBody(request.bodyToMono(AiProvider.class))
                .flatMap(provider -> validateAndSaveProvider(provider, name))
                .flatMap(updated -> ServerResponse.ok().bodyValue(updated));
    }

    private static <T> Mono<T> requireBody(Mono<T> body) {
        return body.switchIfEmpty(
                Mono.error(new ResponseStatusException(HttpStatus.BAD_REQUEST, "request body is required")));
    }

    private Mono<AiProvider> validateAndSaveProvider(AiProvider provider, String existingName) {
        var providerType = provider.getSpec() != null ? provider.getSpec().getProviderType() : null;
        if (providerType == null || !providerClientCache.getProviderTypeMap().containsKey(providerType)) {
            return Mono.error(new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Unsupported provider type: " + providerType
                            + ". Supported types: "
                            + providerClientCache.getProviderTypeMap().keySet()));
        }
        var type = providerClientCache.getProviderType(providerType);
        if (type.requiresBaseUrl()) {
            var baseUrl = provider.getSpec().getBaseUrl();
            if (baseUrl == null || baseUrl.isBlank()) {
                return Mono.error(new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "Provider type '" + providerType + "' requires baseUrl"));
            }
        }
        try {
            validateProxyConfig(provider.getSpec());
            validateMaxInMemorySize(provider.getSpec());
            normalizeEndpointPaths(provider.getSpec());
            parameterMappingValidator.validateProvider(provider.getSpec().getParameterMappings(), type);
        } catch (IllegalArgumentException e) {
            return Mono.error(new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage()));
        }
        if (existingName == null) {
            if (provider.getMetadata() == null) {
                provider.setMetadata(new Metadata());
            }
            if (provider.getStatus() == null) {
                provider.setStatus(new AiProvider.AiProviderStatus());
            }
            return client.create(provider);
        }
        return client.fetch(AiProvider.class, existingName)
                .switchIfEmpty(Mono.error(
                        new ResponseStatusException(HttpStatus.NOT_FOUND, "Provider not found: " + existingName)))
                .flatMap(existing -> {
                    existing.setSpec(provider.getSpec());
                    providerClientCache.invalidate(existingName);
                    return client.update(existing);
                });
    }

    private void validateProxyConfig(AiProvider.AiProviderSpec spec) {
        var proxyHost = spec.getProxyHost();
        var proxyPort = spec.getProxyPort();
        var hasProxyHost = proxyHost != null && !proxyHost.isBlank();
        var hasProxyPort = proxyPort != null;

        if (!hasProxyHost && !hasProxyPort) {
            return;
        }
        if (!hasProxyHost) {
            throw new IllegalArgumentException("proxyHost is required when proxyPort is configured");
        }
        if (!hasProxyPort) {
            throw new IllegalArgumentException("proxyPort is required when proxyHost is configured");
        }
        if (proxyPort < 1 || proxyPort > 65535) {
            throw new IllegalArgumentException("proxyPort must be between 1 and 65535");
        }
    }

    private void validateMaxInMemorySize(AiProvider.AiProviderSpec spec) {
        var maxInMemorySize = spec.getMaxInMemorySize();
        if (maxInMemorySize == null) {
            return;
        }
        if (maxInMemorySize < 1024 || maxInMemorySize > 1024 * 1024 * 1024) {
            throw new IllegalArgumentException("maxInMemorySize must be between 1024 and 1073741824 bytes");
        }
    }

    private void normalizeEndpointPaths(AiProvider.AiProviderSpec spec) {
        spec.setChatEndpointPath(normalizeEndpointPath("chatEndpointPath", spec.getChatEndpointPath()));
        spec.setEmbeddingEndpointPath(normalizeEndpointPath("embeddingEndpointPath", spec.getEmbeddingEndpointPath()));
        spec.setRerankEndpointPath(normalizeEndpointPath("rerankEndpointPath", spec.getRerankEndpointPath()));
        spec.setImageEndpointPath(normalizeEndpointPath("imageEndpointPath", spec.getImageEndpointPath()));
    }

    private String normalizeEndpointPath(String fieldName, String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        var trimmed = value.trim();
        if (ABSOLUTE_ENDPOINT_REFERENCES.allows(trimmed)) {
            throw new IllegalArgumentException(fieldName + " must be a relative path");
        }
        return trimmed.startsWith("/") ? trimmed : "/" + trimmed;
    }

    private Mono<ServerResponse> deleteProvider(ServerRequest request) {
        var name = request.pathVariable("name");
        return client.fetch(AiProvider.class, name)
                .switchIfEmpty(
                        Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND, "Provider not found: " + name)))
                .flatMap(provider -> deleteProviderModels(name).flatMap(result -> {
                    if (!result.failedModels().isEmpty()) {
                        return ServerResponse.status(HttpStatus.CONFLICT).bodyValue(result);
                    }
                    return client.delete(provider)
                            .then(ServerResponse.noContent().build());
                }));
    }

    private Mono<ProviderModelDeletionResult> deleteProviderModels(String providerName) {
        var deleted = new ArrayList<String>();
        var failed = new ArrayList<ModelDeletionFailure>();
        return client.listAll(AiModel.class, providerModelListOptions(providerName), null)
                .concatMap(model -> {
                    var modelName = model.getMetadata().getName();
                    return client.delete(model)
                            .doOnSuccess(ignored -> deleted.add(modelName))
                            .onErrorResume(error -> {
                                failed.add(new ModelDeletionFailure(modelName, deletionErrorMessage(error)));
                                return Mono.empty();
                            });
                })
                .then(Mono.fromSupplier(() -> new ProviderModelDeletionResult(
                        providerName, false, List.copyOf(deleted), List.copyOf(failed))));
    }

    private Mono<ServerResponse> discoverModels(ServerRequest request) {
        var name = request.pathVariable("name");
        log.info("Discovering models for provider: {}", name);
        return client.fetch(AiProvider.class, name)
                .switchIfEmpty(
                        Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND, "Provider not found: " + name)))
                .flatMap(provider -> resolveProviderType(provider).flatMap(providerType -> {
                    var secretName = provider.getSpec().getApiKeySecretName();
                    return secretResolver
                            .resolveApiKey(secretName)
                            .flatMap(apiKey -> discoverModelsViaProviderType(provider, providerType, apiKey));
                }));
    }

    private Mono<ServerResponse> discoverModelsViaProviderType(
            AiProvider provider, AiProviderType providerType, String apiKey) {
        var providerName = provider.getMetadata().getName();
        return providerType
                .discoverModels(provider, apiKey)
                .map(models -> catalogEnricher.enrich(provider, providerType, models))
                .map(models -> models.stream()
                        .map(dm -> new DiscoveredModelItem(
                                dm.modelId(),
                                dm.displayName(),
                                "",
                                dm.modelType(),
                                dm.features().stream().toList(),
                                dm.source(),
                                dm.confidence(),
                                dm.adapterType() != null
                                        ? dm.adapterType()
                                        : providerType.recommendAdapterType(dm).orElse(null),
                                dm.capabilities(),
                                dm.capabilitySources(),
                                dm.catalogMatch(),
                                dm.catalogParameters(),
                                null,
                                null,
                                null,
                                null,
                                true,
                                List.of()))
                        .toList())
                .flatMap(models -> client.listAll(AiModel.class, providerModelListOptions(providerName), null)
                        .collectList()
                        .map(savedModels -> {
                            var analysis = syncAnalyzer.analyze(models, savedModels);
                            log.info(
                                    "Discovered {} models for provider {} ({} saved)",
                                    analysis.models().size(),
                                    providerName,
                                    savedModels.size());
                            return new ProviderModelDiscoveryResponse(
                                    providerName, analysis.models(), analysis.missingModels(), catalogService.status());
                        }))
                .flatMap(response -> ServerResponse.ok()
                        .contentType(MediaType.APPLICATION_JSON)
                        .bodyValue(response));
    }

    private Mono<ServerResponse> syncModels(ServerRequest request) {
        var name = request.pathVariable("name");
        return requireBody(request.bodyToMono(ModelSyncRequest.class))
                .flatMap(body -> client.fetch(AiProvider.class, name)
                        .switchIfEmpty(Mono.error(
                                new ResponseStatusException(HttpStatus.NOT_FOUND, "Provider not found: " + name)))
                        .flatMap(provider -> syncService.sync(name, body)))
                .flatMap(result -> ServerResponse.ok()
                        .contentType(MediaType.APPLICATION_JSON)
                        .bodyValue(result));
    }

    private static ListOptions providerModelListOptions(String providerName) {
        return SelectorUtil.labelAndFieldSelectorToListOptions(List.of(), List.of("spec.providerName=" + providerName));
    }

    private Mono<ServerResponse> testConnectivity(ServerRequest request) {
        var name = request.pathVariable("name");
        return client.fetch(AiProvider.class, name)
                .switchIfEmpty(
                        Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND, "Provider not found: " + name)))
                .flatMap(provider -> resolveProviderType(provider).flatMap(providerType -> {
                    var secretName = provider.getSpec().getApiKeySecretName();
                    return secretResolver
                            .resolveApiKey(secretName)
                            .flatMap(apiKey -> performConnectivityCheck(provider, providerType, apiKey))
                            .flatMap(result -> updateConnectivityStatus(provider, result))
                            .flatMap(updated -> ServerResponse.ok()
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .bodyValue(Map.of(
                                            "phase",
                                                    updated.getStatus()
                                                            .getPhase()
                                                            .name(),
                                            "message",
                                                    updated.getStatus().getMessage() != null
                                                            ? updated.getStatus()
                                                                    .getMessage()
                                                            : "",
                                            "lastCheckedAt",
                                                    updated.getStatus()
                                                            .getLastCheckedAt()
                                                            .toString())));
                }));
    }

    private Mono<AiProviderType> resolveProviderType(AiProvider provider) {
        if (provider.getSpec() == null) {
            return Mono.error(new ResponseStatusException(HttpStatus.BAD_REQUEST, "Provider spec is required"));
        }
        var providerType = provider.getSpec().getProviderType();
        if (providerType == null || !providerClientCache.getProviderTypeMap().containsKey(providerType)) {
            return Mono.error(new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Unsupported provider type: " + providerType
                            + ". Supported types: "
                            + providerClientCache.getProviderTypeMap().keySet()));
        }
        return Mono.just(providerClientCache.getProviderType(providerType));
    }

    private Mono<AiProvider> updateConnectivityStatus(AiProvider provider, ConnectivityResult result) {
        if (provider.getStatus() == null) {
            provider.setStatus(new AiProvider.AiProviderStatus());
        }
        var status = provider.getStatus();
        status.setLastCheckedAt(Instant.now());
        status.setPhase(
                result.isSuccess() ? AiProvider.AiProviderStatus.Phase.OK : AiProvider.AiProviderStatus.Phase.ERROR);
        status.setMessage(result.isSuccess() ? "Connectivity check passed" : result.getMessage());
        return client.update(provider);
    }

    private Mono<ConnectivityResult> performConnectivityCheck(
            AiProvider provider, AiProviderType providerType, String apiKey) {
        providerClientCache.invalidate(provider.getMetadata().getName());
        return providerType
                .discoverModels(provider, apiKey)
                .map(models -> new ConnectivityResult(true, "Connectivity check passed"))
                .onErrorResume(e -> {
                    log.warn(
                            "Connectivity check failed for provider: {}",
                            provider.getMetadata().getName(),
                            e);
                    return Mono.just(new ConnectivityResult(false, e.getMessage()));
                });
    }

    private static String deletionErrorMessage(Throwable error) {
        return error.getMessage() != null
                ? error.getMessage()
                : error.getClass().getSimpleName();
    }

    public record ProviderModelDeletionResult(
            String providerName,
            boolean providerDeleted,
            List<String> deletedModels,
            List<ModelDeletionFailure> failedModels) {}

    public record ModelDeletionFailure(String name, String message) {}

    record ConnectivityResult(boolean success, String message) {
        boolean isSuccess() {
            return success;
        }

        String getMessage() {
            return message;
        }
    }
}
