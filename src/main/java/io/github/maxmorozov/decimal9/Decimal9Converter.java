package io.github.maxmorozov.decimal9;

import io.github.maxmorozov.schubfach.Schubfach;
import io.github.maxmorozov.schubfach.Schubfach.EncodingResult;

public final class Decimal9Converter {
    private static final int NANOS_PER_UNIT = 1_000_000_000;

    // Every finite double below 2^63 renders to at most Long.MAX_VALUE units; 2^63 renders as 9.223372036854776E18.
    private static final double MAX_ABS_EXCLUSIVE = 0x1p63;

    // 5^9. Since 10^9 = 2^9 * 5^9, it is the only part of 10^9 that can make nanos / 10^9 an infinite binary fraction.
    private static final long FIVE_POW_9 = 1_953_125L;

    // ceil(2^92 / 10^9): multiplying by this constant replaces the division by 10^9.
    private static final long INV_NANOS = 4_951_760_157_141_521_100L;

    // The largest |units| for which |units * 10^9 + nanos| is always below 2^53, i.e. exact in double.
    private static final long MAX_EXACT_UNITS = 9_007_198L;

    private Decimal9Converter() {}

    /**
     * Converts a {@code double} to a {@link Decimal9}: the shortest decimal that uniquely identifies {@code v}, rounded
     * half-up to 9 fractional digits. Values below half a nano in magnitude become zero, losing the sign.
     *
     * @param v the value to convert
     * @return the {@link Decimal9} representation of {@code v}
     * @throws IllegalArgumentException if {@code v} is NaN, infinite, or its magnitude is at least 2^63
     */
    public static Decimal9 fromDouble(double v) {
        // NaN is handled by Schubfach and rejected in getDecimal().
        if (Math.abs(v) >= MAX_ABS_EXCLUSIVE) {
            throw new IllegalArgumentException("Value is not representable as Decimal: " + v);
        }

        // below 2^53 the shortest decimal of an integral double is that integer
        if (Math.abs(v) < 0x1p53 && (long) v == v) {
            return new Decimal9((long) v, 0);
        }

        long bits = Double.doubleToRawLongBits(v);
        // |v| * 10^9 = c * 5^9 / 2^s
        int s = 1066 - ((int) (bits >>> 52) & 0x7FF);
        // s в [22, 63]  <=>  2^-20 <= |v| < 2^22
        if (Integer.compareUnsigned(s - 22, 63 - 22) <= 0) {   // 2^-20 <= |v| < 2^22
            long c = (bits & ((1L << 52) - 1)) | (1L << 52);
            long lo = c * FIVE_POW_9;
            long hi = Math.multiplyHigh(c, FIVE_POW_9);
            long half = 1L << (s - 1);
            // round up from 0.45 nano if the half-nano point is within half an ulp of v, otherwise from 0.5
            long t = lo + half + Math.min(976_562L, half / 10);
            hi += Long.compareUnsigned(t, lo) < 0 ? 1 : 0;
            long total = (t >>> s) | (hi << (64 - s));
            long units = total / NANOS_PER_UNIT;
            long nanos = total - units * NANOS_PER_UNIT;
            long sign = bits >> 63;
            return new Decimal9(flipSign(units, sign), (int) flipSign(nanos, sign));
        }
        
        DecimalEncoder encoder = new DecimalEncoder();

        EncodingResult type = Schubfach.encodeDouble(v, encoder);
        return getDecimal(encoder, type);
    }

    /**
     * Converts a {@link Decimal9} to the nearest {@code double} (round-half-even).
     *
     * @param value the {@link Decimal9} value to convert
     * @return the double representation of the {@link Decimal9} value
     */
    public static double toDouble(Decimal9 value) {
        long units = value.units();
        long nanos = value.nanos();

        // Integers: the built-in conversion already rounds half-even.
        // Long.MIN_VALUE also goes here: its magnitude does not fit into a positive long, and at this size
        // the nanos are too small to change the result.
        if (nanos == 0 || units == Long.MIN_VALUE) {
            return units;
        }

        // Small values (W. D. Clinger, "How to read floating point numbers accurately", 1990).
        // Both units * 10^9 + nanos and 10^9 are exact in double, so a single division rounds correctly.
        // The unsigned comparison is a one-branch form of -MAX_EXACT_UNITS <= units <= MAX_EXACT_UNITS.
        if (Long.compareUnsigned(units + MAX_EXACT_UNITS, 2 * MAX_EXACT_UNITS) <= 0) {
            return (units * NANOS_PER_UNIT + nanos) / 1e9;
        }

        // General path. Round the magnitude and restore the sign at the end.
        long sign = units >> 63;                // 0 or -1; |units| is large here, so it defines the sign
        long m = flipSign(units, sign);         // |units|, in (MAX_EXACT_UNITS, 2^63)
        long n = flipSign(nanos, sign);         // |nanos|, in [1, 10^9)

        // The idea: write m + n / 10^9 as a binary fixed point number x * 2^-k, where x is a 63-bit integer,
        // and let the (double) x conversion do the rounding.
        //
        //   bit 63   bit 62 ............ bit k   bit k-1 ......... bit 0
        //     0      |<------- m ------->|       |<- n / 10^9 (k bits) ->|
        //
        // k is chosen to put the highest bit of m at bit 62. m > 2^23, so k is in [0, 39].
        int k = Long.numberOfLeadingZeros(m) - 1;

        // Approximate y = floor(n * 2^61 / 10^9) via fixed-point multiplication:
        //   (n << 33) * ceil(2^92 / 10^9) / 2^64 = n * 2^61 / 10^9 + eps
        // Since ceil(2^92 / 10^9) - 2^92 / 10^9 < 0.41 and n < 2^30, we have 0 < eps < 0.19.
        // Taking floor() therefore yields either the exact value or exact + 1.
        long y = Math.multiplyHigh(n << 33, INV_NANOS);
        // Shift right by (61 - k) >= 22 bits to keep the top k bits; the +1 error never carries this far.
        // Because fraction is truncated (floor), it is strictly less than 2^k and never overflows into m;
        // any carry into m happens only later if (double) x rounds the 53-bit significand up.
        long fraction = y >>> (61 - k);

        // Why a single sticky bit at bit 0 is sufficient for exact rounding:
        //   (double) x drops the low 10 bits (R = x & 0x3FF, in [0, 1023]), while the truncated tail
        //   beyond bit k (i.e., beyond bit 0 of x) satisfies 0 <= f < 1.
        //   - If R < 512 (bit 9 is 0): R + f < 512, strictly below half -> always rounds down.
        //   - If R > 512 (bit 9 is 1 and bits 8..0 != 0): R + f > 512 -> always rounds up.
        //   - If R == 512 (exact midpoint 0b10_0000_0000): even a single '1' bit arbitrarily far beyond
        //     the k-th fractional bit makes f > 0, turning a tie (R + f == 512, round-half-even) into
        //     R + f > 512 (must round up). Setting bit 0 turns R = 512 into 513 > 512 without affecting
        //     any R != 512 case.
        //
        // How we detect non-zero bits beyond bit k without computing infinite binary digits:
        //   Case m < 2^53 (k >= 10):
        //     10^9 = 2^9 * 5^9, so n / 10^9 terminates in binary (at most 9 bits, fitting completely
        //     inside k >= 10 bits with f == 0) iff n is divisible by 5^9. Otherwise the binary expansion
        //     is infinite and periodic, guaranteeing '1' bits beyond bit k (f > 0).
        //
        //   Case m >= 2^53 (k <= 9): sticky is ALWAYS 1.
        //     Here the spacing between adjacent doubles is at least 2, so midpoints are integers.
        //     Since n > 0, the exact value lies strictly in (m, m + 1) and is never a midpoint tie;
        //     forcing bit 0 to 1 keeps x inside (m, m + 1) (even at k = 0, where m | 1 replaces even m with m + 1).
        long t = (n % FIVE_POW_9) | (m >>> 53);
        long sticky = (t | -t) >>> 63;          // t != 0 ? 1 : 0, without a branch

        long x = (m << k) | fraction | sticky;  // in [2^62, 2^63)

        // The only rounding step (half-even) is (double) x. Multiplication by 2^-k is exact
        // and is done by subtracting k from the exponent field (bits 52..62) of the double.
        // The result stays normal (x >= 2^62, k <= 39), so the field cannot underflow.
        long absBits = Double.doubleToRawLongBits((double) x) - ((long) k << 52);

        // absBits describes a positive number, so setting the sign bit negates it.
        return Double.longBitsToDouble(absBits | (sign & Long.MIN_VALUE));    }

    /**
     * Applies the specified sign mask to the value.
     *
     * @param value the value whose sign is to be set
     * @param sign  the sign mask: {@code 0} to preserve the value,
     *              or {@code -1} to negate it
     * @return {@code value} if {@code sign == 0}, or {@code -value}
     * if {@code sign == -1}
     */
    private static long flipSign(long value, long sign) {
        return (value ^ sign) - sign;
    }

    private static Decimal9 getDecimal(DecimalEncoder encoder, EncodingResult type) {
        return switch (type) {
            case NON_SPECIAL -> encoder.result();
            case PLUS_ZERO, MINUS_ZERO -> new Decimal9(0, 0);
            case NAN -> throw new IllegalArgumentException("Value is not representable as Decimal: NaN");
            case PLUS_INF, MINUS_INF -> throw new IllegalStateException("Infinite value passed the range check");
        };
    }
}
