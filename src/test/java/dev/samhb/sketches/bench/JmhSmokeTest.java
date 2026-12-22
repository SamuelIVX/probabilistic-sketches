package dev.samhb.sketches.bench;

import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.Collection;
import org.junit.jupiter.api.Test;
import org.openjdk.jmh.results.RunResult;
import org.openjdk.jmh.runner.Runner;
import org.openjdk.jmh.runner.RunnerException;
import org.openjdk.jmh.runner.options.Options;
import org.openjdk.jmh.runner.options.OptionsBuilder;
import org.openjdk.jmh.runner.options.TimeValue;

/** CI smoke test verifying every JMH benchmark compiles, initializes @State, and executes. */
class JmhSmokeTest {
    @Test
    void benchmarksCompileAndRunOneOp() throws RunnerException {
        Options opt =
                new OptionsBuilder()
                        .include(HllBenchmark.class.getSimpleName())
                        .include(TDigestBenchmark.class.getSimpleName())
                        .include(CuckooBenchmark.class.getSimpleName())
                        .include(BloomBenchmark.class.getSimpleName())
                        .include(CountingBloomBenchmark.class.getSimpleName())
                        .include(ExactBaselineBenchmark.class.getSimpleName())
                        .include(HashBenchmark.class.getSimpleName())
                        .param("p", "12")
                        .param("backend", "BYTE")
                        .param("compression", "50")
                        .param("loadFactor", "0.5")
                        .param("algorithm", "MURMUR3")
                        .warmupIterations(0)
                        .measurementIterations(1)
                        .measurementTime(TimeValue.milliseconds(10))
                        .forks(0)
                        .shouldFailOnError(true)
                        .build();
        Collection<RunResult> results = new Runner(opt).run();
        assertFalse(results.isEmpty());

        Options cmsOpt =
                new OptionsBuilder()
                        .include(CmsBenchmark.class.getSimpleName())
                        .param("backend", "LONG")
                        .param("variant", "PLAIN")
                        .warmupIterations(0)
                        .measurementIterations(1)
                        .measurementTime(TimeValue.milliseconds(10))
                        .forks(0)
                        .shouldFailOnError(true)
                        .build();
        Collection<RunResult> cmsResults = new Runner(cmsOpt).run();
        assertFalse(cmsResults.isEmpty());
    }
}
