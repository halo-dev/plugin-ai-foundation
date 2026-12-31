package run.halo.aifoundation.endpoint;

import java.util.List;
import org.springframework.lang.Nullable;

public record ProviderModelsSyncResponse(
        String providerName,
        List<String> created,
        List<String> updated,
        List<String> enabled,
        List<String> disabled,
        List<String> deleted,
        List<ModelSyncSkippedItem> skipped,
        List<ModelSyncFailureItem> failed) {

    public ProviderModelsSyncResponse {
        created = created == null ? List.of() : List.copyOf(created);
        updated = updated == null ? List.of() : List.copyOf(updated);
        enabled = enabled == null ? List.of() : List.copyOf(enabled);
        disabled = disabled == null ? List.of() : List.copyOf(disabled);
        deleted = deleted == null ? List.of() : List.copyOf(deleted);
        skipped = skipped == null ? List.of() : List.copyOf(skipped);
        failed = failed == null ? List.of() : List.copyOf(failed);
    }

    public record ModelSyncSkippedItem(
            @Nullable String modelId, @Nullable String name, String action, String reason) {}

    public record ModelSyncFailureItem(
            @Nullable String modelId, @Nullable String name, String action, String message) {}
}
