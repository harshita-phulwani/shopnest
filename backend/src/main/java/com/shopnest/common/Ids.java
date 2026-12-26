package com.shopnest.common;

import java.security.SecureRandom;

/** Random, unguessable identifiers. The alphabet leaves out characters that are easy to misread. */
public final class Ids {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final char[] ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ".toCharArray();

    private Ids() {}

    public static String next(String prefix) {
        return prefix + "-" + random(10);
    }

    public static String secret() {
        return random(40);
    }

    private static String random(int length) {
        StringBuilder out = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            out.append(ALPHABET[RANDOM.nextInt(ALPHABET.length)]);
        }
        return out.toString();
    }
}
