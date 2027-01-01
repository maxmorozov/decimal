Посмотрю и сразу проверю идеи на деле: сверю результаты с `BigDecimal` и замерю скорость.

Да, ускорить можно: на значениях с `W ≥ 2^53` обойтись без 128-битного `W` и без двух делений на `5^9`.

**Идея.** Сейчас вы собираете `W = units·10⁹ + nanos`, а потом делите обратно на `10⁹`. Но целая часть уже готова, и достаточно дописать к ней двоичную дробь `nanos/10⁹` плюс sticky-бит:

- `m = |units| < 2^53`: сдвигаем `m` так, чтобы старший бит встал на позицию 62, в младшие `k` бит кладём `floor(n·2^k / 10⁹)` (один `multiplyHigh`). Если остаток ненулевой, ставим младший бит. `(double) x` округляет это правильно (half-even), остаётся умножить на `2^-k`.
- `2^53 ≤ m < 2^62`: точки-середины между соседними `double` целые, поэтому любая дробь из (0, 1) округляется так же, как 0.5: `(2m+1)·0.5`.
- `m ≥ 2^62`: достаточно `(double) (m | 1)`.

```java
private static final long D5_9 = 1_953_125L;
private static final long M = 4_951_760_157_141_521_100L; // ceil(2^92 / 10^9)
private static final long SMALL = 9_007_198L;             // |W| < 2^53

public static double toDouble(Decimal9 value) {
    long units = value.units();
    long nanos = value.nanos();
    if (units == Long.MIN_VALUE || nanos == 0) return units;

    // Клинджер: знаки снимать не нужно
    if (Long.compareUnsigned(units + SMALL, 2 * SMALL) <= 0) {
        return (units * 1_000_000_000L + nanos) / 1e9;
    }

    long sign = (units | nanos) >> 63;
    long m = flipSign(units, sign);
    long n = flipSign(nanos, sign);

    double abs;
    if (m < (1L << 53)) {
        int k = Long.numberOfLeadingZeros(m) - 1;            // 10..39
        long y = Math.multiplyHigh(n << 33, M);              // ~ n * 2^61 / 10^9
        long rem = n % D5_9;                                 // 0 <=> дробь точна в k битах
        long sticky = (rem | -rem) >>> 63;
        long x = (m << k) | (y >>> (61 - k)) | sticky;       // [2^62, 2^63)
        abs = (double) x * Double.longBitsToDouble((long) (1023 - k) << 52); // * 2^-k
    } else if (m < (1L << 62)) {
        abs = (double) (2 * m + 1) * 0.5;
    } else {
        abs = (double) (m | 1);
    }
    return Double.longBitsToDouble(Double.doubleToRawLongBits(abs) | (sign & Long.MIN_VALUE));
}
```

`M` округлён вверх, поэтому `y` может быть чуть больше точного значения. Но после сдвига на `61 - k ≥ 22` бит это не влияет на результат.

**Проверка.** Я сравнил этот алгоритм с `BigDecimal.doubleValue()` примерно на 35 млн входов, включая окрестности степеней двойки и точек-середин: расхождений нет. Константа `M` в тесте вычислялась через `BigInteger`; литерал выше я подставил вручную, так что прогоните тесты с ним.

**Замеры** (простой цикл с `nanoTime`, не JMH; JDK 21, Xeon 2.1 ГГц, 1 ядро):

| Входные `units` | Было, нс | Стало, нс |
|---|---|---|
| < 9·10⁶ | 6.2 | 6.2 |
| 10⁷…10¹² | 11.0 | 5.1 |
| > 2^53 | 11.1 | 3.9 |
| случайная смесь | 8.5 | 4.2 |

Цифры стоит перепроверить в JMH на вашем железе и на распределении, близком к реальному. Новый код добавляет ветвления по величине `m`: на однородных данных они хорошо предсказываются, а на неудачной смеси выигрыш может быть меньше.

После замены `RoundingDouble.scaleToDouble` и `toDoubleBitsNanos` для `toDouble` больше не нужны.