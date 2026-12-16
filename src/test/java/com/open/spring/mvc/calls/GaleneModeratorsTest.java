package com.open.spring.mvc.calls;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.UnexpectedRollbackException;

import com.fasterxml.jackson.databind.JsonNode;
import com.open.spring.mvc.calls.GaleneModeratorTest.FakeSocket;

/** Spring's connections to Galène's rooms: made when a pass is asked for, kept while needed, made again when dropped. */
class GaleneModeratorsTest {

    /** Galène as the registry sees it: each room's people, answered the way the real server does. */
    static final class FakeGalene implements GaleneModerators.Connector {
        final Map<String, Map<String, String>> people = new LinkedHashMap<>(); // room -> connection -> identity
        final List<String> endpoints = new ArrayList<>();
        final List<GaleneModerator> moderators = new ArrayList<>();
        final List<FakeSocket> sockets = new ArrayList<>();
        boolean answers = true;

        @Override
        public void connect(String endpoint, GaleneModerator moderator) {
            endpoints.add(endpoint);
            moderators.add(moderator);
            FakeSocket socket = new FakeSocket();
            sockets.add(socket);
            if (!answers) {
                return;
            }
            moderator.opened(socket);
            moderator.received("{\"type\":\"handshake\",\"version\":[\"2\"]}");
            moderator.received("{\"type\":\"joined\",\"kind\":\"join\",\"group\":\"ocs/" + moderator.room()
                    + "\",\"username\":\"spring\",\"permissions\":[\"op\"]}");
            people.getOrDefault(moderator.room(), Map.of()).forEach((connection, identity) -> moderator.received(
                    "{\"type\":\"user\",\"kind\":\"add\",\"id\":\"" + connection + "\",\"username\":\"" + identity + "\"}"));
            moderator.received("{\"type\":\"joined\",\"kind\":\"change\",\"group\":\"ocs/" + moderator.room()
                    + "\",\"username\":\"spring\",\"permissions\":[\"op\"]}");
        }

        GaleneModerator last() {
            return moderators.get(moderators.size() - 1);
        }

        FakeSocket lastSocket() {
            return sockets.get(sockets.size() - 1);
        }

        void join(String room, String connection, String identity) {
            people.computeIfAbsent(room, key -> new LinkedHashMap<>()).put(connection, identity);
            last().received("{\"type\":\"user\",\"kind\":\"add\",\"id\":\"" + connection + "\",\"username\":\"" + identity + "\"}");
        }

        void leave(String room, String connection) {
            String identity = people.get(room).remove(connection);
            last().received("{\"type\":\"user\",\"kind\":\"delete\",\"id\":\"" + connection + "\",\"username\":\"" + identity + "\"}");
        }
    }

    /**
     * What reaches CallConnectionService. failSync makes the next catch-up fail partway, as a database
     * error would; an UnexpectedRollbackException comes once it has run, as Spring's commit throws it.
     */
    static final class HeardEvents implements GaleneEvents {
        final List<String> heard = new ArrayList<>();
        RuntimeException failSync;

        @Override
        public void synced(String room, Map<String, String> connections) {
            RuntimeException failure = failSync;
            failSync = null;
            if (failure != null && !(failure instanceof UnexpectedRollbackException)) {
                throw failure;
            }
            heard.add("synced " + room + " " + new java.util.TreeMap<>(connections));
            if (failure != null) {
                throw failure;
            }
        }

        @Override
        public void joined(String room, String connection, String identity) {
            heard.add("joined " + room + " " + connection + " " + identity);
        }

        @Override
        public void left(String room, String connection, String identity) {
            heard.add("left " + room + " " + connection + " " + identity);
        }
    }

    private CallsProperties properties;
    private ManualCallScheduler scheduler;
    private FakeGalene galene;
    private HeardEvents events;
    private GaleneModerators moderators;

    @BeforeEach
    void setUp() {
        properties = new CallsProperties();
        properties.getGalene().setUrl("https://galene.example.test");
        properties.getGalene().setKey(GaleneTokensTest.KEY);
        properties.setTokenTtlSeconds(60);
        scheduler = new ManualCallScheduler();
        galene = new FakeGalene();
        events = new HeardEvents();
        moderators = new GaleneModerators(properties, scheduler, scheduler.clock, () -> events, galene, Duration.ofMillis(50));
    }

    @Test
    void aPassRequestConnectsSpringToTheRoomOnceAndWaitsForWhoIsInIt() {
        galene.people.put("room-a", Map.of("c1", "ident-ada"));

        moderators.ready("room-a");
        moderators.ready("room-a");

        assertEquals(List.of("wss://galene.example.test/ws"), galene.endpoints);
        assertEquals(List.of("synced room-a {c1=ident-ada}"), events.heard);
        JsonNode join = galene.lastSocket().ofType("join").get(0);
        assertEquals("ocs/room-a", join.path("group").asText());
    }

    @Test
    void galeneNotAnsweringIs503() {
        galene.answers = false;

        CallException refused = assertThrows(CallException.class, () -> moderators.ready("room-a"));

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, refused.getStatus());
        assertEquals("MEDIA_UNAVAILABLE", refused.getReason());
    }

    @Test
    void galeneNotSetUpIs503WithoutConnecting() {
        properties.getGalene().setKey("");

        CallException refused = assertThrows(CallException.class, () -> moderators.ready("room-a"));

        assertEquals("MEDIA_UNAVAILABLE", refused.getReason());
        assertEquals(List.of(), galene.endpoints);
    }

    @Test
    void joinsAndLeavesAfterwardReachTheCallService() {
        moderators.ready("room-a");

        galene.join("room-a", "c1", "ident-ada");
        galene.leave("room-a", "c1");

        assertEquals(List.of("synced room-a {}", "joined room-a c1 ident-ada", "left room-a c1 ident-ada"), events.heard);
    }

    @Test
    void kicksAndPeopleGoThroughTheRoomsConnection() {
        galene.people.put("room-a", Map.of("c1", "ident-ada"));
        moderators.ready("room-a");

        assertTrue(moderators.kick("room-a", "ident-ada", "PAUSED"));
        assertTrue(moderators.publish("room-a", Map.of("ident-ada", Map.of("name", "Ada L"))));

        assertEquals("PAUSED", galene.lastSocket().ofType("useraction").get(0).path("value").asText());
        assertEquals("Ada L", galene.lastSocket().last().path("value").path("people").path("ident-ada").path("name").asText());
        assertFalse(moderators.kick("room-b", "ident-ada", "PAUSED"));
        assertFalse(moderators.publish("room-b", Map.of()));
    }

    @Test
    void oneConnectionIsSentOutThroughTheRoomsConnection() {
        galene.people.put("room-a", Map.of("c1", "ident-ada", "c2", "ident-ada"));
        moderators.ready("room-a");

        assertTrue(moderators.kickConnection("room-a", "c2", "REJOIN"));

        List<JsonNode> kicks = galene.lastSocket().ofType("useraction");
        assertEquals(1, kicks.size());
        assertEquals("c2", kicks.get(0).path("dest").asText());
        assertFalse(moderators.kickConnection("room-b", "c1", "REJOIN"));
    }

    @Test
    void springLeavesARoomOnceItIsEmptyAndThePassesHaveRunOut() {
        moderators.ready("room-a");

        scheduler.advance(Duration.ofSeconds(59));
        assertFalse(galene.lastSocket().closed);
        scheduler.advance(Duration.ofSeconds(10));

        assertTrue(galene.lastSocket().closed);
        assertEquals("leave", galene.lastSocket().last().path("kind").asText());
        moderators.ready("room-a");
        assertEquals(2, galene.endpoints.size());
    }

    @Test
    void aNewerPassKeepsSpringInTheRoomUntilItRunsOutToo() {
        moderators.ready("room-a");
        scheduler.advance(Duration.ofSeconds(50));
        moderators.ready("room-a");

        scheduler.advance(Duration.ofSeconds(20));
        assertFalse(galene.lastSocket().closed);
        scheduler.advance(Duration.ofSeconds(60));
        assertTrue(galene.lastSocket().closed);
    }

    @Test
    void springStaysWhileSomeoneIsInTheRoomAndLeavesAfterTheLastOne() {
        moderators.ready("room-a");
        galene.join("room-a", "c1", "ident-ada");

        scheduler.advance(Duration.ofMinutes(30));
        assertFalse(galene.lastSocket().closed);

        galene.leave("room-a", "c1");
        scheduler.advance(Duration.ofSeconds(70));
        assertTrue(galene.lastSocket().closed);
    }

    @Test
    void aConnectionThatWorkedIsMadeAgainWhenItDropsAndCatchesUpOnTheRoom() {
        galene.people.put("room-a", new LinkedHashMap<>(Map.of("c1", "ident-ada")));
        moderators.ready("room-a");
        GaleneModerator first = galene.last();

        galene.people.get("room-a").put("c2", "ident-bo");
        first.closedBySocket();
        scheduler.advance(GaleneModerators.RECONNECT_AFTER);

        assertEquals(2, galene.endpoints.size());
        assertEquals(List.of("synced room-a {c1=ident-ada}", "synced room-a {c1=ident-ada, c2=ident-bo}"), events.heard);
    }

    @Test
    void afterTriesRunOutTheRoomCountsAsEmpty() {
        galene.people.put("room-a", Map.of("c1", "ident-ada"));
        moderators.ready("room-a");
        galene.answers = false;

        galene.last().closedBySocket();
        for (int attempt = 0; attempt < GaleneModerators.RECONNECT_TRIES; attempt++) {
            scheduler.advance(GaleneModerators.RECONNECT_AFTER);
            galene.last().closedBySocket();
        }
        scheduler.advance(GaleneModerators.RECONNECT_AFTER);

        assertEquals("synced room-a {}", events.heard.get(events.heard.size() - 1));
        assertEquals(1 + GaleneModerators.RECONNECT_TRIES, galene.endpoints.size());
    }

    @Test
    void aCatchUpThatFailsLeavesTheRoomSoTheNextPassRequestTriesAgain() {
        galene.people.put("room-a", Map.of("c1", "ident-ada"));
        events.failSync = new IllegalStateException("database is locked");

        assertThrows(CallException.class, () -> moderators.ready("room-a"));
        assertTrue(galene.lastSocket().closed, "Spring leaves a room it couldn't catch up on");

        moderators.ready("room-a");
        assertEquals(2, galene.endpoints.size());
        assertEquals(List.of("synced room-a {c1=ident-ada}"), events.heard);
    }

    @Test
    void aCatchUpThatRanButCouldNotSaveAttendanceStaysInTheRoom() {
        galene.people.put("room-a", Map.of("c1", "ident-ada"));
        // What Spring throws when the catch-up finished but an attendance write it caught marked its
        // transaction to roll back.
        events.failSync = new UnexpectedRollbackException("Transaction rolled back because it has been marked as rollback-only");

        moderators.ready("room-a");

        assertEquals(List.of("synced room-a {c1=ident-ada}"), events.heard);
        assertFalse(galene.lastSocket().closed, "Spring knows who is in the room, so it stays");
        assertEquals(1, galene.endpoints.size());
    }

    @Test
    void aRoomWatchedAfterARestartKeepsTryingUntilGaleneAnswers() {
        galene.answers = false;
        moderators.watch("room-a");
        galene.last().closedBySocket(); // Galène wasn't up yet

        galene.answers = true;
        scheduler.advance(GaleneModerators.RECONNECT_AFTER);

        assertEquals(2, galene.endpoints.size());
        assertEquals(List.of("synced room-a {}"), events.heard);
    }

    @Test
    void aWatchedRoomGaleneNeverAnswersCountsAsEmptyOnceTheTriesRunOut() {
        galene.answers = false;
        moderators.watch("room-a");
        for (int attempt = 0; attempt < GaleneModerators.RECONNECT_TRIES; attempt++) {
            galene.last().closedBySocket();
            scheduler.advance(GaleneModerators.RECONNECT_AFTER);
        }
        galene.last().closedBySocket();

        assertEquals(List.of("synced room-a {}"), events.heard);
        assertEquals(1 + GaleneModerators.RECONNECT_TRIES, galene.endpoints.size());
    }

    @Test
    void anEmptyRoomsDroppedConnectionWaitsForTheNextPass() {
        moderators.ready("room-a");
        galene.last().received("{\"type\":\"joined\",\"kind\":\"leave\",\"group\":\"ocs/room-a\"}");

        scheduler.advance(Duration.ofMinutes(5));
        assertEquals(1, galene.endpoints.size());

        moderators.ready("room-a");
        assertEquals(2, galene.endpoints.size());
    }

    @Test
    void aPassAskedForWhileADroppedConnectionWaitsToRetryConnectsAtOnce() {
        galene.people.put("room-a", Map.of("c1", "ident-ada"));
        moderators.ready("room-a");
        galene.last().closedBySocket();

        moderators.ready("room-a");
        scheduler.advance(GaleneModerators.RECONNECT_AFTER);

        assertEquals(2, galene.endpoints.size());
    }

    @Test
    void endingSendsEveryoneOutThenLeaves() {
        galene.people.put("room-a", Map.of("c1", "ident-ada", "c2", "ident-bo"));
        moderators.ready("room-a");

        moderators.end("room-a");

        List<JsonNode> kicks = galene.lastSocket().ofType("useraction");
        assertEquals(2, kicks.size());
        assertEquals("ENDED", kicks.get(0).path("value").asText());
        assertTrue(galene.lastSocket().closed);
    }

    @Test
    void endingARoomSpringIsNotInConnectsFirst() {
        galene.people.put("room-a", Map.of("c1", "ident-ada"));

        moderators.end("room-a");

        assertEquals(1, galene.endpoints.size());
        assertEquals("ENDED", galene.lastSocket().ofType("useraction").get(0).path("value").asText());
        assertTrue(galene.lastSocket().closed);
    }

    @Test
    void watchingARoomConnectsWithoutAPass() {
        galene.people.put("room-a", Map.of("c1", "ident-ada"));

        moderators.watch("room-a");

        assertEquals(List.of("synced room-a {c1=ident-ada}"), events.heard);
    }
}
