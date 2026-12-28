package run.halo.aifoundation.endpoint;

import java.util.List;
import org.springframework.lang.Nullable;
import run.halo.aifoundation.provider.support.AdapterType;
import run.halo.aifoundation.provider.support.DiscoverySource;
import run.halo.aifoundation.provider.support.ModelType;

public record LocalModelSummary(
        String name,
        String displayName,
        boolean enabled,
        ModelType modelType,
        @Nullable AdapterType adapterType,
        DiscoverySource discoverySource,
        List<String> manualCapabilityDomains) {
    public LocalModelSummary {
        manualCapabilityDomains = manualCapabilityDomains == null ? List.of() : List.copyOf(manualCapabilityDomains);
    }
}
