package run.halo.aifoundation.endpoint;

import java.util.List;

public record ModelBatchActionRequest(ModelBatchAction action, List<String> names) {
    public ModelBatchActionRequest {
        names = names == null ? List.of() : List.copyOf(names);
    }
}
