package com.open.spring.mvc.calls;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Base64;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * The name a person has inside Galène (their pass's sub): the first 22 characters of the base64url
 * HMAC-SHA256 of "calls:" + their uid, keyed with calls.galene.key. It is the same on every join,
 * so presence and removals follow the person, and Galène never holds a uid, name or email.
 */
public final class CallIdentity {

    private static final int LENGTH = 22;

    private CallIdentity() {
    }

    public static String of(String uid, String secret) {
        return hmac("calls:" + uid, secret);
    }

    private static String hmac(String message, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] digest = mac.doFinal(message.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest).substring(0, LENGTH);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 is not available", e);
        }
    }

    /**
     * The name a room display (a classroom TV a teacher signed in, CallTokenService.displayFor) has
     * inside Galène: the same HMAC over "calls-display:" + that teacher's uid. It is never the
     * teacher's own identity, so Spring can always tell the display from the person, and no uid's
     * identity is ever a display's: "calls:" and "calls-display:" differ at their sixth character.
     */
    public static String ofDisplay(String uid, String secret) {
        return hmac("calls-display:" + uid, secret);
    }
}
