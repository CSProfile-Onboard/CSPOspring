package com.open.spring.mvc.groups;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.IncorrectResultSizeDataAccessException;
import org.springframework.test.util.ReflectionTestUtils;

import com.open.spring.mvc.groups.CapstoneMentorGroups.Outcome;
import com.open.spring.mvc.groups.CapstoneMentorGroups.Status;
import com.open.spring.mvc.person.Person;
import com.open.spring.mvc.person.PersonJpaRepository;

/**
 * A mentor approved for a Capstone project is put in the project's group chat.
 *
 * <p>FAKE TEST DATA: every person, group and project is made up, and its name starts with fake-test.
 */
class CapstoneMentorGroupsTest {

    private static final String PROJECT = "/capstone/fake-test-project/";
    private static final String GROUP = "fake-test-team";

    private final GroupsJpaRepository groups = mock(GroupsJpaRepository.class);
    private final PersonJpaRepository people = mock(PersonJpaRepository.class);
    private final ClassGroupMembershipService classGroups = mock(ClassGroupMembershipService.class);
    private final CapstoneGroupMap map = new CapstoneGroupMap("{\"" + PROJECT + "\": \"" + GROUP + "\"}");
    private CapstoneMentorGroups service;
    private Person mentor;
    private Person teacher;

    private static Person person(long id, String uid, String... roles) {
        Person person = new Person();
        ReflectionTestUtils.setField(person, "id", id);
        person.setUid(uid);
        person.setName("Fake Test " + uid);
        person.setRoles(new ArrayList<>(List.of(roles)));
        return person;
    }

    private Groups group(Person... members) {
        Groups group = new Groups(GROUP, "1", "fake-test-course", new ArrayList<>(List.of(members)));
        when(groups.findByName(GROUP)).thenReturn(Optional.of(group));
        return group;
    }

    @BeforeEach
    void setUp() {
        service = new CapstoneMentorGroups(map, groups, people, classGroups);
        mentor = person(10, "fake-test-mentor", "ROLE_MENTOR");
        teacher = person(1, "fake-test-teacher", "ROLE_TEACHER");
        when(people.findById(10L)).thenReturn(Optional.of(mentor));
        when(people.findByUid("fake-test-teacher")).thenReturn(teacher);
    }

    @Test
    void anApprovedMentorIsAddedToTheProjectsGroup() {
        Groups team = group(person(2, "fake-test-student-1", "ROLE_STUDENT"), person(3, "fake-test-student-2", "ROLE_STUDENT"));
        Outcome outcome = service.addApprovedMentor(10L, PROJECT, "fake-test-teacher");
        assertEquals(Status.ADDED, outcome.status());
        assertEquals(GROUP, outcome.group());
        assertNull(outcome.warning());
        assertTrue(team.getGroupMembers().contains(mentor));
        verify(groups).save(team);
    }

    @Test
    void aGroupWithFewerThanTwoStudentsIsStillJoinedSoTheTeamSizeRuleDoesNotStopTheAdd() {
        for (Person[] members : new Person[][] {{}, {person(2, "fake-test-student-1", "ROLE_STUDENT")}}) {
            Groups team = group(members);
            Outcome outcome = service.addApprovedMentor(10L, PROJECT, "fake-test-teacher");
            assertEquals(Status.ADDED, outcome.status(), "members: " + members.length);
            assertTrue(team.getGroupMembers().contains(mentor));
            team.getGroupMembers().remove(mentor);
        }
    }

    @Test
    void aMentorAlreadyInTheGroupIsLeftAlone() {
        Groups team = group(person(2, "fake-test-student-1", "ROLE_STUDENT"), mentor);
        Outcome outcome = service.addApprovedMentor(10L, PROJECT, "fake-test-teacher");
        assertEquals(Status.ALREADY_IN, outcome.status());
        assertEquals(1, team.getGroupMembers().stream().filter(member -> member.getId().equals(10L)).count());
        verify(groups, never()).save(any());
    }

    @Test
    void aProjectWithNoGroupInTheFileIsAWarningAndChangesNothing() {
        Outcome outcome = service.addApprovedMentor(10L, "/capstone/fake-test-other/", "fake-test-teacher");
        assertEquals(Status.NOT_ADDED, outcome.status());
        assertTrue(outcome.warning().contains("/capstone/fake-test-other/") && outcome.warning().contains("capstone_groups.json"), outcome.warning());
        verify(groups, never()).findByName(anyString());
        verify(groups, never()).save(any());
    }

    @Test
    void aGroupThatDoesNotExistYetIsAWarningThatNamesIt() {
        when(groups.findByName(GROUP)).thenReturn(Optional.empty());
        Outcome outcome = service.addApprovedMentor(10L, PROJECT, "fake-test-teacher");
        assertEquals(Status.NOT_ADDED, outcome.status());
        assertEquals(GROUP, outcome.group());
        assertTrue(outcome.warning().contains("There is no group named \"" + GROUP + "\""), outcome.warning());
        verify(groups, never()).save(any());
    }

    @Test
    void twoGroupsWithOneNameAreAWarning() {
        when(groups.findByName(GROUP)).thenThrow(new IncorrectResultSizeDataAccessException(1, 2));
        Outcome outcome = service.addApprovedMentor(10L, PROJECT, "fake-test-teacher");
        assertEquals(Status.NOT_ADDED, outcome.status());
        assertTrue(outcome.warning().contains("More than one group"), outcome.warning());
    }

    @Test
    void aClassGroupIsNeverJoinedByAMentor() {
        group(person(2, "fake-test-student-1", "ROLE_STUDENT"), person(3, "fake-test-student-2", "ROLE_STUDENT"));
        when(classGroups.isClassGroup(GROUP)).thenReturn(true);
        Outcome outcome = service.addApprovedMentor(10L, PROJECT, "fake-test-teacher");
        assertEquals(Status.NOT_ADDED, outcome.status());
        assertTrue(outcome.warning().contains("class groups"), outcome.warning());
        verify(groups, never()).save(any());
    }

    @Test
    void anAccountThatIsNotAVerifiedMentorIsNotAdded() {
        group(person(2, "fake-test-student-1", "ROLE_STUDENT"));
        Person student = person(11, "fake-test-not-a-mentor", "ROLE_STUDENT");
        Person staff = person(12, "fake-test-teacher-mentor", "ROLE_MENTOR", "ROLE_TEACHER");
        when(people.findById(11L)).thenReturn(Optional.of(student));
        when(people.findById(12L)).thenReturn(Optional.of(staff));
        for (long id : new long[] {11L, 12L}) {
            Outcome outcome = service.addApprovedMentor(id, PROJECT, "fake-test-teacher");
            assertEquals(Status.NOT_ADDED, outcome.status());
            assertTrue(outcome.warning().contains("not a verified mentor"), outcome.warning());
        }
        verify(groups, never()).save(any());
    }

    @Test
    void aMentorCanNotBeTheOneWhoAddsAMentor() {
        group(person(2, "fake-test-student-1", "ROLE_STUDENT"));
        when(people.findByUid("fake-test-other-mentor")).thenReturn(person(13, "fake-test-other-mentor", "ROLE_MENTOR"));
        Outcome outcome = service.addApprovedMentor(10L, PROJECT, "fake-test-other-mentor");
        assertEquals(Status.NOT_ADDED, outcome.status());
        verify(groups, never()).save(any());
    }

    @Test
    void aMentorThatCanNotBeFoundIsAWarning() {
        Outcome outcome = service.addApprovedMentor(99L, PROJECT, "fake-test-teacher");
        assertEquals(Status.NOT_ADDED, outcome.status());
        assertFalse(outcome.warning().isBlank());
        assertEquals(Status.NOT_ADDED, service.addApprovedMentor(null, PROJECT, "fake-test-teacher").status());
    }

    @Test
    void theApplicationsContainerWiresTheMapAndTheService() {
        new org.springframework.boot.test.context.runner.ApplicationContextRunner()
                .withBean(GroupsJpaRepository.class, () -> groups)
                .withBean(PersonJpaRepository.class, () -> people)
                .withBean(ClassGroupMembershipService.class, () -> classGroups)
                .withUserConfiguration(CapstoneGroupMap.class, CapstoneMentorGroups.class)
                .run(context -> {
                    assertTrue(context.getStartupFailure() == null, String.valueOf(context.getStartupFailure()));
                    assertFalse(context.getBean(CapstoneGroupMap.class).all().isEmpty(), "the committed file is read at startup");
                    assertTrue(context.getBeansOfType(CapstoneMentorGroups.class).size() == 1);
                });
    }
}
