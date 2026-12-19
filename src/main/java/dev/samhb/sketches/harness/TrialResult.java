package dev.samhb.sketches.harness;

/** Uniform result record emitted by all experimental sweeps. */
public record TrialResult(
        String sketch,
        String config,
        long seed,
        int trial,
        double predictedError,
        double measuredError,
        double failureLoad,
        long sizeBytes,
        long exactSizeBytes,
        long opsCount,
        double wallClockNanos,
        double exactWallClockNanos) {

    /** Canonical CSV header shared by all four sweeps. */
    public static final String[] CSV_COLUMNS = {
        "sketch",
        "config",
        "seed",
        "trial",
        "predicted_error",
        "measured_error",
        "failure_load",
        "size_bytes",
        "exact_size_bytes",
        "ops_count",
        "wallclock_ns",
        "exact_wallclock_ns"
    };

    /** Returns the record fields in {@link #CSV_COLUMNS} order. */
    public Object[] toCsvRow() {
        return new Object[] {
            sketch,
            config,
            seed,
            trial,
            predictedError,
            measuredError,
            failureLoad,
            sizeBytes,
            exactSizeBytes,
            opsCount,
            wallClockNanos,
            exactWallClockNanos
        };
    }
}
