package io.github.maxmorozov.decimal9;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Random;
import org.junit.jupiter.api.Test;

class DecimalConverterNewPathsTest {

    // ---- fromDouble: the shortest decimal rounded half-up (needs JDK 19+ for Double.toString) ----

    private static void checkFromDouble(double v) {
        if (!(Math.abs(v) < 0x1p63)) {
            return;
        }
        BigDecimal expected = new BigDecimal(Double.toString(v)).setScale(9, RoundingMode.HALF_UP);
        Decimal9 d = Decimal9Converter.fromDouble(v);
        BigDecimal actual = BigDecimal.valueOf(d.units()).add(BigDecimal.valueOf(d.nanos(), 9));
        assertEquals(0, expected.compareTo(actual), () -> "v=" + v + " actual=" + d);
    }

    private static void checkAround(double v) {
        for (double x : new double[] {Math.nextDown(v), v, Math.nextUp(v)}) {
            checkFromDouble(x);
            checkFromDouble(-x);
        }
    }

    /** Both limits of the direct path: 2^-20 and 2^22. */
    @Test
    void fromDoubleDirectPathLimits() {
        for (int e = -31; e <= 25; e++) {
            checkAround(Math.scalb(1.0, e));
        }
    }

    /** Values next to half a nano, where the direct path must fall back to Schubfach. */
    @Test
    void fromDoubleNearHalfNano() {
        Random rnd = new Random(2);
        for (int i = 0; i < 100_000; i++) {
            long v = rnd.nextLong(1L << (1 + rnd.nextInt(52)));
            checkAround((v + 0.5) / 1e9);
            checkAround((v + 0.45) / 1e9);
        }
    }

    @Test
    void fromDoubleRandom() {
        Random rnd = new Random(3);
        for (int i = 0; i < 300_000; i++) {
            checkFromDouble(Double.longBitsToDouble(rnd.nextLong()));
            checkFromDouble((rnd.nextDouble() - 0.5) * Math.pow(10, rnd.nextInt(20) - 9));
        }
    }
}
