package com.shopnest.common;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Arrays;
import java.util.Comparator;
import java.util.regex.Pattern;

/** Rupee input and paise arithmetic. No floating point, no rounding of bad input into good input. */
public final class Money {
    private static final Pattern RUPEES = Pattern.compile("[0-9]{1,8}(\\.[0-9]{1,2})?");
    private static final int MAX_LENGTH = 11;

    private Money() {}

    public static final class InvalidAmount extends IllegalArgumentException {
        InvalidAmount() {
            super("Amount must be rupees with at most two decimals, for example 540 or 540.50");
        }
    }

    /** Accepts ASCII digits with an optional point. Rejects signs, commas, exponents, spaces and zero. */
    public static long parseRupees(String text) {
        if (text == null || text.length() > MAX_LENGTH || !RUPEES.matcher(text).matches()) {
            throw new InvalidAmount();
        }
        long paise = new BigDecimal(text).movePointRight(2).longValueExact();
        if (paise <= 0) {
            throw new InvalidAmount();
        }
        return paise;
    }

    /**
     * Splits a total across weights. Each share is floored, then the leftover paise go to the largest
     * fractional remainders, with ties settled by position. The shares always add up to the total.
     */
    public static long[] split(long total, long[] weights) {
        BigInteger sum = Arrays.stream(weights).mapToObj(BigInteger::valueOf).reduce(BigInteger.ZERO, BigInteger::add);
        if (total < 0 || sum.signum() <= 0) {
            throw new IllegalArgumentException("Nothing to split");
        }
        long[] shares = new long[weights.length];
        BigInteger[] remainders = new BigInteger[weights.length];
        long left = total;
        for (int i = 0; i < weights.length; i++) {
            BigInteger[] parts = BigInteger.valueOf(total).multiply(BigInteger.valueOf(weights[i])).divideAndRemainder(sum);
            shares[i] = parts[0].longValueExact();
            remainders[i] = parts[1];
            left -= shares[i];
        }
        Integer[] order = new Integer[weights.length];
        Arrays.setAll(order, i -> i);
        Arrays.sort(order, Comparator.comparing((Integer i) -> remainders[i]).reversed().thenComparing(i -> i));
        for (int i = 0; i < left; i++) {
            shares[order[i]]++;
        }
        return shares;
    }
}
