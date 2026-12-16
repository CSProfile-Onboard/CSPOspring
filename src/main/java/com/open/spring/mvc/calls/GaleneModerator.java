package com.open.spring.mvc.calls;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Spring's connection to one call's room on Galène, signed in as the room's only operator. Galène
 * has no webhooks, so this is how Spring learns who joins and leaves; it is also how Spring sends
 * people out (a kick carrying Spring's reason) and tells every page in the room who is who (the
 * room's group data). It never asks for anyone's media. The messages are galene-protocol.md's.
 * The listener is called after the moderator's lock is let go, so it may call back in.
 */
final class GaleneModerator {

    /** The WebSocket under a moderator: OkHttp in GaleneModerators, a stand-in in the tests. */
    interface Socket {
        /** False when the text could not be queued, because the socket is closing or closed. */
        boolean send(String text);

        void close();
    }

    /** What the moderator tells GaleneModerators, on the socket's thread. */
    interface Listener {
        /** Spring is in the room and knows everyone in it: connection id to identity. */
        void synced(GaleneModerator moderator, Map<String, String> connections);

        void joined(GaleneModerator moderator, String connection, String identity);

        void left(GaleneModerator moderator, String connection, String identity);

        /** The connection ended without Spring leaving: Galène refused the pass, restarted or went away. */
        void closed(GaleneModerator moderator);
    }

    private static final Logger logger = LoggerFactory.getLogger(GaleneModerator.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final SecureRandom RANDOM = new SecureRandom();

    private final String room;
    private final String group;
    private final Supplier<String> pass;
    private final Listener listener;
    private final String id;
    // Everyone else in the room, by connection: Galène names a person by the pass's sub (their identity).
    private final Map<String, String> connections = new LinkedHashMap<>();
    private Socket socket;
    private String username = GaleneTokens.MODERATOR;
    private boolean joined;
    private boolean synced;
    private boolean ended;

    GaleneModerator(String room, String group, Supplier<String> pass, Listener listener) {
        this.room = room;
        this.group = group;
        this.pass = pass;
        this.listener = listener;
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        this.id = HexFormat.of().formatHex(bytes);
    }

    String room() {
        return room;
    }

    /** This connection's client id in Galène, sent in the handshake. */
    String id() {
        return id;
    }

    synchronized boolean isSynced() {
        return synced && !ended;
    }

    /** Everyone else connected to the room now: connection id to identity. */
    synchronized Map<String, String> connections() {
        return Map.copyOf(connections);
    }

    /** The socket is open: say hello. Galène answers with its own handshake. */
    synchronized void opened(Socket opened) {
        this.socket = opened;
        send(Map.of("type", "handshake", "version", List.of("2"), "id", id));
    }

    /** One message from Galène. */
    void received(String text) {
        List<Runnable> heard = new ArrayList<>();
        synchronized (this) {
            if (!ended) {
                handle(text, heard);
            }
        }
        heard.forEach(Runnable::run);
    }

    /** The socket ended on its own (OkHttp's onClosed or onFailure). */
    void closedBySocket() {
        boolean report;
        synchronized (this) {
            report = !ended;
            end();
        }
        if (report) {
            listener.closed(this);
        }
    }

    /**
     * Sends every connection of this person out of the room, with Spring's reason as the message
     * their page reads. True when done (or they aren't here), false when Spring isn't in the room.
     */
    synchronized boolean kick(String identity, String reason) {
        if (!isSynced()) {
            return false;
        }
        boolean sent = true;
        for (Map.Entry<String, String> connection : connections.entrySet()) {
            if (connection.getValue().equals(identity)) {
                sent &= sendKick(connection.getKey(), reason);
            }
        }
        return sent;
    }

    /**
     * Sends one connection out of the room, as Spring does to a join it refuses. True when sent (or
     * that connection already left), false when Spring isn't in the room.
     */
    synchronized boolean kickConnection(String connection, String reason) {
        if (!isSynced()) {
            return false;
        }
        return !connections.containsKey(connection) || sendKick(connection, reason);
    }

    /** Sends everyone else out of the room, as ending a call does. */
    synchronized boolean kickEveryone(String reason) {
        if (!isSynced()) {
            return false;
        }
        boolean sent = true;
        for (String connection : connections.keySet()) {
            sent &= sendKick(connection, reason);
        }
        return sent;
    }

    /**
     * Sets the room's "people" (identity to name, roles, paused), which Galène hands to every page in
     * the room now and to each one that joins. Only an operator may set it, and Spring is the only one.
     */
    synchronized boolean publish(Map<String, Object> people) {
        if (!joined || ended) {
            return false;
        }
        return setData(Map.of("people", people));
    }

    /** Spring leaves the room: nobody is in it, or the call ended. The listener hears nothing. */
    synchronized void leave() {
        if (ended) {
            return;
        }
        if (joined) {
            send(Map.of("type", "join", "kind", "leave", "group", group));
        }
        end();
    }

    private void handle(String text, List<Runnable> heard) {
        JsonNode message;
        try {
            message = JSON.readTree(text);
        } catch (JsonProcessingException e) {
            logger.warn("Galène sent something that isn't JSON to room {}'s connection", room);
            return;
        }
        switch (message.path("type").asText()) {
            case "handshake" -> send(Map.of("type", "join", "kind", "join", "group", group, "token", pass.get()));
            case "joined" -> onJoined(message, heard);
            case "user" -> onUser(message, heard);
            case "ping" -> send(Map.of("type", "pong"));
            case "usermessage" -> onUserMessage(message);
            default -> {
                // chat, offers and the rest are for pages; Spring asks for no media and sends no chat.
            }
        }
    }

    private void onJoined(JsonNode message, List<Runnable> heard) {
        switch (message.path("kind").asText()) {
            case "join" -> {
                joined = true;
                username = message.path("username").asText(GaleneTokens.MODERATOR);
                // Galène queues the whole room for a new client right after "joined", and answers a
                // setdata with "joined" (change) after whatever is already queued. A setdata that
                // sets nothing (a null deletes its key) so marks the end of the room's list.
                Map<String, Object> nothing = new HashMap<>();
                nothing.put("sync", null);
                setData(nothing);
            }
            case "change" -> {
                if (joined && !synced) {
                    synced = true;
                    Map<String, String> everyone = Map.copyOf(connections);
                    heard.add(() -> listener.synced(this, everyone));
                }
            }
            case "fail" -> {
                logger.warn("Galène refused Spring's pass into room {}: {}", room, message.path("value").asText());
                failed(heard);
            }
            case "leave" -> failed(heard);
            default -> {
                // nothing else is defined
            }
        }
    }

    private void onUser(JsonNode message, List<Runnable> heard) {
        String connection = message.path("id").asText();
        if (connection.isEmpty() || connection.equals(id)) {
            return;
        }
        switch (message.path("kind").asText()) {
            case "add" -> {
                String identity = message.path("username").asText();
                connections.put(connection, identity);
                if (synced) {
                    heard.add(() -> listener.joined(this, connection, identity));
                }
            }
            case "delete" -> {
                String identity = connections.remove(connection);
                if (identity != null && synced) {
                    heard.add(() -> listener.left(this, connection, identity));
                }
            }
            default -> {
                // "change" is a person's own data or permissions, which Spring doesn't read.
            }
        }
    }

    private void onUserMessage(JsonNode message) {
        String kind = message.path("kind").asText();
        if ("error".equals(kind) || "warning".equals(kind)) {
            logger.warn("Galène told room {}'s connection: {}", room, message.path("value").asText());
        }
    }

    // A refusal, or a leave Spring didn't ask for: close, and tell the listener once.
    private void failed(List<Runnable> heard) {
        if (!ended) {
            end();
            heard.add(() -> listener.closed(this));
        }
    }

    private boolean setData(Map<String, Object> value) {
        return send(Map.of("type", "groupaction", "kind", "setdata", "source", id, "username", username,
                "value", value));
    }

    private boolean sendKick(String connection, String reason) {
        return send(Map.of("type", "useraction", "kind", "kick", "source", id, "username", username,
                "dest", connection, "value", reason));
    }

    private void end() {
        ended = true;
        synced = false;
        if (socket != null) {
            socket.close();
        }
    }

    private boolean send(Map<String, Object> message) {
        if (socket == null) {
            return false;
        }
        try {
            return socket.send(JSON.writeValueAsString(message));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not write a Galène message", e);
        }
    }
}
