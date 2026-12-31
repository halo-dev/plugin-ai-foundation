package run.halo.aifoundation.endpoint;

import java.util.List;
import org.springframework.lang.Nullable;
import run.halo.aifoundation.extension.ModelParameterConstraints;
import run.halo.aifoundation.provider.support.AdapterType;
import run.halo.aifoundation.provider.support.ModelFeature;
import run.halo.aifoundation.provider.support.ModelType;

public record ProviderModelsSyncRequest(
        List<ModelSyncCreateItem> create,
        List<ModelSyncUpdateItem> update,
        List<String> enableNames,
        List<String> disableNames,
        List<String> deleteNames) {

    public ProviderModelsSyncRequest {
        create = create == null ? List.of() : List.copyOf(create);
        update = update == null ? List.of() : List.copyOf(update);
        enableNames = enableNames == null ? List.of() : List.copyOf(enableNames);
        disableNames = disableNames == null ? List.of() : List.copyOf(disableNames);
        deleteNames = deleteNames == null ? List.of() : List.copyOf(deleteNames);
    }

    public record ModelSyncCreateItem(
            String modelId,
            @Nullable String displayName,
            @Nullable ModelType modelType,
            @Nullable AdapterType adapterType,
            @Nullable List<ModelFeature> features,
            @Nullable ModelParameterConstraints parameterConstraints) {}

    public record ModelSyncUpdateItem(
            String name,
            String modelId,
            boolean syncDisplayName,
            boolean overwriteManualCapabilities,
            boolean syncStructure) {}
}
