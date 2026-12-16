package com.open.spring.mvc.calls;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Base64;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jws;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;

/** Galène passes, read back with the group's key the way Galène checks them (token/jwt.go). */
class GaleneTokensTest {

    // Base64url of the bytes 0..31, as it would sit in groups/ocs.json's authKeys "k".
    static final String KEY = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8";

    private CallsProperties properties;

    @BeforeEach
    void setUp() {
        properties = new CallsProperties();
        properties.getGalene().setUrl("https://galene.example.test");
        properties.getGalene().setGroup("ocs");
        properties.getGalene().setKey(KEY);
        properties.setTokenTtlSeconds(60);
    }

    private static Jws<Claims> parse(String token, String key) {
        return Jwts.parser().verifyWith(Keys.hmacShaKeyFor(Base64.getUrlDecoder().decode(key))).build()
                .parseSignedClaims(token);
    }

    @Test
    void aJoinPassNamesThePersonTheirRoomAndPresent() {
        Claims claims = parse(GaleneTokens.join(properties, "ident-ada", "room-uuid"), KEY).getPayload();

        assertEquals("ident-ada", claims.getSubject());
        assertEquals(Set.of("https://galene.example.test/group/ocs/room-uuid/"), claims.getAudience());
        assertEquals(List.of("present"), claims.get("permissions"));
    }

    @Test
    void theAudienceIsOneStringAsGalenesExampleShows() {
        String token = GaleneTokens.join(properties, "ident-ada", "room-uuid");
        String payload = new String(Base64.getUrlDecoder().decode(token.split("\\.")[1]));

        assertEquals(true, payload.contains("\"aud\":\"https://galene.example.test/group/ocs/room-uuid/\""), payload);
    }

    @Test
    void springsOwnPassIsTheOnlyOperator() {
        Claims claims = parse(GaleneTokens.moderator(properties, "room-uuid"), KEY).getPayload();

        assertEquals(GaleneTokens.MODERATOR, claims.getSubject());
        assertEquals(Set.of("https://galene.example.test/group/ocs/room-uuid/"), claims.getAudience());
        assertEquals(List.of("op"), claims.get("permissions"));
    }

    @Test
    void aPassLastsTheTokenTtlFromWhenItWasIssued() {
        Claims claims = parse(GaleneTokens.join(properties, "ident-ada", "room-uuid"), KEY).getPayload();

        assertEquals(60, (claims.getExpiration().getTime() - claims.getIssuedAt().getTime()) / 1000);
    }

    @Test
    void signsWithHs256EvenForALongKey() {
        String longKey = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[64]);
        properties.getGalene().setKey(longKey);

        assertEquals("HS256", parse(GaleneTokens.join(properties, "ident-ada", "room-uuid"), longKey).getHeader().getAlgorithm());
    }

    @Test
    void aTrailingSlashOnTheUrlMakesNoDoubleSlash() {
        properties.getGalene().setUrl("https://galene.example.test/");

        assertEquals("https://galene.example.test/group/ocs/room-uuid/", properties.getGalene().audience("room-uuid"));
        assertEquals("wss://galene.example.test/ws", properties.getGalene().endpoint());
    }

    @Test
    void theEndpointIsTheWebSocketOfTheSameServer() {
        assertEquals("wss://galene.example.test/ws", properties.getGalene().endpoint());
        properties.getGalene().setUrl("http://127.0.0.1:8443");
        assertEquals("ws://127.0.0.1:8443/ws", properties.getGalene().endpoint());
        assertEquals("ocs/room-uuid", properties.getGalene().groupOf("room-uuid"));
    }

    @Test
    void aKeyShorterThan32BytesIsRefused() {
        properties.getGalene().setKey(Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[16]));

        CallException refused = assertThrows(CallException.class,
                () -> GaleneTokens.join(properties, "ident-ada", "room-uuid"));
        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, refused.getStatus());
        assertEquals("MEDIA_UNAVAILABLE", refused.getReason());
    }

    @Test
    void aKeyThatIsNotBase64urlIsRefused() {
        properties.getGalene().setKey("not base64url!");

        CallException refused = assertThrows(CallException.class,
                () -> GaleneTokens.join(properties, "ident-ada", "room-uuid"));
        assertEquals("MEDIA_UNAVAILABLE", refused.getReason());
    }

    @Test
    void configuredOnlyWithAUrlAGroupAndAKey() {
        assertEquals(true, properties.getGalene().isConfigured());
        properties.getGalene().setKey(" ");
        assertEquals(false, properties.getGalene().isConfigured());
        properties.getGalene().setKey(KEY);
        properties.getGalene().setGroup("");
        assertEquals(false, properties.getGalene().isConfigured());
    }

    @Test
    void aDisplaysPassMayOnlyReceive() {
        Claims claims = parse(GaleneTokens.watch(properties, "ident-display", "room-uuid"), KEY).getPayload();

        assertEquals("ident-display", claims.getSubject());
        assertEquals(Set.of("https://galene.example.test/group/ocs/room-uuid/"), claims.getAudience());
        // No "present" (send) and no "message" (chat): Galene's "observe" level.
        assertEquals(List.of(), claims.get("permissions"));
    }
}
