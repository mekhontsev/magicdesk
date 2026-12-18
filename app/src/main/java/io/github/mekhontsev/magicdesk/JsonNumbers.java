package io.github.mekhontsev.magicdesk;

import java.math.BigDecimal;
import java.math.BigInteger;

/** Numeric shape and conversion of already-parsed JSON values, without text or double rounding. */
final class JsonNumbers {
    private JsonNumbers() { }

    static boolean integralType(Object value) {
        return value instanceof Integer || value instanceof Long || value instanceof Short
                || value instanceof Byte || value instanceof BigInteger;
    }

    static boolean isInteger(Object value) {
        if (!(value instanceof Number number) || !Double.isFinite(number.doubleValue())) return false;
        if (integralType(value)) return true;
        if (number instanceof BigDecimal decimal) return decimal.scale() <= 0 || decimal.stripTrailingZeros().scale() <= 0;
        return number.doubleValue() == Math.rint(number.doubleValue());
    }

    static long exactLong(Object value, String name) {
        if (!(value instanceof Number number)) throw new IllegalArgumentException(name + " must be an integer");
        try {
            if (number instanceof BigInteger integer) {
                if (integer.bitLength() > 63) throw new ArithmeticException("Integer outside signed long range");
                return integer.longValue();
            }
            if (number instanceof BigDecimal decimal) return decimal.longValueExact();
            if (integralType(number)) return number.longValue();
            if (number instanceof Double || number instanceof Float) {
                double d = number.doubleValue();
                if (d >= -0x1p63 && d < 0x1p63 && d == Math.rint(d)) return (long) d;
                throw new ArithmeticException("not a signed long");
            }
            return new BigDecimal(number.toString()).longValueExact();
        } catch (NumberFormatException | ArithmeticException error) {
            throw new IllegalArgumentException(name + " must be an integer in the signed 64-bit range", error);
        }
    }
}
