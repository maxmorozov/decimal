package io.github.maxmorozov.decimal;

import io.github.maxmorozov.decimal9.Decimal9;
import io.github.maxmorozov.decimal9.FromDoubleVariants;
import org.openjdk.jmh.annotations.*;
import org.openjdk.jmh.infra.Blackhole;
import org.openjdk.jmh.runner.Runner;
import org.openjdk.jmh.runner.options.Options;
import org.openjdk.jmh.runner.options.OptionsBuilder;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Random;
import java.util.concurrent.TimeUnit;

/**
 * double -> Decimal9 benchmark. The score is ns per value, including the allocation of the result.
 * Half of the values are negative. Requires JDK 19+ (the reference check relies on Double.toString).
 * <p>
 * cents    : 2 decimals, below 10^6
 * rates    : 4..6 decimals, below 200 (FX rates and prices)
 * random   : full mantissa, uniform in [0; 10^6)
 * boundary : full mantissa in [2^21; 2^22), the check of the "checked" variant fails about half the time
 * integers : whole numbers below 10^6
 * large    : 2 decimals in [2^23; 2^43), all variants take the Schubfach path
 * bank     : the "bank" set of DoubleBenchmarkSupport converted to double
 * mixed    : random mix of all of the above
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(2)
@State(Scope.Thread)
@OperationsPerInvocation(FromDoubleBenchmark.N)
public class FromDoubleBenchmark {

    static final int N = 262144;

    private static final String[] BASE_KINDS = {"cents", "rates", "random", "boundary", "integers", "large", "bank"};

    @Param({"cents", "rates", "random", "boundary", "integers", "large", "bank", "mixed"})
    private String kind;

    private double[] data;

    @Setup
    public void setup() {
        Random rnd = new Random(42);
        data = new double[N];
        for (int i = 0; i < N; i++) {
            double v = next(kind, rnd);
            data[i] = rnd.nextBoolean() ? -v : v;

            // guard: do not measure a wrong implementation
            BigDecimal expected = new BigDecimal(Double.toString(data[i])).setScale(9, RoundingMode.HALF_UP);
            check(expected, FromDoubleVariants.schubfach(data[i]), data[i]);
            check(expected, FromDoubleVariants.checked(data[i]), data[i]);
            check(expected, FromDoubleVariants.unchecked(data[i]), data[i]);
        }
    }

    private static void check(BigDecimal expected, Decimal9 d, double v) {
        BigDecimal actual = BigDecimal.valueOf(d.units()).add(BigDecimal.valueOf(d.nanos(), 9));
        if (expected.compareTo(actual) != 0) {
            throw new IllegalStateException("Wrong result for " + v + ": " + d);
        }
    }

    private static double next(String kind, Random rnd) {
        return switch (kind) {
            case "cents" -> rnd.nextInt(100_000_000) / 100.0;
            case "rates" -> {
                int scale = (int) Math.pow(10, 4 + rnd.nextInt(3));
                yield rnd.nextInt(200 * scale) / (double) scale;
            }
            case "random" -> rnd.nextDouble() * 1e6;
            case "boundary" -> 0x1p21 * (1 + rnd.nextDouble());
            case "integers" -> rnd.nextInt(1_000_000);
            case "large" -> {
                long units = (1L << 23) + Math.floorMod(rnd.nextLong(), 1L << (24 + rnd.nextInt(19))) % ((1L << 43) - (1L << 23));
                yield (units * 100 + rnd.nextInt(100)) / 100.0;
            }
            case "bank" -> {
                long[] v = DoubleBenchmarkSupport.next("bank", rnd);
                yield v[0] + v[1] / 1e9;
            }
            case "mixed" -> next(BASE_KINDS[rnd.nextInt(BASE_KINDS.length)], rnd);
            default -> throw new IllegalArgumentException(kind);
        };
    }

    @Benchmark
    public void schubfach(Blackhole blackhole) {
        for (double v : data) {
            blackhole.consume(FromDoubleVariants.schubfach(v));
        }
    }

    @Benchmark
    public void checked(Blackhole blackhole) {
        for (double v : data) {
            blackhole.consume(FromDoubleVariants.checked(v));
        }
    }

    @Benchmark
    public void unchecked(Blackhole blackhole) {
        for (double v : data) {
            blackhole.consume(FromDoubleVariants.unchecked(v));
        }
    }

    public static void main(String[] args) throws Exception {
        Options opt = new OptionsBuilder()
                .include(FromDoubleBenchmark.class.getSimpleName())
                .build();
        new Runner(opt).run();
    }
}
