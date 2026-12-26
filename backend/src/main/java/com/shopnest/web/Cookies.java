package com.shopnest.web;

import org.springframework.http.ResponseCookie;

/** Session cookies: not readable by scripts, not sent cross-site. Secure is off only for local HTTP. */
public class Cookies {
    private final boolean secure;

    public Cookies(boolean secure) {
        this.secure = secure;
    }

    String set(String name, String value) {
        return ResponseCookie.from(name, value).httpOnly(true).secure(secure).sameSite("Strict").path("/api").build().toString();
    }

    String clear(String name) {
        return ResponseCookie.from(name, "").httpOnly(true).secure(secure).sameSite("Strict").path("/api").maxAge(0).build().toString();
    }
}
