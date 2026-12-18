package dev.samhb.sketches.harness;

/** One experimental sweep: a cartesian product of parameter axes run for {@code trials} seeded runs. */
public interface Sweep {
    /**
     * Short identifier for this sweep (also used in output filenames).
     *
     * @return sweep name
     */
    String name();

    /**
     * Number of independent seeded trials per configuration cell.
     *
     * @return trial count (&gt; 0)
     */
    int trials();

    /**
     * Executes the sweep and writes one row per measurement to {@code out}.
     *
     * @param out non-null CSV writer positioned after the header row
     */
    void run(CsvWriter out);
}
