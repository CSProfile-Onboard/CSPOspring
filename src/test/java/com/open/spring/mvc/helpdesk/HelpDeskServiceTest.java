package com.open.spring.mvc.helpdesk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import com.open.spring.mvc.helpdesk.HelpDeskRules.ProfileInput;
import com.open.spring.mvc.helpdesk.HelpDeskRules.RequestInput;
import com.open.spring.mvc.helpdesk.HelpDeskRules.Status;
import com.open.spring.mvc.helpdesk.HelpDeskViews.ChangeEvent;
import com.open.spring.mvc.helpdesk.HelpDeskViews.HelperView;
import com.open.spring.mvc.helpdesk.HelpDeskViews.RequestView;
import com.open.spring.mvc.person.Person;

/** The service over in-memory repositories: what each step stores, who may take it, and what it announces. */
class HelpDeskServiceTest {

    private final Map<String, HelpRequestEntity> rows = new LinkedHashMap<>();
    private final Map<String, HelperProfileEntity> profileRows = new LinkedHashMap<>();
    private final List<Object> frames = new ArrayList<>();
    private HelpDeskService service;
    private long now = Instant.parse("2026-12-01T17:00:00Z").toEpochMilli();
    private Person ana;
    private Person ben;
    private Person cy;

    @BeforeEach
    void setUp() {
        HelpRequestJpaRepository requests = mock(HelpRequestJpaRepository.class);
        when(requests.save(any())).thenAnswer(call -> store(call.getArgument(0)));
        when(requests.saveAndFlush(any())).thenAnswer(call -> store(call.getArgument(0)));
        when(requests.findById(anyString())).thenAnswer(call -> Optional.ofNullable(rows.get(call.<String>getArgument(0))));
        org.mockito.Mockito.doAnswer(call -> rows.remove(call.<HelpRequestEntity>getArgument(0).getId()))
                .when(requests).delete(any());
        when(requests.findTop200ByStatusOrderByCreatedAtDesc(anyString())).thenAnswer(call -> newestFirst(
                rows.values().stream().filter(row -> row.getStatus().equals(call.getArgument(0))).toList()));
        when(requests.findTop200ByOrderByCreatedAtDesc()).thenAnswer(call -> newestFirst(List.copyOf(rows.values())));
        when(requests.findTop100ByRequesterUidOrderByCreatedAtDesc(anyString())).thenAnswer(call -> newestFirst(
                rows.values().stream().filter(row -> row.getRequesterUid().equals(call.getArgument(0))).toList()));
        when(requests.findTop100ByHelperUidOrderByCreatedAtDesc(anyString())).thenAnswer(call -> newestFirst(
                rows.values().stream().filter(row -> call.getArgument(0).equals(row.getHelperUid())).toList()));
        when(requests.countByRequesterUidAndStatus(anyString(), anyString())).thenAnswer(call -> rows.values().stream()
                .filter(row -> row.getRequesterUid().equals(call.getArgument(0)) && row.getStatus().equals(call.getArgument(1)))
                .count());

        HelperProfileJpaRepository profiles = mock(HelperProfileJpaRepository.class);
        when(profiles.findById(anyString())).thenAnswer(call -> Optional.ofNullable(profileRows.get(call.<String>getArgument(0))));
        when(profiles.save(any())).thenAnswer(call -> {
            HelperProfileEntity profile = call.getArgument(0);
            profileRows.put(profile.getUid(), profile);
            return profile;
        });
        when(profiles.findByAvailableTrueOrderByHelpedCountDescNameAsc()).thenAnswer(call -> profileRows.values().stream()
                .filter(HelperProfileEntity::isAvailable).toList());

        SimpMessagingTemplate template = new SimpMessagingTemplate((message, timeout) -> {
            if (HelpDeskService.TOPIC.equals(SimpMessageHeaderAccessor.getDestination(message.getHeaders()))) {
                frames.add(message.getPayload());
            }
            return true;
        });
        service = new HelpDeskService(requests, profiles, template);
        service.setClock(new Clock() {
            @Override
            public ZoneOffset getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return Instant.ofEpochMilli(now);
            }
        });
        ana = person(1L, "ana", "Ana Ruiz");
        ben = person(2L, "ben", "Ben Okafor");
        cy = person(3L, "cy", "Cy Lin");
    }

    private HelpRequestEntity store(HelpRequestEntity row) {
        rows.put(row.getId(), row);
        return row;
    }

    private static List<HelpRequestEntity> newestFirst(List<HelpRequestEntity> list) {
        return list.stream().sorted(Comparator.comparing(HelpRequestEntity::getCreatedAt).reversed()).toList();
    }

    private RequestView ask(Person who, String lesson, String part, String urgency) {
        now += 1000;
        // The course is the lesson path's first folder, as on the site: /csa/... is CSA.
        return service.ask(who, new RequestInput(lesson, "Lesson " + lesson, lesson.split("/")[1], part,
                "I am stuck on this part of the lesson.", urgency));
    }

    private static HttpStatus statusOf(Runnable action) {
        return HttpStatus.valueOf(assertThrows(ResponseStatusException.class, action::run).getStatusCode().value());
    }

    @Test
    void askingStoresAnOpenRequestUnderTheSignedInStudentAndAnnouncesIt() {
        RequestView view = ask(ana, "/csa/loops/", "Popcorn Hack 1", "high");

        assertEquals("open", view.status());
        assertEquals("high", view.urgency());
        assertEquals("ana", view.requester().uid());
        assertEquals("Ana Ruiz", view.requester().name());
        assertTrue(view.mine());
        assertNull(view.helper());
        assertEquals(List.of(new ChangeEvent("help-request", view.id(), "open", "csa", "/csa/loops/")), frames);
    }

    @Test
    void theBoardListsOpenRequestsMostUrgentThenLongestWaitingAndFilters() {
        RequestView first = ask(ana, "/csa/loops/", "Hack 1", "normal");
        RequestView urgent = ask(ben, "/csa/arrays/", "Hack 2", "high");
        RequestView second = ask(cy, "/csa/loops/", "Homework", "normal");
        ask(cy, "/csp/lists/", "Homework", "low");
        rows.get(ask(ben, "/csa/loops/", "Hack 3", "high").id()).setStatus(Status.RESOLVED.name());

        List<String> board = service.board(cy, Status.OPEN, "csa", null).stream().map(RequestView::id).toList();
        assertEquals(List.of(urgent.id(), first.id(), second.id()), board);

        List<String> lesson = service.board(cy, Status.OPEN, null, "/csa/loops/?context=topics").stream()
                .map(RequestView::id).toList();
        assertEquals(List.of(first.id(), second.id()), lesson);
        assertEquals(5, service.board(cy, null, null, null).size());
    }

    @Test
    void aStudentCanHaveOnlyFiveOpenRequests() {
        for (int i = 0; i < HelpDeskRules.MAX_OPEN_PER_PERSON; i++) {
            ask(ana, "/csa/lesson-" + i + "/", "Hack", "normal");
        }
        assertEquals(HttpStatus.CONFLICT, statusOf(() -> ask(ana, "/csa/six/", "Hack", "normal")));
    }

    @Test
    void claimingMatchesOneVolunteerAndRefusesYourOwnOrAnAlreadyMatchedRequest() {
        RequestView request = ask(ana, "/csa/loops/", "Hack 1", "normal");

        assertEquals(HttpStatus.CONFLICT, statusOf(() -> service.claim(ana, request.id())));
        HelpRequestEntity claimed = service.claim(ben, request.id());
        assertEquals("MATCHED", claimed.getStatus());
        assertEquals("ben", claimed.getHelperUid());
        assertEquals("Ben Okafor", claimed.getHelperName());
        assertEquals(HttpStatus.CONFLICT, statusOf(() -> service.claim(cy, request.id())));
        assertEquals(HttpStatus.NOT_FOUND, statusOf(() -> service.claim(cy, "missing")));
    }

    @Test
    void onlyTheTwoInAMatchSeeItsConversation() {
        RequestView request = ask(ana, "/csa/loops/", "Hack 1", "normal");
        service.claim(ben, request.id());
        service.attachConversation(request.id(), 42L);

        assertEquals(42L, service.view(ana, request.id()).conversationId());
        assertTrue(service.view(ben, request.id()).helping());
        assertEquals(42L, service.view(ben, request.id()).conversationId());
        assertNull(service.view(cy, request.id()).conversationId());
        assertEquals("matched", frames.stream().map(ChangeEvent.class::cast).toList().get(1).status());
    }

    @Test
    void resolvingIsForTheRequesterOrHelperAndCountsTowardTheHelpersProfile() {
        RequestView request = ask(ana, "/csa/loops/", "Hack 1", "normal");
        service.claim(ben, request.id());

        assertEquals(HttpStatus.FORBIDDEN, statusOf(() -> service.resolve(cy, request.id())));
        RequestView resolved = service.resolve(ben, request.id());
        assertEquals("resolved", resolved.status());
        assertEquals(now, resolved.resolvedAt());
        assertEquals(HttpStatus.CONFLICT, statusOf(() -> service.resolve(ana, request.id())));

        HelperView profile = service.profile(ben);
        assertEquals(1, profile.helpedCount());
        assertFalse(profile.available(), "counting help never lists someone who didn't offer");
    }

    @Test
    void aRequesterCanResolveTheirOwnOpenRequest() {
        RequestView request = ask(ana, "/csa/loops/", "Hack 1", "normal");
        assertEquals("resolved", service.resolve(ana, request.id()).status());
    }

    @Test
    void releasingPutsAMatchBackOnTheBoard() {
        RequestView request = ask(ana, "/csa/loops/", "Hack 1", "normal");
        assertEquals(HttpStatus.CONFLICT, statusOf(() -> service.release(ana, request.id())));
        service.claim(ben, request.id());
        service.attachConversation(request.id(), 42L);
        assertEquals(HttpStatus.FORBIDDEN, statusOf(() -> service.release(cy, request.id())));

        RequestView released = service.release(ben, request.id());

        assertEquals("open", released.status());
        assertNull(released.helper());
        assertNull(rows.get(request.id()).getConversationId());
        assertEquals(1, service.board(cy, Status.OPEN, null, null).size());
    }

    @Test
    void unclaimUndoesOnlyThatHelpersMatch() {
        RequestView request = ask(ana, "/csa/loops/", "Hack 1", "normal");
        service.claim(ben, request.id());

        service.unclaim(request.id(), "cy");
        assertEquals("MATCHED", rows.get(request.id()).getStatus());
        service.unclaim(request.id(), "ben");
        assertEquals("OPEN", rows.get(request.id()).getStatus());
        assertNull(rows.get(request.id()).getHelperUid());
    }

    @Test
    void withdrawingIsOnlyForTheRequesterBeforeAnyoneVolunteers() {
        RequestView request = ask(ana, "/csa/loops/", "Hack 1", "normal");
        assertEquals(HttpStatus.FORBIDDEN, statusOf(() -> service.withdraw(ben, request.id())));

        service.withdraw(ana, request.id());

        assertTrue(rows.isEmpty());
        assertEquals("removed", ((ChangeEvent) frames.get(frames.size() - 1)).status());

        RequestView matched = ask(ana, "/csa/loops/", "Hack 1", "normal");
        service.claim(ben, matched.id());
        assertEquals(HttpStatus.CONFLICT, statusOf(() -> service.withdraw(ana, matched.id())));
    }

    @Test
    void mineListsWhatYouAskedAndWhatYouHelpWith() {
        RequestView asked = ask(ana, "/csa/loops/", "Hack 1", "normal");
        RequestView other = ask(cy, "/csa/arrays/", "Hack 2", "normal");
        service.claim(ana, other.id());

        HelpDeskViews.MineView mine = service.mine(ana);

        assertEquals(List.of(asked.id()), mine.requested().stream().map(RequestView::id).toList());
        assertEquals(List.of(other.id()), mine.helping().stream().map(RequestView::id).toList());
    }

    @Test
    void aProfileIsEmptyUntilSavedAndOnlyAvailableHelpersAreListed() {
        assertFalse(service.profile(ben).saved());

        HelperView saved = service.saveProfile(ben, new ProfileInput("Ask me about loops", List.of("For loops", "FRQ 1"),
                List.of("csa"), true));
        service.saveProfile(cy, new ProfileInput("Busy this week", List.of("Lists"), List.of("csp"), false));

        assertTrue(saved.saved());
        assertEquals("Ben Okafor", saved.name());
        assertEquals(List.of("For loops", "FRQ 1"), saved.expertise());
        assertEquals(List.of("ben"), service.helpers(null).stream().map(HelperView::uid).toList());
        assertEquals(List.of(), service.helpers("csp"));
        assertEquals(List.of("ben"), service.helpers("CSA").stream().map(HelperView::uid).toList());
    }

    private static Person person(Long id, String uid, String name) {
        Person person = new Person();
        ReflectionTestUtils.setField(person, "id", id);
        person.setUid(uid);
        person.setName(name);
        return person;
    }
}
