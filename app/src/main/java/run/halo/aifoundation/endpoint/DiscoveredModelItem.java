package run.halo.aifoundation.endpoint;

import java.util.List;
import org.springframework.lang.Nullable;
import run.halo.aifoundation.capability.ModelCapabilities;
import run.halo.aifoundation.capability.ModelCapabilitySources;
import run.halo.aifoundation.catalog.ModelCatalogMatch;
import run.halo.aifoundation.extension.ModelParameterProfile;
import run.halo.aifoundation.provider.support.AdapterType;
import run.halo.aifoundation.provider.support.DiscoveryConfidence;
import run.halo.aifoundation.provider.support.DiscoverySource;
import run.halo.aifoundation.provider.support.ModelFeature;
import run.halo.aifoundation.provider.support.ModelType;

public record DiscoveredModelItem(
        String modelId,
        String displayName,
        String name,
        ModelType modelType,
        List<ModelFeature> features,
        DiscoverySource source,
        DiscoveryConfidence confidence,
        @Nullable AdapterType adapterType,
        @Nullable ModelCapabilities capabilities,
        @Nullable ModelCapabilitySources capabilitySources,
        @Nullable ModelCatalogMatch catalogMatch,
        @Nullable ModelParameterProfile catalogParameters,
        @Nullable ModelSyncStatus syncStatus,
        @Nullable LocalModelSummary localModel,
        List<ModelSyncFieldChange> changes,
        @Nullable ModelSyncAction recommendedAction) {

    public DiscoveredModelItem {
        features = features == null ? List.of() : List.copyOf(features);
        changes = changes == null ? List.of() : List.copyOf(changes);
    }

    public DiscoveredModelItem(
            String modelId,
            String displayName,
            String name,
            ModelType modelType,
            List<ModelFeature> features,
            DiscoverySource source,
            DiscoveryConfidence confidence,
            @Nullable AdapterType adapterType,
            @Nullable ModelCapabilities capabilities,
            @Nullable ModelCapabilitySources capabilitySources,
            @Nullable ModelCatalogMatch catalogMatch,
            @Nullable ModelParameterProfile catalogParameters) {
        this(
                modelId,
                displayName,
                name,
                modelType,
                features,
                source,
                confidence,
                adapterType,
                capabilities,
                capabilitySources,
                catalogMatch,
                catalogParameters,
                ModelSyncStatus.NEW,
                null,
                List.of(),
                ModelSyncAction.CREATE);
    }
}
