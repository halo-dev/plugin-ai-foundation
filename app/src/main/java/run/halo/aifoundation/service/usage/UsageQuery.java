package run.halo.aifoundation.service.usage;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import run.halo.aifoundation.service.observation.UsageQuality;
import run.halo.aifoundation.service.observation.UsageStatus;

public record UsageQuery(
        Instant from,
        Instant to,
        String callerPlugin,
        String feature,
        String providerName,
        String modelName,
        String modelType,
        String operation,
        List<UsageStatus> statuses,
        UsageQuality usageQuality,
        UsageTrendResolution resolution,
        ZoneId timeZone) {

    public UsageQuery(
            Instant from,
            Instant to,
            String callerPlugin,
            String feature,
            String providerName,
            String modelName,
            String modelType,
            String operation,
            List<UsageStatus> statuses,
            UsageQuality usageQuality,
            UsageTrendResolution resolution) {
        this(
                from,
                to,
                callerPlugin,
                feature,
                providerName,
                modelName,
                modelType,
                operation,
                statuses,
                usageQuality,
                resolution,
                ZoneId.of("UTC"));
    }

    public UsageQuery {
        statuses = statuses == null || statuses.isEmpty() ? null : List.copyOf(statuses);
        timeZone = timeZone == null ? ZoneId.of("UTC") : timeZone;
        if (from == null) {
            throw new IllegalArgumentException("from must not be null");
        }
        if (to == null) {
            throw new IllegalArgumentException("to must not be null");
        }
        if (!from.isBefore(to)) {
            throw new IllegalArgumentException("from must be before to");
        }
    }

    public UsageTrendResolution effectiveResolution() {
        return resolution == null ? UsageTrendResolution.DAY : resolution;
    }
}
