package com.shopnest.policy;

import java.util.List;
import java.util.Map;

/** A policy release keeps two things apart: executable rules and the passages a customer may read. */
public final class Policy {
    private Policy() {}

    public record Rules(long directPaise, long capPaise, long windowSeconds, int returnWindowDays,
                        List<String> nonReturnableCategories) {}

    /** A reviewed excerpt, stored once per supported locale. */
    public record Section(String id, String document, String section, String topic, String effectiveAt,
                          Map<String, String> text) {}

    public record Release(String version, Rules rules, List<Section> sections) {
        public Section section(String id) {
            return sections.stream().filter(s -> s.id().equals(id)).findFirst().orElse(null);
        }
    }

    public record Active(Release release, String digest, String rulesDigest, long epoch) {
        public Rules rules() {
            return release.rules();
        }
    }

    /** What the customer sees next to a decision. */
    public record Citation(String id, String document, String section, String version, String effectiveAt, String text) {}

    public static final class Unavailable extends RuntimeException {
        public Unavailable(String message) {
            super(message);
        }
    }

    public static final class Rejected extends RuntimeException {
        public Rejected(String code) {
            super(code);
        }
    }
}
