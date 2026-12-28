package run.halo.aifoundation.endpoint;

import java.util.List;
import org.springframework.lang.Nullable;
import run.halo.aifoundation.catalog.ModelCatalogStatus;

public record ProviderModelDiscoveryResponse(
        String providerName,
        List<DiscoveredModelItem> models,
        ModelCatalogStatus catalog,
        List<MissingLocalModelItem> missingModels,
        @Nullable ModelDiscoverySyncSummary summary) {

    public ProviderModelDiscoveryResponse {
        models = models == null ? List.of() : List.copyOf(models);
        missingModels = missingModels == null ? List.of() : List.copyOf(missingModels);
    }

    public ProviderModelDiscoveryResponse(
            String providerName, List<DiscoveredModelItem> models, ModelCatalogStatus catalog) {
        this(
                providerName,
                models,
                catalog,
                List.of(),
                new ModelDiscoverySyncSummary(
                        models == null ? 0 : models.size(), models == null ? 0 : models.size(), 0, 0, 0, 0));
    }
}
