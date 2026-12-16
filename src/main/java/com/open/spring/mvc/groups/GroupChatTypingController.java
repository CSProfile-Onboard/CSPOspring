package com.open.spring.mvc.groups;

import java.util.Map;
import java.util.Optional;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.open.spring.mvc.person.Person;
import com.open.spring.mvc.person.PersonJpaRepository;

/**
 * Typing indicators for a group chat: POST /api/groups/chat/{groupId}/typing while typing, DELETE when the person
 * stops. Both answer 204, also when the throttle dropped the signal, so a page never has to care. Kept apart from
 * GroupChatApiController so its constructor (and the tests that build it) stay as they are.
 *
 * Who may signal follows posting: any signed-in account the mentor rules allow in the group (see MentorAccess).
 */
@RestController
@RequestMapping("/api/groups/chat")
@CrossOrigin
public class GroupChatTypingController {

    private final GroupChatTypingService typingService;
    private final GroupsJpaRepository groupsRepository;
    private final PersonJpaRepository personRepository;
    private final MentorAccess mentorAccess;

    public GroupChatTypingController(GroupChatTypingService typingService, GroupsJpaRepository groupsRepository,
            PersonJpaRepository personRepository, MentorAccess mentorAccess) {
        this.typingService = typingService;
        this.groupsRepository = groupsRepository;
        this.personRepository = personRepository;
        this.mentorAccess = mentorAccess;
    }

    @PostMapping("/{groupId}/typing")
    public ResponseEntity<Object> typing(@AuthenticationPrincipal UserDetails userDetails, @PathVariable Long groupId) {
        Person person = currentPerson(userDetails);
        if (person == null) {
            return new ResponseEntity<>(Map.of("error", "User not authenticated"), HttpStatus.UNAUTHORIZED);
        }
        Optional<Groups> group = groupsRepository.findById(groupId);
        if (group.isEmpty()) {
            return new ResponseEntity<>(HttpStatus.NOT_FOUND);
        }
        Optional<MentorRules.Refusal> refusal = mentorAccess.toUse(person, group.get());
        if (refusal.isPresent()) {
            return refusal.get().toResponse();
        }
        typingService.started(groupId, person);
        return new ResponseEntity<>(HttpStatus.NO_CONTENT);
    }

    /** Stopping needs no group check: only a start that went out (and so passed the checks) has a stop to send. */
    @DeleteMapping("/{groupId}/typing")
    public ResponseEntity<Object> stoppedTyping(@AuthenticationPrincipal UserDetails userDetails,
            @PathVariable Long groupId) {
        Person person = currentPerson(userDetails);
        if (person == null) {
            return new ResponseEntity<>(Map.of("error", "User not authenticated"), HttpStatus.UNAUTHORIZED);
        }
        typingService.stopped(groupId, person);
        return new ResponseEntity<>(HttpStatus.NO_CONTENT);
    }

    private Person currentPerson(UserDetails userDetails) {
        return userDetails == null ? null : personRepository.findByUid(userDetails.getUsername());
    }
}
