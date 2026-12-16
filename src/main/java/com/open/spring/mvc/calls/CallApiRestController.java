package com.open.spring.mvc.calls;

import java.util.List;

import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.open.spring.mvc.person.Person;
import com.open.spring.mvc.person.PersonJpaRepository;

import jakarta.servlet.http.HttpServletRequest;

/**
 * /api/calls: the call room of a group, DM conversation or course. Off while calls.enabled is false.
 * Every route checks the page origin (CallRequestGuard) and a signed-in person; CallRoomService
 * decides who may join. Refusals are {"reason": ...} (CallExceptionHandler).
 */
@RestController
@RequestMapping("/api/calls")
public class CallApiRestController {

    /** POST /api/calls body, for example {"contextType":"GROUP","contextKey":"12","purpose":"standup"}. */
    public record OpenRequest(String contextType, String contextKey, String purpose) {}

    /**
     * A room as the call page sees it, with how many people are connected, whether a moderator
     * paused the person asking, and the chat that keeps the call's record, which the page shows
     * beside it (null for a course with no class group), and what carries the video ("mesh" or
     * "galene", calls.media); its name on Galène and who opened it stay in Spring.
     */
    public record CallView(Long id, String state, String title, String contextType, String contextKey, String purpose,
            int participantCount, boolean paused, CallRecords.Chat chat, String media) {
    }

    private final CallsProperties properties;
    private final CallRequestGuard guard;
    private final CallRoomService rooms;
    private final CallTokenService tokens;
    private final CallModerationService moderation;
    private final CallLiveService live;
    private final CallPresence presence;
    private final PersonJpaRepository people;
    private final CallRecords records;

    public CallApiRestController(CallsProperties properties, CallRequestGuard guard, CallRoomService rooms,
            CallTokenService tokens, CallModerationService moderation, CallLiveService live, CallPresence presence,
            PersonJpaRepository people, CallRecords records) {
        this.properties = properties;
        this.guard = guard;
        this.rooms = rooms;
        this.tokens = tokens;
        this.moderation = moderation;
        this.live = live;
        this.presence = presence;
        this.people = people;
        this.records = records;
    }

    private CallView view(CallRoomEntity room, Person person) {
        return new CallView(room.getId(), room.getState().name(), room.getTitle(), room.getContextType().name(),
                room.getContextKey(), room.getPurpose(), presence.present(room.getRoomName()).size(),
                tokens.isPaused(person, room), records.chatOf(room.getContextType(), room.getContextKey()).orElse(null),
                properties.isMesh() ? CallsProperties.MESH : CallsProperties.GALENE);
    }

    /**
     * POST /api/calls - the room of a group, DM or course, made on first use: 200, or 400
     * UNKNOWN_CONTEXT_TYPE / UNKNOWN_PURPOSE, 403 NOT_A_MEMBER, 404 UNKNOWN_CONTEXT.
     */
    @PostMapping
    public CallView open(@RequestBody OpenRequest body, Authentication authentication, HttpServletRequest request) {
        Person person = signedIn(authentication, request);
        CallContextType type = CallContextType.from(body.contextType());
        try {
            return view(rooms.openFor(person, type, body.contextKey(), body.purpose()), person);
        } catch (DataAccessException lostRace) {
            // Someone else opened this context's first room at the same moment and the unique key
            // refused this one (SQLite reports it as a JpaSystemException, MySQL as a
            // DataIntegrityViolationException). Theirs is saved, so open it; a real failure fails again.
            return view(rooms.openFor(person, type, body.contextKey(), body.purpose()), person);
        }
    }

    /**
     * GET /api/calls/{id} - 200 for someone who may join the room, 403 NOT_A_MEMBER, 404 CALL_NOT_FOUND.
     * A page waiting in the lobby asks this to learn when the count changes or its pause ends.
     */
    @GetMapping("/{id:\\d+}")
    public CallView get(@PathVariable long id, Authentication authentication, HttpServletRequest request) {
        Person person = signedIn(authentication, request);
        return view(rooms.find(person, id), person);
    }

    /**
     * GET /api/calls/live?course=csa - the live calls with someone in them that the caller may join,
     * [{id, title, contextType, count, oneOnOne}]; with course, only that course's room and its teams'.
     */
    @GetMapping("/live")
    public List<CallLiveService.LiveCall> live(@RequestParam(value = "course", required = false) String course,
            Authentication authentication, HttpServletRequest request) {
        return live.liveFor(signedIn(authentication, request), course);
    }

    /**
     * POST /api/calls/{id}/participants/{identity}/pause - a moderator sends someone to the lobby until
     * resumed: 204, 404 PARTICIPANT_NOT_FOUND, or 503 MEDIA_UNAVAILABLE.
     */
    @PostMapping("/{id:\\d+}/participants/{identity:[A-Za-z0-9_-]{1,64}}/pause")
    public ResponseEntity<Void> pause(@PathVariable long id, @PathVariable String identity,
            Authentication authentication, HttpServletRequest request) {
        moderation.pause(signedIn(authentication, request), id, identity);
        return ResponseEntity.noContent().build();
    }

    /** POST .../resume - 204, 404 PARTICIPANT_NOT_FOUND, or 409 WAITING_FOR_SUPERVISOR while the safety rules keep them waiting. */
    @PostMapping("/{id:\\d+}/participants/{identity:[A-Za-z0-9_-]{1,64}}/resume")
    public ResponseEntity<Void> resume(@PathVariable long id, @PathVariable String identity,
            Authentication authentication, HttpServletRequest request) {
        moderation.resume(signedIn(authentication, request), id, identity);
        return ResponseEntity.noContent().build();
    }

    /** POST .../remove - 204, or 503 MEDIA_UNAVAILABLE; either way the person gets no new pass for this call. */
    @PostMapping("/{id:\\d+}/participants/{identity:[A-Za-z0-9_-]{1,64}}/remove")
    public ResponseEntity<Void> remove(@PathVariable long id, @PathVariable String identity,
            Authentication authentication, HttpServletRequest request) {
        moderation.remove(signedIn(authentication, request), id, identity);
        return ResponseEntity.noContent().build();
    }

    /**
     * POST .../show - a moderator puts this person's shared screen on the room's display: 204, or 404
     * PARTICIPANT_NOT_FOUND unless they are in the call.
     */
    @PostMapping("/{id:\\d+}/participants/{identity:[A-Za-z0-9_-]{1,64}}/show")
    public ResponseEntity<Void> show(@PathVariable long id, @PathVariable String identity,
            Authentication authentication, HttpServletRequest request) {
        moderation.show(signedIn(authentication, request), id, identity);
        return ResponseEntity.noContent().build();
    }

    /** POST .../hide - takes this person's shared screen off the room's display if it is on it: 204. */
    @PostMapping("/{id:\\d+}/participants/{identity:[A-Za-z0-9_-]{1,64}}/hide")
    public ResponseEntity<Void> hide(@PathVariable long id, @PathVariable String identity,
            Authentication authentication, HttpServletRequest request) {
        moderation.hide(signedIn(authentication, request), id, identity);
        return ResponseEntity.noContent().build();
    }

    /** POST /api/calls/{id}/end - a moderator ends the call for everyone: 204, or 503 MEDIA_UNAVAILABLE. */
    @PostMapping("/{id:\\d+}/end")
    public ResponseEntity<Void> end(@PathVariable long id, Authentication authentication, HttpServletRequest request) {
        moderation.end(signedIn(authentication, request), id);
        return ResponseEntity.noContent().build();
    }

    /**
     * POST /api/calls/{id}/token - a pass into the room on Galène: 200 {url, group, token, expiresIn,
     * canModerate}, 403 WAITING_FOR_SUPERVISOR / WAITING_FOR_SECOND_ADULT / PAUSED / REMOVED /
     * NOT_A_MEMBER, or 503 MEDIA_UNAVAILABLE.
     */
    @PostMapping("/{id:\\d+}/token")
    public CallTokenService.JoinToken token(@PathVariable long id, Authentication authentication,
            HttpServletRequest request) {
        return tokens.tokenFor(signedIn(authentication, request), id);
    }

    /**
     * POST /api/calls/{id}/display - a watch-only pass for a room display, a classroom TV signed in
     * as a moderator: 200 {url, group, token, expiresIn, canModerate: false}, 403 NOT_A_MODERATOR /
     * NOT_A_MEMBER, or 503 MEDIA_UNAVAILABLE. The display is never a person in the call.
     */
    @PostMapping("/{id:\\d+}/display")
    public CallTokenService.JoinToken display(@PathVariable long id, Authentication authentication,
            HttpServletRequest request) {
        return tokens.displayFor(signedIn(authentication, request), id);
    }

    /** The signed-in person, after the off switch and the page check; CallMeshRestController uses it too. */
    Person signedIn(Authentication authentication, HttpServletRequest request) {
        if (!properties.isEnabled()) {
            throw new CallException(HttpStatus.NOT_FOUND, "calls_disabled");
        }
        guard.check(request);
        Person person = authentication == null ? null : people.findByUid(authentication.getName());
        if (person == null) {
            throw new CallException(HttpStatus.UNAUTHORIZED, "unauthorized");
        }
        return person;
    }
}
