package com.open.spring.mvc.calls;

import java.util.ArrayList;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import lombok.Data;

/** The calls.* settings in application.properties; the safety rules' settings are in CallPolicySettings. */
@Component
@ConfigurationProperties(prefix = "calls")
@Data
public class CallsProperties {

    /** Off: every /api/calls route answers 404 calls_disabled and the call_room table isn't created. */
    private boolean enabled = false;

    /** The exact page origins that may call /api/calls (CallRequestGuard). */
    private List<String> allowedOrigins = new ArrayList<>();

    /** What a call can be for, by the names Pages uses; the first is used when a request names none. */
    private List<String> purposes = new ArrayList<>(List.of("meeting"));

    /**
     * How long a pass lasts. Galène can't take a pass back, so Spring sends out anyone who joins with
     * one it no longer stands behind; a short pass also lets Spring leave an empty room sooner.
     */
    private int tokenTtlSeconds = 60;

    /** Days attendance rows are kept before the nightly clean-up deletes them. */
    private int attendanceDays = 30;

    /**
     * What carries the video: "mesh" (the default) has the browsers send it straight to each other,
     * with Spring passing their connection messages (MeshRelay), so it needs no other server;
     * "galene" uses the Galène server below (GaleneModerators).
     */
    private String media = MESH;

    /** The browsers' own calls, when media is mesh. */
    private Mesh mesh = new Mesh();

    /** The Galène server that carries the video, when media is galene. */
    private Galene galene = new Galene();

    public static final String MESH = "mesh";
    public static final String GALENE = "galene";

    /** Whether the browsers carry the video themselves (MeshRelay) rather than Galène. */
    public boolean isMesh() {
        return !GALENE.equalsIgnoreCase(media == null ? "" : media.trim());
    }

    /** Whether the video has somewhere to go: always for mesh, and once Galène's url and key are set. */
    public boolean isMediaConfigured() {
        return isMesh() || galene.isConfigured();
    }

    /** The key people's identities (CallIdentity) are made with: the mesh key, or Galène's. */
    public String identityKey() {
        return isMesh() ? mesh.key() : galene.getKey();
    }

    @Data
    public static class Mesh {

        /**
         * The key identities are made with. Empty picks a random one each time Spring starts, which
         * is fine: a mesh call doesn't outlive Spring, since its connection messages go through it.
         */
        private String key = "";

        /**
         * The STUN and TURN servers browsers use to find a way to each other, as RTCPeerConnection's
         * iceServers urls. Most networks need only STUN; a school network that blocks direct
         * connections needs a TURN server (turnUsername and turnCredential then apply to its urls).
         */
        private List<String> iceUrls = new ArrayList<>(List.of("stun:stun.l.google.com:19302"));

        private String turnUsername = "";

        private String turnCredential = "";

        /** The most people in one call: every browser sends its video to every other one. */
        private int maxPeople = 8;

        /** How often a page says it is still in the call; one silent for three times this has left. */
        private int heartbeatSeconds = 10;

        @lombok.Getter(lombok.AccessLevel.NONE)
        private final String randomKey = java.util.UUID.randomUUID() + "-" + java.util.UUID.randomUUID();

        String key() {
            return key == null || key.isBlank() ? randomKey : key;
        }

        /** RTCPeerConnection's iceServers: STUN urls plain, TURN urls with their username and credential. */
        public List<java.util.Map<String, Object>> iceServers() {
            List<java.util.Map<String, Object>> servers = new ArrayList<>();
            for (String url : iceUrls) {
                if (url == null || url.isBlank()) {
                    continue;
                }
                java.util.Map<String, Object> server = new java.util.LinkedHashMap<>();
                server.put("urls", url.trim());
                if (url.trim().startsWith("turn") && turnUsername != null && !turnUsername.isBlank()) {
                    server.put("username", turnUsername);
                    server.put("credential", turnCredential == null ? "" : turnCredential);
                }
                servers.add(server);
            }
            return servers;
        }
    }

    @Data
    public static class Galene {

        /** Where browsers reach Galène, like https://galene.opencodingsociety.com (served at the root of its host). */
        private String url = "";

        /** The group in groups/<group>.json, with "auto-subgroups": true; each call is the subgroup <group>/<room>. */
        private String group = "ocs";

        /**
         * The key Spring signs passes with: the base64url "k" of the HS256 key in that group's
         * authKeys, at least 32 bytes once decoded. The same value goes in both places.
         */
        private String key = "";

        public boolean isConfigured() {
            return isSet(url) && isSet(group) && isSet(key);
        }

        /** Galène's WebSocket, which browsers and Spring connect to: ws(s)://<host>/ws. */
        public String endpoint() {
            String base = base();
            if (base.startsWith("https://")) {
                return "wss://" + base.substring("https://".length()) + "/ws";
            }
            if (base.startsWith("http://")) {
                return "ws://" + base.substring("http://".length()) + "/ws";
            }
            return base + "/ws";
        }

        /** The name Galène knows a call's room by: <group>/<room>. */
        public String groupOf(String room) {
            return group.trim() + "/" + room;
        }

        /** A pass's aud: the room's URL, which Galène matches by its path /group/<group>/<room>/. */
        public String audience(String room) {
            return base() + "/group/" + groupOf(room) + "/";
        }

        private String base() {
            String base = url.trim();
            return base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
        }

        private static boolean isSet(String value) {
            return value != null && !value.isBlank();
        }
    }
}
