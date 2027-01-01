package io.github.maxmorozov.decimal9;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Tests Decimal9Converter.toDouble() against the reference BigDecimal.doubleValue(). Test values are built as
 * W = units * 10^9 + nanos, and each one is checked with both signs.
 *
 * <p>The algorithm depends on the magnitude of units:
 * <ul>
 *   <li>nanos == 0: plain conversion of units;
 *   <li>|units| <= 9_007_198: a single division (Clinger);
 *   <li>|units| < 2^53: binary fixed point with a sticky bit, set if nanos / 10^9 is an infinite binary fraction;
 *   <li>|units| >= 2^53: the same, but the sticky bit is always set.
 * </ul>
 */
class DecimalConverterRoundingTest {

    private static final BigInteger E9 = BigInteger.valueOf(1_000_000_000L);
    private static final BigInteger D = BigInteger.valueOf(1_953_125L); // 5^9
    private static final BigInteger MAX_W = BigInteger.valueOf(Long.MAX_VALUE)
            .multiply(E9)
            .add(BigInteger.valueOf(999_999_999L)); // units = MAX, nanos = 999999999

    private static final long SEED = 0x5EEDL;
    private static final int PER_BIT_LENGTH = 5_000;

    // ------------------------------------------------------------------ core check

    /**
     * Checks W * 10^-9 with both signs (zero only once). Values outside the {@link Decimal9} range are
     * skipped.
     */
    private static void check(BigInteger w) {
        if (w.signum() < 0 || w.compareTo(MAX_W) > 0) {
            return;
        }

        BigInteger[] qr = w.divideAndRemainder(E9);
        long units = qr[0].longValueExact();
        int nanos = qr[1].intValueExact();
        String ctx = String.format("units=%d nanos=%09d", units, nanos);

        BigDecimal exact = new BigDecimal(w).movePointLeft(9);
        double expD = exact.doubleValue();

        for (boolean neg : getSigns(units, nanos)) {
            Decimal9 d = makeDecimal(neg, units, nanos);
            double ed = neg ? -expD : expD;
            assertEquals(
                    Double.doubleToRawLongBits(ed),
                    Double.doubleToRawLongBits(Decimal9Converter.toDouble(d)),
                    () -> "toDouble neg=" + neg + " " + ctx);
        }
    }

    private static boolean[] getSigns(long units, long nanos) {
        if (units == 0 && nanos == 0) {
            return new boolean[] {false};
        }
        return new boolean[] {false, true};
    }

    private static Decimal9 makeDecimal(boolean neg, long units, int nanos) {
        return new Decimal9(neg ? -units : units, neg ? -nanos : nanos);
    }

    private static BigInteger pow2(int k) {
        return BigInteger.ONE.shiftLeft(k);
    }

    private static void check(long units, long nanos) {
        check(BigInteger.valueOf(units).multiply(E9).add(BigInteger.valueOf(nanos)));
    }

    /** A random number with exactly `bits` bits, 1 <= bits <= 63. */
    private static long randomWithBitLength(Random rnd, int bits) {
        long high = 1L << (bits - 1);
        return high | (rnd.nextLong() & (high - 1));
    }

    // ------------------------------------------------------------------ tests

    /** Random values for each bit length of units: every shift k of the fixed point path and both sides of 2^53. */
    @Test
    void randomByUnitsBitLength() {
        Random rnd = new Random(SEED);
        check(0, 0);
        for (int i = 0; i < PER_BIT_LENGTH; i++) {
            check(0, rnd.nextInt(1_000_000_000));
        }
        for (int bits = 1; bits <= 63; bits++) {
            for (int i = 0; i < PER_BIT_LENGTH; i++) {
                check(randomWithBitLength(rnd, bits), rnd.nextInt(1_000_000_000));
            }
        }
    }

    /** units = 2^b + {-2..2}: the shift k and the ulp of the result change here. */
    @Test
    void powerOfTwoUnits() {
        long[] nanos = {0, 1, 1_953_125, 500_000_000, 999_999_999};
        for (int b = 1; b <= 62; b++) {
            for (int delta = -2; delta <= 2; delta++) {
                for (long n : nanos) {
                    check((1L << b) + delta, n);
                }
            }
        }
    }

    /** units around the limits between the branches of toDouble(), with every fraction exact in binary. */
    @Test
    void branchBoundaries() {
        long[] limits = {9_007_198L, 1L << 53, 1L << 54, 1L << 62, Long.MAX_VALUE};
        for (long limit : limits) {
            for (int delta = -2; delta <= 2; delta++) {
                // BigInteger: limit + delta may exceed Long.MAX_VALUE, check() skips such values
                BigInteger base = BigInteger.valueOf(limit).add(BigInteger.valueOf(delta)).multiply(E9);
                check(base); // nanos == 0
                check(base.add(BigInteger.ONE));
                check(base.add(BigInteger.valueOf(999_999_999L)));
                for (int j = 1; j < 512; j++) {
                    BigInteger dyadic = base.add(D.multiply(BigInteger.valueOf(j))); // nanos = j * 5^9
                    check(dyadic.subtract(BigInteger.ONE));
                    check(dyadic);
                    check(dyadic.add(BigInteger.ONE));
                }
            }
        }
    }

    /**
     * For units >= 2^53 the midpoints between doubles are integers. With units at a midpoint, any non-zero nanos must
     * round up; with units one below, any nanos must round down.
     */
    @Test
    void unitsAtMidpoint() {
        Random rnd = new Random(SEED + 7);
        long[] nanos = {1, 1_953_125L, 500_000_000L, 999_999_999L};
        for (int bits = 54; bits <= 63; bits++) {
            int shift = bits - 53; // ulp = 2^shift
            for (long m : mantissas(rnd)) {
                BigInteger midpoint = BigInteger.valueOf(m).shiftLeft(shift).add(pow2(shift - 1));
                for (BigInteger units : new BigInteger[] {midpoint.subtract(BigInteger.ONE), midpoint}) {
                    check(units.multiply(E9));
                    for (long n : nanos) {
                        check(units.multiply(E9).add(BigInteger.valueOf(n)));
                    }
                }
            }
        }
    }

    /**
     * For units below 2^43 a midpoint between doubles has more than 9 fractional digits. The closest decimals below and
     * above it are the hardest inputs for the fixed point path: only the sticky bit and the last kept bits tell them
     * apart from a tie.
     */
    @Test
    void nanosNextToMidpoint() {
        Random rnd = new Random(SEED + 8);
        for (int bits = 24; bits <= 53; bits++) {
            for (int i = 0; i < PER_BIT_LENGTH; i++) {
                double x = randomWithBitLength(rnd, bits) + rnd.nextDouble();
                BigDecimal midpoint = new BigDecimal(x).add(new BigDecimal(Math.ulp(x)).divide(BigDecimal.valueOf(2)));
                BigInteger below = midpoint.movePointRight(9).toBigInteger();
                check(below);
                check(below.add(BigInteger.ONE));
            }
        }
    }

    /**
     * Exact ties: W / 10^9 = q / 2^9 with q = (2m+1) * 2^(drop-1) and a 53-bit m, so the parity of m decides. Such ties
     * exist only for units >= 2^43. The neighbors of each tie must round away from it.
     */
    @Test
    void doubleTies() {
        Random rnd = new Random(SEED + 2);
        for (int drop = 1; drop <= 19; drop++) {
            for (long m : mantissas(rnd)) {
                tieFamily(m, drop);
            }
        }
    }

    /** Carry when rounding up: the value is at or just below a power of two, so the mantissa may overflow. */
    @Test
    void roundingCarry() {
        long[] extras = {-1, 0, 1, 1_953_124};
        for (int k = 2; k <= 72; k++) {
            BigInteger base = pow2(k);
            for (long dq : new long[] {-2, -1, 0, 1}) {
                BigInteger q = base.add(BigInteger.valueOf(dq));
                for (long extra : extras) {
                    check(q.multiply(D).add(BigInteger.valueOf(extra)));
                }
            }
        }
    }

    /** Hand-checked examples with a known result. */
    @Test
    void documentedTies() {
        // ulp is 2^-8 here, 1_953_125 nanos = 2^-9: tie, the lower neighbor is even
        assertEquals(0x1p44, Decimal9Converter.toDouble(makeDecimal(false, 17592186044416L, 1_953_125)));
        // tie, the upper neighbor is even
        assertEquals(0x1p44 + 0x1p-7, Decimal9Converter.toDouble(makeDecimal(false, 17592186044416L, 5_859_375)));
        // 1 nano above the first tie -> up, due to the sticky bit
        assertEquals(0x1p44 + 0x1p-8, Decimal9Converter.toDouble(makeDecimal(false, 17592186044416L, 1_953_126)));
        // 1 nano above the second tie -> up
        assertEquals(0x1p44 + 0x1p-7, Decimal9Converter.toDouble(makeDecimal(false, 17592186044416L, 5_859_376)));
        // sign
        assertEquals(-0x1p44, Decimal9Converter.toDouble(makeDecimal(true, 17592186044416L, 1_953_125)));
    }

    /** nanos == 0 takes an early return; a few nanos more take the regular paths. */
    @Test
    void integerAmounts() {
        Random rnd = new Random(SEED + 5);
        for (int i = 0; i < 200_000; i++) {
            long units = rnd.nextLong() >>> (1 + rnd.nextInt(63));
            check(BigInteger.valueOf(units).multiply(E9));
            check(BigInteger.valueOf(units).multiply(E9).add(BigInteger.valueOf(rnd.nextInt(1000)))); // nearby
        }
    }

    @Test
    void extremes() {
        check(MAX_W); // units = Long.MAX_VALUE, nanos = 999_999_999
        check(MAX_W.subtract(BigInteger.ONE));
        check(0, 1);
        check(0, 999_999_999);
    }

    // ------------------------------------------------------------------ helpers

    /** 53-bit mantissas: boundary (even/odd) and random values. */
    private static long[] mantissas(Random rnd) {
        long lo = 1L << 52;
        long hi = 1L << 53;
        long[] r = new long[24];
        r[0] = lo; // even
        r[1] = lo + 1; // odd
        r[2] = hi - 2; // even
        r[3] = hi - 1; // odd; rounding up produces a carry
        for (int i = 4; i < r.length; i++) {
            r[i] = lo + Math.floorMod(rnd.nextLong(), lo);
        }
        return r;
    }

    /** q = (2m+1) * 2^(drop-1), W = 5^9 * q + extra, plus exact neighbors q +- 1. */
    private static void tieFamily(long m, int drop) {
        BigInteger q = BigInteger.valueOf(m).shiftLeft(drop).or(pow2(drop - 1));
        for (long extra : new long[] {-1, 0, 1, 1_953_124, 1_953_126}) {
            check(q.multiply(D).add(BigInteger.valueOf(extra)));
        }
        check(q.subtract(BigInteger.ONE).multiply(D));
        check(q.add(BigInteger.ONE).multiply(D));
    }
}
