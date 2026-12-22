package ndl;

/**
 * Whole numbers of 64 bits without a sign, from 0 to 18446744073709551615. A wire carries a
 * double, so a UInt travels as the double with the same 64 bits. The double is only a box:
 * its value means nothing, and no maths or comparison may touch it before it is unpacked
 * with bits(). All bits 0 is the number 0, so a loop value that has not run yet is 0.
 *
 * Maths wraps around at 2^64, as in C. Dividing by 0 gives 0, and so does the remainder.
 * The Java and C outputs carry a copy of these rules (see Compiler.UINTS and CCompiler.UINTS).
 */
final class UInts {
    static double box(long bits) { return Double.longBitsToDouble(bits); }
    static long bits(double box) { return Double.doubleToRawLongBits(box); }

    static double add(double a, double b) { return box(bits(a) + bits(b)); }
    static double sub(double a, double b) { return box(bits(a) - bits(b)); }
    static double mul(double a, double b) { return box(bits(a) * bits(b)); }
    static double div(double a, double b) { return bits(b) == 0 ? 0 : box(Long.divideUnsigned(bits(a), bits(b))); }
    static double mod(double a, double b) { return bits(b) == 0 ? 0 : box(Long.remainderUnsigned(bits(a), bits(b))); }
    static double and(double a, double b) { return box(bits(a) & bits(b)); }
    static double or(double a, double b) { return box(bits(a) | bits(b)); }
    static double xor(double a, double b) { return box(bits(a) ^ bits(b)); }
    static double not(double a) { return box(~bits(a)); }
    /** Moving by 64 places or more leaves 0; Java alone would use only the last 6 bits of n. */
    static double shl(double a, double n) { return Long.compareUnsigned(bits(n), 64) < 0 ? box(bits(a) << bits(n)) : 0; }
    static double shr(double a, double n) { return Long.compareUnsigned(bits(n), 64) < 0 ? box(bits(a) >>> bits(n)) : 0; }
    /** -1, 0 or 1 */
    static double cmp(double a, double b) { return Integer.signum(Long.compareUnsigned(bits(a), bits(b))); }

    /** The nearest Float. */
    static double toFloat(double a) {
        long x = bits(a);
        return x >= 0 ? x : ((x >>> 1) | (x & 1)) * 2.0;
    }

    /** x without its fraction. Below 0 and NaN give 0; too big gives the biggest UInt. */
    static double of(double x) {
        if (!(x >= 1)) return 0;
        if (x >= 0x1p64) return box(-1L);
        return box(x < 0x1p63 ? (long) x : (long) (x - 0x1p63) + Long.MIN_VALUE);
    }

    /** 17, 17u, 0xff or 0xffu. Throws NumberFormatException for anything else. */
    static long parse(String text) {
        String s = text.strip();
        boolean hex = s.startsWith("0x") || s.startsWith("0X");
        String digits = s.substring(hex ? 2 : 0, s.length() - (s.endsWith("u") ? 1 : 0));
        if (digits.startsWith("+")) throw new NumberFormatException(s);
        return Long.parseUnsignedLong(digits, hex ? 16 : 10);
    }

    static String text(double a) { return Long.toUnsignedString(bits(a)); }

    private UInts() {}
}
