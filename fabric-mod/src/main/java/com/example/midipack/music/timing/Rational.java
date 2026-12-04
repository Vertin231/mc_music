package com.example.midipack.music.timing;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.Objects;

/**
 * Immutable exact rational number for musical beats, PPQ ticks, and microsecond timing.
 * Denominator is always positive and reduced to lowest terms.
 */
public final class Rational implements Comparable<Rational> {
    public static final Rational ZERO = new Rational(BigInteger.ZERO, BigInteger.ONE);
    public static final Rational ONE = new Rational(BigInteger.ONE, BigInteger.ONE);

    private final BigInteger num;
    private final BigInteger den;

    private Rational(BigInteger num, BigInteger den) {
        if (den.signum() == 0) {
            throw new ArithmeticException("Denominator cannot be zero");
        }
        if (den.signum() < 0) {
            num = num.negate();
            den = den.negate();
        }
        if (num.signum() == 0) {
            this.num = BigInteger.ZERO;
            this.den = BigInteger.ONE;
        } else {
            BigInteger gcd = num.abs().gcd(den);
            this.num = num.divide(gcd);
            this.den = den.divide(gcd);
        }
    }

    public static Rational of(long numerator) {
        return numerator == 0 ? ZERO : (numerator == 1 ? ONE : new Rational(BigInteger.valueOf(numerator), BigInteger.ONE));
    }

    public static Rational of(long numerator, long denominator) {
        return new Rational(BigInteger.valueOf(numerator), BigInteger.valueOf(denominator));
    }

    public static Rational of(BigInteger numerator, BigInteger denominator) {
        Objects.requireNonNull(numerator, "numerator");
        Objects.requireNonNull(denominator, "denominator");
        return new Rational(numerator, denominator);
    }

    public BigInteger numerator() {
        return num;
    }

    public BigInteger denominator() {
        return den;
    }

    public int signum() {
        return num.signum();
    }

    public boolean isZero() {
        return num.signum() == 0;
    }

    public boolean isInteger() {
        return den.equals(BigInteger.ONE);
    }

    public Rational add(Rational other) {
        Objects.requireNonNull(other, "other");
        if (other.isZero()) return this;
        if (this.isZero()) return other;
        return new Rational(num.multiply(other.den).add(other.num.multiply(den)), den.multiply(other.den));
    }

    public Rational sub(Rational other) {
        Objects.requireNonNull(other, "other");
        if (other.isZero()) return this;
        return new Rational(num.multiply(other.den).subtract(other.num.multiply(den)), den.multiply(other.den));
    }

    public Rational mul(Rational other) {
        Objects.requireNonNull(other, "other");
        if (this.isZero() || other.isZero()) return ZERO;
        return new Rational(num.multiply(other.num), den.multiply(other.den));
    }

    public Rational mul(long scalar) {
        if (scalar == 0 || this.isZero()) return ZERO;
        if (scalar == 1) return this;
        return new Rational(num.multiply(BigInteger.valueOf(scalar)), den);
    }

    public Rational div(Rational other) {
        Objects.requireNonNull(other, "other");
        if (other.isZero()) throw new ArithmeticException("Division by zero");
        return new Rational(num.multiply(other.den), den.multiply(other.num));
    }

    public Rational div(long scalar) {
        if (scalar == 0) throw new ArithmeticException("Division by zero");
        if (scalar == 1) return this;
        return new Rational(num, den.multiply(BigInteger.valueOf(scalar)));
    }

    public Rational negate() {
        return isZero() ? ZERO : new Rational(num.negate(), den);
    }

    /** Exact conversion to integer PPQ units; throws if not exactly representable. */
    public long toExactUnits(int ppq) {
        if (ppq <= 0) throw new IllegalArgumentException("ppq must be positive");
        Rational scaled = mul(ppq);
        if (!scaled.isInteger()) {
            throw new ArithmeticException(this + " beats cannot be represented exactly at PPQ=" + ppq);
        }
        return scaled.num.longValueExact();
    }

    /** Rounds to nearest integer with ties rounded half-up (away from zero for negative). */
    public long roundHalfUp() {
        if (isInteger()) return num.longValueExact();
        BigInteger absNum = num.abs();
        BigInteger twoNumPlusDen = absNum.shiftLeft(1).add(den);
        BigInteger rounded = twoNumPlusDen.divide(den.shiftLeft(1));
        return (num.signum() < 0 ? rounded.negate() : rounded).longValueExact();
    }

    public double toDouble() {
        return new BigDecimal(num).divide(new BigDecimal(den), 16, RoundingMode.HALF_UP).doubleValue();
    }

    @Override
    public int compareTo(Rational other) {
        return num.multiply(other.den).compareTo(other.num.multiply(den));
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof Rational other)) return false;
        return num.equals(other.num) && den.equals(other.den);
    }

    @Override
    public int hashCode() {
        return Objects.hash(num, den);
    }

    @Override
    public String toString() {
        return den.equals(BigInteger.ONE) ? num.toString() : num + "/" + den;
    }
}
