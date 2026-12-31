package run.halo.aifoundation.endpoint;

import java.util.List;
import org.springframework.lang.Nullable;
import run.halo.aifoundation.provider.support.AdapterType;
import run.halo.aifoundation.provider.support.DiscoverySource;
import run.halo.aifoundation.provider.support.ModelType;

public record MissingLocalModelItem(
        String name,
        String modelId,
        String displayName,
        boolean enabled,
        ModelType modelType,
        @Nullable AdapterType adapterType,
        DiscoverySource discoverySource,
        boolean likelyManual,
        List<String> referencedDefaultSlots) {
    public MissingLocalModelItem {
        referencedDefaultSlots = referencedDefaultSlots == null ? List.of() : List.copyOf(referencedDefaultSlots);
    }
}
