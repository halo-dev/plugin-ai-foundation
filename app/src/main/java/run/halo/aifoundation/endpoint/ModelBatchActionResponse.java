package run.halo.aifoundation.endpoint;

import java.util.List;

public record ModelBatchActionResponse(
        ModelBatchAction action, List<String> succeeded, List<ModelBatchFailureItem> failed) {

    public ModelBatchActionResponse {
        succeeded = succeeded == null ? List.of() : List.copyOf(succeeded);
        failed = failed == null ? List.of() : List.copyOf(failed);
    }

    public record ModelBatchFailureItem(String name, String message) {}
}
