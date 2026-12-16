package com.open.spring.mvc.generic;

import java.util.List;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/events")
public class GenericEventController {

    @Autowired
    private AlgorithmicEventRepository eventRepository;

    /** Roles that may change or delete anyone's event (events.manager-roles). Nobody, if it is not set. */
    @Value("${events.manager-roles:}")
    private List<String> managerRoles;

    @PostMapping("/{type}")
    public ResponseEntity<AlgorithmicEvent> logEvent(
            @PathVariable EventType type,
            @RequestBody AlgorithmicEvent event,
            @AuthenticationPrincipal UserDetails caller) {

        // A new event is always a new row, owned by the account that logs it: an id or userId in the body is ignored
        event.setId(null);
        event.setUserId(requireSignedIn(caller).getUsername());
        event.setType(type);
        AlgorithmicEvent saved = eventRepository.save(event);
        return new ResponseEntity<>(saved, HttpStatus.CREATED);
    }

    @GetMapping("/{param}")
    public ResponseEntity<?> listEvents(@PathVariable String param) {
        // Try to parse as Long (id)
        try {
            Long id = Long.parseLong(param);
            return eventRepository.findById(id)
                    .map(event -> new ResponseEntity<Object>(event, HttpStatus.OK))
                    .orElse(new ResponseEntity<>(HttpStatus.NOT_FOUND));
        } catch (NumberFormatException e) {
            // Not a number, try as EventType
            try {
                EventType type = EventType.valueOf(param.toUpperCase());
                return new ResponseEntity<>(eventRepository.findByType(type), HttpStatus.OK);
            } catch (IllegalArgumentException ex) {
                return new ResponseEntity<>(HttpStatus.BAD_REQUEST);
            }
        }
    }

    @PutMapping("/{id}")
    public ResponseEntity<AlgorithmicEvent> updateEvent(
            @PathVariable Long id,
            @RequestBody AlgorithmicEvent updatedEvent,
            @AuthenticationPrincipal UserDetails caller) {

        requireSignedIn(caller);
        Optional<AlgorithmicEvent> existing = eventRepository.findById(id);
        if (existing.isEmpty()) {
            return new ResponseEntity<>(HttpStatus.NOT_FOUND);
        }

        AlgorithmicEvent event = existing.get();
        requireMayChange(caller, event);

        // The owner stays who it was
        if (updatedEvent.getType() != null) {
            event.setType(updatedEvent.getType());
        }
        event.setPayload(updatedEvent.getPayload());

        AlgorithmicEvent saved = eventRepository.save(event);
        return new ResponseEntity<>(saved, HttpStatus.OK);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteEvent(@PathVariable Long id, @AuthenticationPrincipal UserDetails caller) {
        requireSignedIn(caller);
        Optional<AlgorithmicEvent> event = eventRepository.findById(id);
        if (event.isEmpty()) {
            return new ResponseEntity<>(HttpStatus.NOT_FOUND);
        }
        requireMayChange(caller, event.get());

        eventRepository.deleteById(id);
        return new ResponseEntity<>(HttpStatus.NO_CONTENT);
    }

    private static UserDetails requireSignedIn(UserDetails caller) {
        if (caller == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Sign in to log or change events");
        }
        return caller;
    }

    /** An event may be changed by the account that owns it, or by a manager role. One with no owner, only by a manager. */
    private void requireMayChange(UserDetails caller, AlgorithmicEvent event) {
        boolean owner = caller.getUsername().equals(event.getUserId());
        boolean manager = caller.getAuthorities().stream().anyMatch(held -> managerRoles.contains(held.getAuthority()));
        if (!owner && !manager) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only the event's owner or a teacher may change it");
        }
    }
}
