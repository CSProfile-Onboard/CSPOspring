package com.open.spring.mvc.calls;

import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;

import javax.crypto.SecretKey;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import io.jsonwebtoken.security.WeakKeyException;

/**
 * Galène passes: a JWT signed HS256 with the key in the group's authKeys, carrying sub (the name
 * Galène knows the person by), aud (the room's URL), permissions, iat and exp, which is all Galène
 * reads from one (galene-protocol.md, Authorisation protocol). Galène checks a pass only when
 * someone joins.
 */
public final class GaleneTokens {

    /** The name Spring's own connection has in every room; it is the only one with "op". */
    public static final String MODERATOR = "spring";

    private static final Logger logger = LoggerFactory.getLogger(GaleneTokens.class);

    private GaleneTokens() {
    }

    /** A pass into one room that may send camera, microphone and screen, and receive everyone's. */
    public static String join(CallsProperties properties, String identity, String room) {
        return sign(properties, identity, room, List.of("present"));
    }

    /**
     * Spring's pass into a room as its operator, which may send people out and publish the room's
     * list of people. No person ever gets "op".
     */
    static String moderator(CallsProperties properties, String room) {
        return sign(properties, MODERATOR, room, List.of("op"));
    }

    // single() keeps "aud" a plain string, the form Galene's tokens use; jjwt's replacement writes an array.
    @SuppressWarnings("deprecation")
    private static String sign(CallsProperties properties, String subject, String room, List<String> permissions) {
        CallsProperties.Galene galene = properties.getGalene();
        Instant now = Instant.now();
        return Jwts.builder()
                .subject(subject)
                .audience().single(galene.audience(room))
                .claim("permissions", permissions)
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plusSeconds(properties.getTokenTtlSeconds())))
                // Galène's authKeys say HS256; on its own jjwt would pick HS384 or HS512 for a longer key.
                .signWith(signingKey(galene.getKey()), Jwts.SIG.HS256)
                .compact();
    }

    static SecretKey signingKey(String key) {
        try {
            return Keys.hmacShaKeyFor(Base64.getUrlDecoder().decode(key.trim()));
        } catch (IllegalArgumentException | WeakKeyException e) {
            logger.error("calls.galene.key isn't the base64url of a key of at least 32 bytes, so Spring can't sign Galène passes");
            throw new CallException(HttpStatus.SERVICE_UNAVAILABLE, "MEDIA_UNAVAILABLE");
        }
    }

    /**
     * A room display's pass: no permissions at all, Galène's "observe" level (group/description.go).
     * It may join and receive, but Galène aborts anything it offers to send (an offer needs
     * "present") and refuses its chat messages (they need "message").
     */
    public static String watch(CallsProperties properties, String identity, String room) {
        return sign(properties, identity, room, List.of());
    }
}
