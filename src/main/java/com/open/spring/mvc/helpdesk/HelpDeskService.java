package com.open.spring.mvc.helpdesk;

import java.time.Clock;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;

import org.springframework.http.HttpStatus;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

import com.open.spring.mvc.helpdesk.HelpDeskRules.CleanProfile;
import com.open.spring.mvc.helpdesk.HelpDeskRules.CleanRequest;
import com.open.spring.mvc.helpdesk.HelpDeskRules.ProfileInput;
import com.open.spring.mvc.helpdesk.HelpDeskRules.RequestInput;
import com.open.spring.mvc.helpdesk.HelpDeskRules.Status;
import com.open.spring.mvc.helpdesk.HelpDeskViews.ChangeEvent;
import com.open.spring.mvc.helpdesk.HelpDeskViews.HelperView;
import com.open.spring.mvc.helpdesk.HelpDeskViews.MineView;
import com.open.spring.mvc.helpdesk.HelpDeskViews.RequestView;
import com.open.spring.mvc.person.Person;

/**
 * The Help Desk's requests and helper profiles: asking, the board, a request's status (open, matched,
 * resolved), and the profiles students use to say what they can help with. Every rule failure is a
 * ResponseStatusException whose reason the page shows. Matching a volunteer, which also opens a direct message,
 * is HelpDeskMatcher's: this class only records it (claim, attachConversation, unclaim).
 *
 * Each change is announced on /topic/help-desk once it commits (HelpDeskViews.ChangeEvent).
 */
@Service
public class HelpDeskService {

    public static final String TOPIC = "/topic/help-desk";

    private static final Comparator<HelpRequestEntity> MOST_URGENT_THEN_LONGEST_WAITING = Comparator
            .comparing((HelpRequestEntity request) -> request.urgencyValue().ordinal(), Comparator.reverseOrder())
            .thenComparing(HelpRequestEntity::getCreatedAt);

    private final HelpRequestJpaRepository requests;
    private final HelperProfileJpaRepository profiles;
    private final SimpMessagingTemplate messagingTemplate;
    private Clock clock = Clock.systemUTC();

    public HelpDeskService(HelpRequestJpaRepository requests, HelperProfileJpaRepository profiles,
            SimpMessagingTemplate messagingTemplate) {
        this.requests = requests;
        this.profiles = profiles;
        this.messagingTemplate = messagingTemplate;
    }

    void setClock(Clock clock) {
        this.clock = clock;
    }

    /**
     * The board: requests with {@code status} (all of them when null), optionally for one course or one lesson
     * page. Open requests come most urgent first, then longest waiting; the rest newest first.
     */
    @Transactional(readOnly = true)
    public List<RequestView> board(Person viewer, Status status, String course, String lessonUrl) {
        String courseCode = HelpDeskRules.course(course);
        String lessonPath = lessonUrl == null || lessonUrl.isBlank() ? null : HelpDeskRules.lessonPath(lessonUrl);
        List<HelpRequestEntity> found = status == null
                ? requests.findTop200ByOrderByCreatedAtDesc()
                : requests.findTop200ByStatusOrderByCreatedAtDesc(status.name());
        Stream<HelpRequestEntity> matching = found.stream()
                .filter(request -> courseCode == null || courseCode.equals(request.getCourse()))
                .filter(request -> lessonPath == null || lessonPath.equals(request.getLessonUrl()));
        if (status == Status.OPEN) {
            matching = matching.sorted(MOST_URGENT_THEN_LONGEST_WAITING);
        }
        return matching.map(request -> RequestView.of(request, viewer.getUid())).toList();
    }

    /** The viewer's own requests and the ones they help with. */
    @Transactional(readOnly = true)
    public MineView mine(Person viewer) {
        return new MineView(
                requests.findTop100ByRequesterUidOrderByCreatedAtDesc(viewer.getUid()).stream()
                        .map(request -> RequestView.of(request, viewer.getUid())).toList(),
                requests.findTop100ByHelperUidOrderByCreatedAtDesc(viewer.getUid()).stream()
                        .map(request -> RequestView.of(request, viewer.getUid())).toList());
    }

    /** One request as the viewer sees it. */
    @Transactional(readOnly = true)
    public RequestView view(Person viewer, String id) {
        return RequestView.of(find(id), viewer.getUid());
    }

    /** Asks for help. At most MAX_OPEN_PER_PERSON open requests per student. */
    @Transactional
    public RequestView ask(Person requester, RequestInput input) {
        CleanRequest clean = HelpDeskRules.checkRequest(input);
        if (requests.countByRequesterUidAndStatus(requester.getUid(), Status.OPEN.name())
                >= HelpDeskRules.MAX_OPEN_PER_PERSON) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "You already have "
                    + HelpDeskRules.MAX_OPEN_PER_PERSON + " open requests. Resolve or withdraw one first.");
        }
        long now = clock.millis();
        HelpRequestEntity request = new HelpRequestEntity();
        request.setId(UUID.randomUUID().toString());
        request.setRequesterUid(requester.getUid());
        request.setRequesterName(requester.getName());
        request.setLessonUrl(clean.lessonPath());
        request.setLessonTitle(clean.lessonTitle());
        request.setCourse(clean.course());
        request.setPart(clean.part());
        request.setDescription(clean.description());
        request.setUrgency(clean.urgency().name());
        request.setStatus(Status.OPEN.name());
        request.setCreatedAt(now);
        request.setUpdatedAt(now);
        HelpRequestEntity saved = requests.save(request);
        announce(ChangeEvent.of(saved));
        return RequestView.of(saved, requester.getUid());
    }

    /**
     * Makes {@code helper} the helper of an open request: the first step of a match. Refused for your own request
     * and for one that is no longer open. The entity's version stops two volunteers both getting it.
     */
    @Transactional
    public HelpRequestEntity claim(Person helper, String id) {
        HelpRequestEntity request = find(id);
        if (request.getRequesterUid().equals(helper.getUid())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This is your own request.");
        }
        if (request.statusValue() != Status.OPEN) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Someone else is already helping with this one.");
        }
        long now = clock.millis();
        request.setStatus(Status.MATCHED.name());
        request.setHelperUid(helper.getUid());
        request.setHelperName(helper.getName());
        request.setMatchedAt(now);
        request.setUpdatedAt(now);
        return requests.saveAndFlush(request);
    }

    /** Records the direct message a match opened, and announces the match. */
    @Transactional
    public void attachConversation(String id, Long conversationId) {
        HelpRequestEntity request = find(id);
        request.setConversationId(conversationId);
        request.setUpdatedAt(clock.millis());
        announce(ChangeEvent.of(requests.save(request)));
    }

    /** Undoes a claim whose direct message could not be opened, so the request is open again. */
    @Transactional
    public void unclaim(String id, String helperUid) {
        requests.findById(id)
                .filter(request -> request.statusValue() == Status.MATCHED && helperUid.equals(request.getHelperUid()))
                .ifPresent(request -> {
                    reopen(request);
                    requests.save(request);
                });
    }

    /**
     * Marks a request resolved: by its requester (also while still open, when they worked it out) or its helper
     * (once matched). A resolved match counts toward the helper's profile.
     */
    @Transactional
    public RequestView resolve(Person viewer, String id) {
        HelpRequestEntity request = find(id);
        boolean requester = request.getRequesterUid().equals(viewer.getUid());
        boolean helper = viewer.getUid().equals(request.getHelperUid());
        if (!requester && !helper) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only the student who asked or their helper can resolve this.");
        }
        if (request.statusValue() == Status.RESOLVED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This request is already resolved.");
        }
        long now = clock.millis();
        request.setStatus(Status.RESOLVED.name());
        request.setResolvedAt(now);
        request.setUpdatedAt(now);
        if (request.getHelperUid() != null) {
            countHelp(request.getHelperUid(), request.getHelperName(), now);
        }
        HelpRequestEntity saved = requests.save(request);
        announce(ChangeEvent.of(saved));
        return RequestView.of(saved, viewer.getUid());
    }

    /**
     * Puts a matched request back on the board: the helper can't help after all, or the requester wants someone
     * else. The direct message stays in both people's Messages.
     */
    @Transactional
    public RequestView release(Person viewer, String id) {
        HelpRequestEntity request = find(id);
        boolean involved = request.getRequesterUid().equals(viewer.getUid())
                || viewer.getUid().equals(request.getHelperUid());
        if (!involved) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only the student who asked or their helper can do this.");
        }
        if (request.statusValue() != Status.MATCHED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Only a matched request can go back on the board.");
        }
        reopen(request);
        HelpRequestEntity saved = requests.save(request);
        announce(ChangeEvent.of(saved));
        return RequestView.of(saved, viewer.getUid());
    }

    /** Takes back an open request. Only its requester can, and only before anyone volunteers. */
    @Transactional
    public void withdraw(Person viewer, String id) {
        HelpRequestEntity request = find(id);
        if (!request.getRequesterUid().equals(viewer.getUid())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only the student who asked can withdraw this.");
        }
        if (request.statusValue() != Status.OPEN) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Someone is already helping; resolve it instead.");
        }
        requests.delete(request);
        announce(ChangeEvent.removed(request));
    }

    /** The viewer's own helper profile, empty before they save one. */
    @Transactional(readOnly = true)
    public HelperView profile(Person viewer) {
        return profiles.findById(viewer.getUid()).map(HelperView::of)
                .orElseGet(() -> HelperView.empty(viewer.getUid(), viewer.getName()));
    }

    /** Saves the viewer's helper profile; fields left null keep their saved values. */
    @Transactional
    public HelperView saveProfile(Person viewer, ProfileInput input) {
        HelperProfileEntity profile = profiles.findById(viewer.getUid()).orElseGet(() -> newProfile(viewer.getUid()));
        CleanProfile saved = new CleanProfile(profile.getBio() == null ? "" : profile.getBio(),
                HelpDeskRules.splitLines(profile.getExpertise()), HelpDeskRules.splitLines(profile.getCourses()),
                profile.isAvailable());
        CleanProfile clean = HelpDeskRules.checkProfile(input, saved);
        profile.setName(viewer.getName());
        profile.setBio(clean.bio());
        profile.setExpertise(HelpDeskRules.joinLines(clean.expertise()));
        profile.setCourses(HelpDeskRules.joinLines(clean.courses()));
        profile.setAvailable(clean.available());
        profile.setUpdatedAt(clock.millis());
        return HelperView.of(profiles.save(profile));
    }

    /** Students who say they are available to help, optionally only those who list {@code course}. */
    @Transactional(readOnly = true)
    public List<HelperView> helpers(String course) {
        String courseCode = HelpDeskRules.course(course);
        return profiles.findByAvailableTrueOrderByHelpedCountDescNameAsc().stream()
                .map(HelperView::of)
                .filter(helper -> courseCode == null || helper.courses().contains(courseCode))
                .toList();
    }

    HelpRequestEntity find(String id) {
        return requests.findById(Objects.requireNonNullElse(id, ""))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "That help request no longer exists."));
    }

    private void reopen(HelpRequestEntity request) {
        request.setStatus(Status.OPEN.name());
        request.setHelperUid(null);
        request.setHelperName(null);
        request.setConversationId(null);
        request.setMatchedAt(null);
        request.setUpdatedAt(clock.millis());
    }

    private void countHelp(String helperUid, String helperName, long now) {
        HelperProfileEntity profile = profiles.findById(helperUid).orElseGet(() -> {
            HelperProfileEntity created = newProfile(helperUid);
            created.setName(helperName == null ? helperUid : helperName);
            return created;
        });
        profile.setHelpedCount(profile.getHelpedCount() + 1);
        profile.setUpdatedAt(now);
        profiles.save(profile);
    }

    private HelperProfileEntity newProfile(String uid) {
        HelperProfileEntity profile = new HelperProfileEntity();
        profile.setUid(uid);
        profile.setBio("");
        profile.setExpertise("");
        profile.setCourses("");
        profile.setUpdatedAt(clock.millis());
        return profile;
    }

    /** Sends once the change commits, so no board refreshes to a change that rolled back. */
    private void announce(ChangeEvent event) {
        Runnable send = () -> messagingTemplate.convertAndSend(TOPIC, event);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    send.run();
                }
            });
        } else {
            send.run();
        }
    }
}
