package io.explainit.scan;

public final class ProjectScanSummary {

    private final int discoveredCount;
    private final int analyzableCount;
    private final int succeededCount;
    private final int partialCount;
    private final int failedCount;
    private final int skippedCount;
    private final int containerCount;

    public ProjectScanSummary(
        int discoveredCount,
        int analyzableCount,
        int succeededCount,
        int partialCount,
        int failedCount,
        int skippedCount,
        int containerCount
    ) {
        this.discoveredCount = discoveredCount;
        this.analyzableCount = analyzableCount;
        this.succeededCount = succeededCount;
        this.partialCount = partialCount;
        this.failedCount = failedCount;
        this.skippedCount = skippedCount;
        this.containerCount = containerCount;
    }

    public int getDiscoveredCount() {
        return discoveredCount;
    }

    public int getAnalyzableCount() {
        return analyzableCount;
    }

    public int getSucceededCount() {
        return succeededCount;
    }

    public int getPartialCount() {
        return partialCount;
    }

    public int getFailedCount() {
        return failedCount;
    }

    public int getSkippedCount() {
        return skippedCount;
    }

    public int getContainerCount() {
        return containerCount;
    }
}
