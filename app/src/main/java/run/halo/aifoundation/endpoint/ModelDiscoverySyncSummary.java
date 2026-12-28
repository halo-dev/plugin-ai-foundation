package run.halo.aifoundation.endpoint;

public record ModelDiscoverySyncSummary(
        int totalDiscovered,
        int newCount,
        int changedCount,
        int disabledLocalCount,
        int upToDateCount,
        int missingCount) {}
