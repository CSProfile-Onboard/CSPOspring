package com.open.spring.mvc.calls;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.UnexpectedRollbackException;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

/**
 * Spring's connections to Galène, one GaleneModerator per room that needs one. A room gets one when
 * someone asks for a pass (ready, which waits until Spring knows who is in the room, since the safety
 * rules read that), keeps it while anyone is in the room, and loses it once the room is empty and
 * every pass Spring gave out for it has run out. A connection that drops while people are in the
 * room is made again, RECONNECT_TRIES times; then Spring counts the room as empty. A room Spring
 * watches after a restart is tried the same way until it catches up, since nobody may ask for a pass
 * to bring it up to date. What the connections hear goes to GaleneEvents (CallConnectionService).
 * Used when calls.media is galene; MeshRelay is the default.
 */
@Component
@ConditionalOnProperty(prefix = "calls", name = "media", havingValue = "galene")
public class GaleneModerators implements GaleneModerator.Listener, CallMedia {

    /** Opens one moderator's WebSocket: OkHttp here, a stand-in in the tests. */
    interface Connector {
        void connect(String endpoint, GaleneModerator moderator);
    }

    static final Duration READY_TIMEOUT = Duration.ofSeconds(5);
    static final Duration RECONNECT_AFTER = Duration.ofSeconds(3);
    static final int RECONNECT_TRIES = 20;
    /** How long an empty room keeps Spring's connection after the last person left, for a quick rejoin. */
    static final Duration EMPTY_GRACE = Duration.ofSeconds(5);

    private static final Logger logger = LoggerFactory.getLogger(GaleneModerators.class);

    /** One room's connection and what Spring knows about it. */
    private static final class Room {
        GaleneModerator moderator; // null while a dropped connection waits to be made again
        CompletableFuture<Void> synced = new CompletableFuture<>();
        Instant lastPass; // null when nobody asked for a pass (a room watched after a restart)
        int reconnects; // tries since a connection with people in the room dropped
    }

    private final CallsProperties properties;
    private final CallScheduler scheduler;
    private final Clock clock;
    private final Supplier<GaleneEvents> events;
    private final Connector connector;
    private final Duration readyTimeout;
    private final Map<String, Room> rooms = new HashMap<>();

    @Autowired
    public GaleneModerators(CallsProperties properties, CallScheduler scheduler, ObjectProvider<GaleneEvents> events) {
        this(properties, scheduler, Clock.systemUTC(), events::getObject, new OkHttpConnector(), READY_TIMEOUT);
    }

    GaleneModerators(CallsProperties properties, CallScheduler scheduler, Clock clock, Supplier<GaleneEvents> events,
            Connector connector, Duration readyTimeout) {
        this.properties = properties;
        this.scheduler = scheduler;
        this.clock = clock;
        this.events = events;
        this.connector = connector;
        this.readyTimeout = readyTimeout;
    }

    /**
     * Spring is about to give out a pass for this room: connect if it isn't connected, and wait
     * until it knows who is in the room. 503 MEDIA_UNAVAILABLE when Galène isn't set up or doesn't
     * answer in time.
     */
    @Override
    public void ready(String room) {
        await(connect(room, true));
    }

    /** Connects to a room Spring thinks is live (after a restart), without waiting. */
    @Override
    public void watch(String room) {
        if (properties.getGalene().isConfigured()) {
            connect(room, false);
        }
    }

    /** Sends every connection of this person out of the room with Spring's reason. False when Spring isn't in the room. */
    @Override
    public boolean kick(String room, String identity, String reason) {
        GaleneModerator moderator = moderatorOf(room);
        return moderator != null && moderator.kick(identity, reason);
    }

    /** Sends one connection out of the room with Spring's reason. False when Spring isn't in the room. */
    @Override
    public boolean kickConnection(String room, String connection, String reason) {
        GaleneModerator moderator = moderatorOf(room);
        return moderator != null && moderator.kickConnection(connection, reason);
    }

    /** Hands every page in the room Spring's list of its people. False when Spring isn't in the room. */
    @Override
    public boolean publish(String room, Map<String, Object> people) {
        GaleneModerator moderator = moderatorOf(room);
        return moderator != null && moderator.publish(people);
    }

    /** Ends the call: everyone in the room is sent out with ENDED, then Spring leaves it. */
    @Override
    public void end(String room) {
        await(connect(room, false));
        GaleneModerator moderator;
        synchronized (this) {
            Room entry = rooms.remove(room);
            moderator = entry == null ? null : entry.moderator;
        }
        if (moderator != null) {
            moderator.kickEveryone("ENDED");
            moderator.leave();
        }
    }

    @Override
    public void synced(GaleneModerator moderator, Map<String, String> connections) {
        CompletableFuture<Void> waiting;
        synchronized (this) {
            Room entry = current(moderator);
            if (entry == null) {
                return;
            }
            entry.reconnects = 0;
            waiting = entry.synced;
        }
        try {
            events.get().synced(moderator.room(), connections);
        } catch (UnexpectedRollbackException e) {
            // The catch-up ran to the end, so Spring knows who is in the room and the rules have it. Only
            // what it saved is lost: a write it caught (attendance) marked the transaction to roll back.
            logger.warn("Call room {} caught up with Galène, but what it saved was rolled back: {}", moderator.room(), e.getMessage());
        } catch (RuntimeException e) {
            // Spring doesn't know who is in the room, so it gives out no pass for it. It leaves, so the
            // next pass request connects again and tries again.
            logger.error("Call room {} could not be brought up to date with Galène", moderator.room(), e);
            waiting.completeExceptionally(e);
            forget(moderator);
            return;
        }
        waiting.complete(null);
        if (connections.isEmpty()) {
            scheduler.schedule(() -> leaveIfIdle(moderator), passLife().plus(EMPTY_GRACE));
        }
    }

    @Override
    public void joined(GaleneModerator moderator, String connection, String identity) {
        if (isCurrent(moderator)) {
            report(() -> events.get().joined(moderator.room(), connection, identity), moderator.room());
        }
    }

    @Override
    public void left(GaleneModerator moderator, String connection, String identity) {
        if (!isCurrent(moderator)) {
            return;
        }
        report(() -> events.get().left(moderator.room(), connection, identity), moderator.room());
        if (moderator.connections().isEmpty()) {
            scheduler.schedule(() -> leaveIfIdle(moderator), EMPTY_GRACE);
        }
    }

    @Override
    public void closed(GaleneModerator moderator) {
        String room = moderator.room();
        boolean giveUp = false;
        synchronized (this) {
            Room entry = current(moderator);
            if (entry == null) {
                return;
            }
            entry.moderator = null;
            CompletableFuture<Void> failed = entry.synced;
            boolean caughtUp = failed.isDone() && !failed.isCompletedExceptionally();
            entry.synced = new CompletableFuture<>();
            failed.completeExceptionally(new IllegalStateException("Galène closed Spring's connection to room " + room));
            // Nobody to watch: the next pass request connects again. A room watched after a restart
            // that never caught up is tried again instead, since nobody may ask for a pass for it.
            boolean watching = entry.lastPass == null && !caughtUp;
            if (moderator.connections().isEmpty() && entry.reconnects == 0 && !watching) {
                rooms.remove(room);
                return;
            }
            if (entry.reconnects >= RECONNECT_TRIES) {
                rooms.remove(room);
                giveUp = true;
            } else {
                entry.reconnects++;
                logger.warn("Spring's connection to call room {} dropped; trying again in {} s ({} of {})", room,
                        RECONNECT_AFTER.toSeconds(), entry.reconnects, RECONNECT_TRIES);
                scheduler.schedule(() -> reconnect(room), RECONNECT_AFTER);
            }
        }
        if (giveUp) {
            logger.warn("Spring couldn't reach Galène for call room {}, so it counts the room as empty", room);
            report(() -> events.get().synced(room, Map.of()), room);
        }
    }

    // Drops the room's connection if this is still it, and leaves Galène's room.
    private void forget(GaleneModerator moderator) {
        boolean leave;
        synchronized (this) {
            leave = current(moderator) != null;
            if (leave) {
                rooms.remove(moderator.room());
            }
        }
        if (leave) {
            moderator.leave();
        }
    }

    // A failure in what a join or leave changes is Spring's, not the socket's: log it and keep listening.
    private static void report(Runnable event, String room) {
        try {
            event.run();
        } catch (RuntimeException e) {
            logger.error("A change in call room {} could not be recorded", room, e);
        }
    }

    private CompletableFuture<Void> connect(String room, boolean pass) {
        if (!properties.getGalene().isConfigured()) {
            throw new CallException(HttpStatus.SERVICE_UNAVAILABLE, "MEDIA_UNAVAILABLE");
        }
        GaleneModerator opening = null;
        CompletableFuture<Void> synced;
        synchronized (this) {
            Room entry = rooms.computeIfAbsent(room, key -> new Room());
            if (pass) {
                entry.lastPass = clock.instant();
            }
            if (entry.moderator == null) {
                opening = newModerator(room);
                entry.moderator = opening;
            }
            synced = entry.synced;
        }
        if (opening != null) {
            connector.connect(properties.getGalene().endpoint(), opening);
        }
        return synced;
    }

    private void reconnect(String room) {
        GaleneModerator opening;
        synchronized (this) {
            Room entry = rooms.get(room);
            if (entry == null || entry.moderator != null) {
                return; // given up, or a pass request already connected again
            }
            opening = newModerator(room);
            entry.moderator = opening;
        }
        connector.connect(properties.getGalene().endpoint(), opening);
    }

    private GaleneModerator newModerator(String room) {
        return new GaleneModerator(room, properties.getGalene().groupOf(room),
                () -> GaleneTokens.moderator(properties, room), this);
    }

    // Leaves an empty room once every pass Spring gave out for it has run out; checks again then if one hasn't.
    private void leaveIfIdle(GaleneModerator moderator) {
        boolean leave = false;
        synchronized (this) {
            Room entry = current(moderator);
            if (entry == null || !moderator.isSynced() || !moderator.connections().isEmpty()) {
                return;
            }
            Instant passesEnd = entry.lastPass == null ? Instant.MIN : entry.lastPass.plus(passLife());
            Instant now = clock.instant();
            if (now.isBefore(passesEnd)) {
                scheduler.schedule(() -> leaveIfIdle(moderator), Duration.between(now, passesEnd).plus(EMPTY_GRACE));
            } else {
                rooms.remove(moderator.room());
                leave = true;
            }
        }
        if (leave) {
            moderator.leave();
        }
    }

    private void await(CompletableFuture<Void> synced) {
        try {
            synced.get(readyTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException | ExecutionException e) {
            throw new CallException(HttpStatus.SERVICE_UNAVAILABLE, "MEDIA_UNAVAILABLE");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CallException(HttpStatus.SERVICE_UNAVAILABLE, "MEDIA_UNAVAILABLE");
        }
    }

    private Duration passLife() {
        return Duration.ofSeconds(properties.getTokenTtlSeconds());
    }

    private synchronized GaleneModerator moderatorOf(String room) {
        Room entry = rooms.get(room);
        return entry == null ? null : entry.moderator;
    }

    private synchronized boolean isCurrent(GaleneModerator moderator) {
        return current(moderator) != null;
    }

    // The room's entry, if this moderator is still its connection (not one that dropped or left).
    private Room current(GaleneModerator moderator) {
        Room entry = rooms.get(moderator.room());
        return entry != null && entry.moderator == moderator ? entry : null;
    }

    /** OkHttp's WebSocket client: it pings every 20 s, so a Galène that went away ends the socket. */
    static final class OkHttpConnector implements Connector {

        private final OkHttpClient client = new OkHttpClient.Builder()
                .connectTimeout(Duration.ofSeconds(3))
                .readTimeout(Duration.ZERO)
                .pingInterval(Duration.ofSeconds(20))
                .build();

        @Override
        public void connect(String endpoint, GaleneModerator moderator) {
            client.newWebSocket(new Request.Builder().url(endpoint).build(), new WebSocketListener() {
                @Override
                public void onOpen(WebSocket socket, Response response) {
                    moderator.opened(new GaleneModerator.Socket() {
                        @Override
                        public boolean send(String text) {
                            return socket.send(text);
                        }

                        @Override
                        public void close() {
                            socket.close(1000, null);
                        }
                    });
                }

                @Override
                public void onMessage(WebSocket socket, String text) {
                    moderator.received(text);
                }

                @Override
                public void onClosing(WebSocket socket, int code, String reason) {
                    socket.close(1000, null);
                }

                @Override
                public void onClosed(WebSocket socket, int code, String reason) {
                    moderator.closedBySocket();
                }

                @Override
                public void onFailure(WebSocket socket, Throwable failure, Response response) {
                    logger.warn("Spring's connection to Galène for call room {} failed: {}", moderator.room(),
                            failure.getMessage());
                    moderator.closedBySocket();
                }
            });
        }
    }
}
