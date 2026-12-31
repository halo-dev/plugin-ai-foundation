package run.halo.aifoundation.endpoint;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import run.halo.aifoundation.extension.AiModel;
import run.halo.app.extension.ListOptions;
import run.halo.app.extension.Metadata;
import run.halo.app.extension.ReactiveExtensionClient;
import run.halo.app.extension.index.query.Queries;

@Component
@RequiredArgsConstructor
class AiModelWriteService {

    private static final int MAX_NAME_GENERATION_ATTEMPTS = 10;

    private final ReactiveExtensionClient client;
    private final ModelConsoleModelValidator modelValidator;
    private final ConcurrentHashMap<String, Sinks.Empty<Void>> modelWriteLocks = new ConcurrentHashMap<>();

    Mono<AiModel> create(AiModel model) {
        return modelValidator
                .validate(model)
                .then(Mono.defer(() -> serializedModelWrite(
                        model,
                        () -> checkModelUniqueness(model, null).then(Mono.defer(() -> {
                            if (model.getMetadata() == null) {
                                model.setMetadata(new Metadata());
                            }
                            var providerName = model.getSpec().getProviderName();
                            var modelId = model.getSpec().getModelId();
                            return createWithGeneratedName(model, providerName, modelId, 0);
                        })))));
    }

    Mono<AiModel> update(String name, AiModel model) {
        return modelValidator
                .validate(model)
                .then(Mono.defer(() -> serializedModelWrite(
                        model,
                        () -> checkModelUniqueness(model, name)
                                .then(client.fetch(AiModel.class, name)
                                        .switchIfEmpty(Mono.error(new ResponseStatusException(
                                                HttpStatus.NOT_FOUND, "Model not found: " + name)))
                                        .flatMap(existing -> {
                                            existing.setSpec(model.getSpec());
                                            return client.update(existing);
                                        })))));
    }

    Mono<AiModel> setEnabled(String name, boolean enabled) {
        return client.fetch(AiModel.class, name)
                .switchIfEmpty(
                        Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND, "Model not found: " + name)))
                .flatMap(existing -> {
                    if (existing.getSpec() == null) {
                        return Mono.error(
                                new ResponseStatusException(HttpStatus.BAD_REQUEST, "Model spec is required"));
                    }
                    return serializedModelWrite(
                            existing,
                            () -> client.fetch(AiModel.class, name)
                                    .switchIfEmpty(Mono.error(new ResponseStatusException(
                                            HttpStatus.NOT_FOUND, "Model not found: " + name)))
                                    .flatMap(latest -> {
                                        if (latest.getSpec().isEnabled() == enabled) {
                                            return Mono.just(latest);
                                        }
                                        latest.getSpec().setEnabled(enabled);
                                        return client.update(latest);
                                    }));
                });
    }

    Mono<Void> delete(String name) {
        return client.fetch(AiModel.class, name)
                .switchIfEmpty(
                        Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND, "Model not found: " + name)))
                .flatMap(client::delete)
                .then();
    }

    Mono<ModelBatchActionResponse> executeBatch(ModelBatchActionRequest request) {
        if (request == null || request.action() == null) {
            return Mono.error(new ResponseStatusException(HttpStatus.BAD_REQUEST, "action is required"));
        }
        var uniqueNames = new LinkedHashSet<String>();
        for (var raw : request.names()) {
            if (raw != null && !raw.isBlank()) {
                uniqueNames.add(raw.trim());
            }
        }
        if (uniqueNames.isEmpty()) {
            return Mono.error(
                    new ResponseStatusException(HttpStatus.BAD_REQUEST, "At least one model name is required"));
        }

        var succeeded = new ArrayList<String>();
        var failed = new ArrayList<ModelBatchActionResponse.ModelBatchFailureItem>();

        return Flux.fromIterable(uniqueNames)
                .concatMap(name -> applyBatchAction(request.action(), name)
                        .doOnSuccess(ignored -> succeeded.add(name))
                        .onErrorResume(error -> {
                            failed.add(new ModelBatchActionResponse.ModelBatchFailureItem(name, errorMessage(error)));
                            return Mono.empty();
                        }))
                .then(Mono.fromSupplier(() ->
                        new ModelBatchActionResponse(request.action(), List.copyOf(succeeded), List.copyOf(failed))));
    }

    private Mono<Void> applyBatchAction(ModelBatchAction action, String name) {
        return switch (action) {
            case ENABLE -> setEnabled(name, true).then();
            case DISABLE -> setEnabled(name, false).then();
            case DELETE -> delete(name);
        };
    }

    <T> Mono<T> serializedModelWrite(AiModel model, Supplier<Mono<T>> action) {
        var key = model.getSpec().getProviderName() + "\0" + model.getSpec().getModelId();
        return Mono.defer(() -> {
            var signal = Sinks.<Void>empty();
            var previous = modelWriteLocks.put(key, signal);
            var wait = previous == null ? Mono.<Void>empty() : previous.asMono().onErrorResume(error -> Mono.empty());
            return wait.then(Mono.defer(action)).doFinally(ignored -> {
                modelWriteLocks.remove(key, signal);
                signal.tryEmitEmpty();
            });
        });
    }

    Mono<Void> checkModelUniqueness(AiModel model, String excludeName) {
        var providerName = model.getSpec().getProviderName();
        var modelId = model.getSpec().getModelId();
        var listOptions = ListOptions.builder()
                .fieldQuery(Queries.and(
                        Queries.equal("spec.providerName", providerName), Queries.equal("spec.modelId", modelId)))
                .build();
        return client.listAll(AiModel.class, listOptions, Sort.unsorted())
                .filter(existing -> existing.getSpec() != null
                        && Objects.equals(providerName, existing.getSpec().getProviderName())
                        && Objects.equals(modelId, existing.getSpec().getModelId()))
                .filter(existing -> excludeName == null
                        || !excludeName.equals(existing.getMetadata().getName()))
                .next()
                .flatMap(existing -> Mono.<Void>error(new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "A model with providerName='" + providerName + "' and modelId='" + modelId
                                + "' already exists")))
                .switchIfEmpty(Mono.empty());
    }

    private Mono<AiModel> createWithGeneratedName(AiModel model, String providerName, String modelId, int attempt) {
        if (attempt >= MAX_NAME_GENERATION_ATTEMPTS) {
            return Mono.error(new ResponseStatusException(
                    HttpStatus.CONFLICT, "Could not generate a unique model resource name"));
        }
        var name = AiModelNameGenerator.generate(providerName, modelId, attempt);
        model.getMetadata().setName(name);
        return client.fetch(AiModel.class, name)
                .flatMap(existing -> createWithGeneratedName(model, providerName, modelId, attempt + 1))
                .switchIfEmpty(Mono.defer(() -> client.create(model)));
    }

    static String errorMessage(Throwable error) {
        if (error instanceof ResponseStatusException rse && rse.getReason() != null) {
            return rse.getReason();
        }
        return error.getMessage() != null
                ? error.getMessage()
                : error.getClass().getSimpleName();
    }
}
