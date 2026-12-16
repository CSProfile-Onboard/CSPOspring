package com.open.spring.mvc.helpdesk;

import java.util.Map;
import java.util.function.Function;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.open.spring.mvc.assignments.GradingResponse;
import com.open.spring.mvc.helpdesk.HelpDeskRules.ProfileInput;
import com.open.spring.mvc.helpdesk.HelpDeskRules.RequestInput;
import com.open.spring.mvc.person.Person;
import com.open.spring.mvc.person.PersonJpaRepository;

/**
 * REST API for the Help Desk under /api/help-desk: students ask for help with a lesson or an assignment, others
 * volunteer and are matched in a direct message, and requests move from open to matched to resolved.
 *
 * The student is always the signed-in account, never a field of the request. Rule failures come back with their
 * status and {"error": "..."}; a mentor-rule refusal adds its "reason", like Messages. Access follows the default
 * /api/** rule in SecurityConfig; HelpDeskService decides who may change what.
 */
@RestController
@RequestMapping("/api/help-desk")
public class HelpDeskApiController {

    static final String CONCURRENT_CHANGE = "Someone else just changed this request. Refresh to see it.";
    static final String UNREADABLE_BODY = "Send the request as JSON text fields.";

    private final HelpDeskService helpDesk;
    private final HelpDeskMatcher matcher;
    private final PersonJpaRepository personRepo;

    public HelpDeskApiController(HelpDeskService helpDesk, HelpDeskMatcher matcher, PersonJpaRepository personRepo) {
        this.helpDesk = helpDesk;
        this.matcher = matcher;
        this.personRepo = personRepo;
    }

    /** GET /api/help-desk/requests?status=open&course=csa&lesson=/csa/... - the board (status open, matched, resolved or all). */
    @GetMapping("/requests")
    public ResponseEntity<?> board(@RequestParam(required = false) String status,
            @RequestParam(required = false) String course, @RequestParam(required = false) String lesson,
            @AuthenticationPrincipal UserDetails userDetails) {
        return respond(userDetails, viewer -> helpDesk.board(viewer, HelpDeskRules.statusFilter(status), course, lesson));
    }

    /** GET /api/help-desk/requests/mine - {requested, helping}. */
    @GetMapping("/requests/mine")
    public ResponseEntity<?> mine(@AuthenticationPrincipal UserDetails userDetails) {
        return respond(userDetails, helpDesk::mine);
    }

    /** POST /api/help-desk/requests - {lessonUrl, lessonTitle, course, part, description, urgency}. */
    @PostMapping("/requests")
    public ResponseEntity<?> ask(@RequestBody RequestInput input, @AuthenticationPrincipal UserDetails userDetails) {
        return respond(userDetails, viewer -> helpDesk.ask(viewer, input), HttpStatus.CREATED);
    }

    /** POST /api/help-desk/requests/{id}/volunteer - match yourself as the helper; opens your direct message. */
    @PostMapping("/requests/{id}/volunteer")
    public ResponseEntity<?> volunteer(@PathVariable String id, @AuthenticationPrincipal UserDetails userDetails) {
        return respond(userDetails, viewer -> matcher.volunteer(viewer, id));
    }

    /** POST /api/help-desk/requests/{id}/resolve - the requester or the helper marks it resolved. */
    @PostMapping("/requests/{id}/resolve")
    public ResponseEntity<?> resolve(@PathVariable String id, @AuthenticationPrincipal UserDetails userDetails) {
        return respond(userDetails, viewer -> helpDesk.resolve(viewer, id));
    }

    /** POST /api/help-desk/requests/{id}/release - a matched request goes back on the board. */
    @PostMapping("/requests/{id}/release")
    public ResponseEntity<?> release(@PathVariable String id, @AuthenticationPrincipal UserDetails userDetails) {
        return respond(userDetails, viewer -> helpDesk.release(viewer, id));
    }

    /** DELETE /api/help-desk/requests/{id} - the requester withdraws an open request. */
    @DeleteMapping("/requests/{id}")
    public ResponseEntity<?> withdraw(@PathVariable String id, @AuthenticationPrincipal UserDetails userDetails) {
        return respond(userDetails, viewer -> {
            helpDesk.withdraw(viewer, id);
            return Map.of("id", id, "status", "removed");
        });
    }

    /** GET /api/help-desk/profile - your helper profile. */
    @GetMapping("/profile")
    public ResponseEntity<?> profile(@AuthenticationPrincipal UserDetails userDetails) {
        return respond(userDetails, helpDesk::profile);
    }

    /** PUT /api/help-desk/profile - {bio, expertise: [...], courses: [...], available}; null keeps a field. */
    @PutMapping("/profile")
    public ResponseEntity<?> saveProfile(@RequestBody ProfileInput input,
            @AuthenticationPrincipal UserDetails userDetails) {
        return respond(userDetails, viewer -> helpDesk.saveProfile(viewer, input));
    }

    /** GET /api/help-desk/helpers?course=csa - students available to help. */
    @GetMapping("/helpers")
    public ResponseEntity<?> helpers(@RequestParam(required = false) String course,
            @AuthenticationPrincipal UserDetails userDetails) {
        return respond(userDetails, viewer -> helpDesk.helpers(course));
    }

    /** A body that isn't the expected JSON is the sender's mistake: 400 with a message, not the app-wide 500. */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, String>> unreadableBody(HttpMessageNotReadableException error) {
        return ResponseEntity.badRequest().body(Map.of("error", UNREADABLE_BODY));
    }

    private ResponseEntity<?> respond(UserDetails userDetails, Function<Person, Object> action) {
        return respond(userDetails, action, HttpStatus.OK);
    }

    private ResponseEntity<?> respond(UserDetails userDetails, Function<Person, Object> action, HttpStatus success) {
        return GradingResponse.signedIn(personRepo, userDetails, person -> {
            try {
                return ResponseEntity.status(success).body(action.apply(person));
            } catch (HelpDeskMatcher.RefusedException refused) {
                return refused.refusal().toResponse();
            } catch (ResponseStatusException error) {
                String reason = error.getReason() == null ? error.getStatusCode().toString() : error.getReason();
                return ResponseEntity.status(error.getStatusCode()).body(Map.of("error", reason));
            } catch (OptimisticLockingFailureException | DataIntegrityViolationException error) {
                // Two volunteers at once, or two changes to one request: the version lets only one through.
                return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", CONCURRENT_CHANGE));
            }
        });
    }
}
