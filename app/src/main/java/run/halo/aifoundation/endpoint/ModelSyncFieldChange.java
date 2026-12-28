package run.halo.aifoundation.endpoint;

import org.springframework.lang.Nullable;

public record ModelSyncFieldChange(
        String field,
        @Nullable String localValue,
        @Nullable String discoveredValue,
        boolean protectedByManualOverride,
        ModelSyncChangeImpact impact) {}
