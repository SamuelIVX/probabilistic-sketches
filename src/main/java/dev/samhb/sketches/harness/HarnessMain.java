package dev.samhb.sketches.harness;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/** CLI entry point running experimental sweeps single-threaded and writing {@code results/<sketch>.csv}. */
public final class HarnessMain {
    private static final Set<String> ALL_SWEEPS = Set.of("hll", "cms", "cuckoo", "bloom", "tdigest");

    /** Parsed CLI configuration for {@link HarnessMain}. */
    public record Config(
            Path outputDir, long baseSeed, Integer maxTrials, Long maxN, Set<String> sweeps) {
        public Config {
            Objects.requireNonNull(outputDir, "outputDir must not be null");
            Objects.requireNonNull(sweeps, "sweeps must not be null");
            if (maxTrials != null && maxTrials <= 0) {
                throw new IllegalArgumentException("trials must be positive: " + maxTrials);
            }
            if (maxN != null && maxN <= 0L) {
                throw new IllegalArgumentException("max-n must be positive: " + maxN);
            }
            if (sweeps.isEmpty()) {
                throw new IllegalArgumentException("sweeps must not be empty");
            }
            for (String sweep : sweeps) {
                if (!ALL_SWEEPS.contains(sweep)) {
                    throw new IllegalArgumentException("unknown sweep: " + sweep);
                }
            }
            sweeps = Set.copyOf(sweeps);
        }
    }

    private HarnessMain() {}

    /**
     * Runs all configured sweeps into {@code outputDir} with default Spec 06 parameters.
     *
     * @param outputDir destination directory for CSVs
     * @param baseSeed deterministic base seed
     */
    public static void runAll(Path outputDir, long baseSeed) {
        run(new Config(outputDir, baseSeed, null, null, ALL_SWEEPS));
    }

    /**
     * Runs selected sweeps single-threaded using {@code config}.
     *
     * @param config parsed harness configuration
     */
    public static void run(Config config) {
        Objects.requireNonNull(config, "config must not be null");
        List<Sweep> sweeps = buildSweeps(config);
        for (Sweep sweep : sweeps) {
            Path outPath = config.outputDir().resolve(sweep.name() + ".csv");
            try (CsvWriter writer = new CsvWriter(outPath)) {
                writer.header(TrialResult.CSV_COLUMNS);
                sweep.run(writer);
            }
        }
    }

    /**
     * Parses positional {@code [outputDir] [baseSeed]} and optional named flags
     * ({@code --out}, {@code --seed}, {@code --trials}, {@code --max-n}, {@code --sweeps}).
     * {@code --max-n} caps HLL, CMS, and t-digest workloads; Cuckoo and Bloom retain their fixed
     * table capacity ({@code 16_384}) and query count ({@code 50_000}).
     *
     * @param args CLI arguments
     * @return validated {@link Config}
     */
    public static Config parseArgs(String[] args) {
        Objects.requireNonNull(args, "args must not be null");
        Path out = Path.of("results");
        long seed = 42L;
        Integer maxTrials = null;
        Long maxN = null;
        Set<String> sweeps = ALL_SWEEPS;
        List<String> positional = new ArrayList<>();

        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (arg.startsWith("--")) {
                if (i + 1 >= args.length) {
                    throw new IllegalArgumentException("missing value for flag: " + arg);
                }
                String value = args[++i];
                switch (arg) {
                    case "--out" -> out = Path.of(value);
                    case "--seed" -> seed = Long.parseLong(value);
                    case "--trials" -> maxTrials = Integer.parseInt(value);
                    case "--max-n" -> maxN = Long.parseLong(value);
                    case "--sweeps" -> sweeps = parseSweeps(value);
                    default -> throw new IllegalArgumentException("unknown flag: " + arg);
                }
            } else {
                positional.add(arg);
            }
        }
        if (positional.size() > 2) {
            throw new IllegalArgumentException("expected at most 2 positional args: [outputDir] [baseSeed]");
        }
        if (!positional.isEmpty()) {
            out = Path.of(positional.getFirst());
        }
        if (positional.size() >= 2) {
            seed = Long.parseLong(positional.get(1));
        }
        return new Config(out, seed, maxTrials, maxN, sweeps);
    }

    private static Set<String> parseSweeps(String csv) {
        Set<String> selected = new LinkedHashSet<>();
        for (String part : csv.split(",")) {
            String name = part.trim().toLowerCase(Locale.ROOT);
            if (!name.isEmpty()) {
                if (!ALL_SWEEPS.contains(name)) {
                    throw new IllegalArgumentException("unknown sweep: " + name);
                }
                selected.add(name);
            }
        }
        if (selected.isEmpty()) {
            throw new IllegalArgumentException("sweeps must not be empty");
        }
        return selected;
    }

    private static List<Sweep> buildSweeps(Config config) {
        List<Sweep> list = new ArrayList<>();
        long seed = config.baseSeed();
        if (config.sweeps().contains("hll")) {
            long[] cards =
                    config.maxN() == null
                            ? HllSweep.CARDINALITIES
                            : Arrays.stream(HllSweep.CARDINALITIES)
                                    .filter(c -> c <= config.maxN())
                                    .toArray();
            if (cards.length == 0) {
                cards = new long[] {config.maxN()};
            }
            int trials = config.maxTrials() == null ? HllSweep.DEFAULT_TRIALS : config.maxTrials();
            list.add(new HllSweep(seed, HllSweep.P_VALUES, cards, trials));
        }
        if (config.sweeps().contains("cms")) {
            long n =
                    config.maxN() == null
                            ? CmsSweep.DEFAULT_N
                            : Math.min(CmsSweep.DEFAULT_N, config.maxN());
            int trials = config.maxTrials() == null ? CmsSweep.DEFAULT_TRIALS : config.maxTrials();
            list.add(new CmsSweep(seed, CmsSweep.EPS, CmsSweep.DELTA, CmsSweep.THETA, n, trials));
        }
        if (config.sweeps().contains("cuckoo")) {
            int trials =
                    config.maxTrials() == null ? CuckooSweep.DEFAULT_TRIALS : config.maxTrials();
            list.add(new CuckooSweep(seed, CuckooSweep.F_VALUES, 16_384L, 50_000L, trials));
        }
        if (config.sweeps().contains("bloom")) {
            int trials =
                    config.maxTrials() == null ? BloomSweep.DEFAULT_TRIALS : config.maxTrials();
            list.add(
                    new BloomSweep(
                            seed,
                            BloomSweep.FP_TARGETS,
                            BloomSweep.DEFAULT_CAPACITY,
                            BloomSweep.DEFAULT_QUERY_COUNT,
                            trials));
        }
        if (config.sweeps().contains("tdigest")) {
            long n =
                    config.maxN() == null
                            ? TDigestSweep.DEFAULT_N
                            : Math.min(TDigestSweep.DEFAULT_N, config.maxN());
            int trials =
                    config.maxTrials() == null ? TDigestSweep.DEFAULT_TRIALS : config.maxTrials();
            list.add(
                    new TDigestSweep(
                            seed, TDigestSweep.COMPRESSION, TDigestSweep.DISTS, n, trials));
        }
        return list;
    }

    /**
     * Entry point: {@code HarnessMain [outputDir] [baseSeed] [--out dir] [--seed s] [--trials t] [--max-n n] [--sweeps list]}.
     *
     * @param args CLI arguments
     */
    public static void main(String[] args) {
        run(parseArgs(args));
    }
}
