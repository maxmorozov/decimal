package io.github.maxmorozov.decimal9;

import io.github.maxmorozov.schubfach.Schubfach;

/** Variants of Decimal9Converter.fromDouble() to be compared by FromDoubleBenchmark. All expect |v| < 2^63. */
public final class FromDoubleVariants {
    private static final long FIVE_POW_9 = 1_953_125L;
    private static final long HALF_ULP = 976_563L;

    private FromDoubleVariants() {}

    /** Baseline: always Schubfach + DecimalEncoder. */
    public static Decimal9 schubfach(double v) {
        DecimalEncoder encoder = new DecimalEncoder();
        return Schubfach.encodeDouble(v, encoder) == Schubfach.EncodingResult.NON_SPECIAL
                ? encoder.result()
                : new Decimal9(0, 0);
    }

    /** Direct rounding of the binary value, falls back to Schubfach near half a nano. */
    public static Decimal9 checked(double v) {
        // below 2^53 the shortest decimal of an integral double is that integer
        if (Math.abs(v) < 0x1p53 && (long) v == v) {
            return new Decimal9((long) v, 0);
        }
        long bits = Double.doubleToRawLongBits(v);
        int s = 1066 - ((int) (bits >>> 52) & 0x7FF);               // |v| * 10^9 = c * 5^9 / 2^s
        if (Integer.compareUnsigned(s - 22, 63 - 22) <= 0) {        // 2^-20 <= |v| < 2^22
            long c = (bits & ((1L << 52) - 1)) | (1L << 52);
            long lo = c * FIVE_POW_9;
            long hi = Math.multiplyHigh(c, FIVE_POW_9);
            long t = lo + (1L << (s - 1));
            hi += Long.compareUnsigned(t, lo) < 0 ? 1 : 0;
            long rest = t & ((1L << s) - 1);
            if (rest > HALF_ULP && rest < (1L << s) - HALF_ULP) {
                return split(bits, (t >>> s) | (hi << (64 - s)));
            }
        }
        return schubfach(v);
    }

    /** Direct rounding without the check: the threshold is 0.45 nano if half a nano is within half an ulp. */
    public static Decimal9 unchecked(double v) {
        // below 2^53 the shortest decimal of an integral double is that integer
        if (Math.abs(v) < 0x1p53 && (long) v == v) {
            return new Decimal9((long) v, 0);
        }
        long bits = Double.doubleToRawLongBits(v);
        int s = 1066 - ((int) (bits >>> 52) & 0x7FF);
        if (Integer.compareUnsigned(s - 22, 63 - 22) <= 0) {
            long c = (bits & ((1L << 52) - 1)) | (1L << 52);
            long lo = c * FIVE_POW_9;
            long hi = Math.multiplyHigh(c, FIVE_POW_9);
            long half = 1L << (s - 1);
            long t = lo + half + Math.min(HALF_ULP - 1, half / 10);
            hi += Long.compareUnsigned(t, lo) < 0 ? 1 : 0;
            return split(bits, (t >>> s) | (hi << (64 - s)));
        }
        return schubfach(v);
    }

    private static Decimal9 split(long bits, long totalNanos) {
        long units = totalNanos / 1_000_000_000L;
        long nanos = totalNanos - units * 1_000_000_000L;
        long sign = bits >> 63;
        return new Decimal9((units ^ sign) - sign, (int) ((nanos ^ sign) - sign));
    }
}
