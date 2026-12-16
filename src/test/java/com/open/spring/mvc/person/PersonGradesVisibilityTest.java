package com.open.spring.mvc.person;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * Who sees whose grades on the endpoints that return people: an account sees only its own, and a role in
 * person.grade-viewer-roles sees everyone's.
 *
 * <p>FAKE TEST DATA: every person here is made up, and its uid starts with fake-test. No database, no server.
 */
class PersonGradesVisibilityTest {

    private static final String MINE = "fake-test-me";
    private static final String OTHERS = "fake-test-other";

    private static Person fakePerson(long id, String uid) {
        Person person = new Person();
        ReflectionTestUtils.setField(person, "id", id);
        ReflectionTestUtils.setField(person, "uid", uid);
        ReflectionTestUtils.setField(person, "gradesJson", new ArrayList<>(List.of(Map.of("assignment", "FAKE-TEST-GRADE-" + uid))));
        return person;
    }

    private static List<Person> fakePeople() {
        return new ArrayList<>(List.of(fakePerson(1, MINE), fakePerson(2, OTHERS)));
    }

    private static MockMvc mvcWith(List<String> gradeViewerRoles) {
        PersonJpaRepository repository = mock(PersonJpaRepository.class);
        when(repository.findAllByOrderByNameAsc()).thenAnswer(call -> fakePeople());
        when(repository.findByNameContainingIgnoreCaseOrEmailContainingIgnoreCase(anyString(), anyString())).thenAnswer(call -> fakePeople());
        when(repository.findById(anyLong())).thenAnswer(call -> Optional.of(fakePerson(2, OTHERS)));
        when(repository.findByUid(OTHERS)).thenAnswer(call -> fakePerson(2, OTHERS));
        PersonApiController controller = new PersonApiController();
        ReflectionTestUtils.setField(controller, "repository", repository);
        ReflectionTestUtils.setField(controller, "gradeViewerRoles", gradeViewerRoles);
        return MockMvcBuilders.standaloneSetup(controller).build();
    }

    private static Authentication signedInAs(String role) {
        return UsernamePasswordAuthenticationToken.authenticated(MINE, null, List.of(new SimpleGrantedAuthority(role)));
    }

    /** The six requests that return a person or a list of people. */
    private static Map<String, MockHttpServletRequestBuilder> requests() {
        return Map.of(
                "GET /api/person/{id}", get("/api/person/2"),
                "GET /api/person/uid/{uid}", get("/api/person/uid/" + OTHERS),
                "GET /api/people", get("/api/people"),
                "GET /api/people/search", get("/api/people/search?query=fake-test"),
                "GET /api/people/page/{personId}", get("/api/people/page/0?pageSize=10"),
                "POST /api/people/search", post("/api/people/search").contentType(MediaType.APPLICATION_JSON).content("{\"term\":\"fake-test\"}"));
    }

    private static boolean showsOthersGrades(MockMvc mvc, MockHttpServletRequestBuilder request, String role) throws Exception {
        var response = mvc.perform(request.principal(signedInAs(role))).andReturn().getResponse();
        assertEquals(200, response.getStatus());
        return response.getContentAsString().contains("FAKE-TEST-GRADE-" + OTHERS);
    }

    @Test
    void aStudentOrUserSeesNoOneElsesGradesOnAnyEndpoint() throws Exception {
        MockMvc mvc = mvcWith(List.of("ROLE_TEACHER", "ROLE_ADMIN"));
        for (String role : new String[] {"ROLE_STUDENT", "ROLE_USER"}) {
            for (var request : requests().entrySet()) {
                assertEquals(false, showsOthersGrades(mvc, request.getValue(), role), role + " on " + request.getKey());
            }
        }
    }

    @Test
    void aTeacherOrAdminSeesEveryonesGradesOnAnyEndpoint() throws Exception {
        MockMvc mvc = mvcWith(List.of("ROLE_TEACHER", "ROLE_ADMIN"));
        for (String role : new String[] {"ROLE_TEACHER", "ROLE_ADMIN"}) {
            for (var request : requests().entrySet()) {
                assertEquals(true, showsOthersGrades(mvc, request.getValue(), role), role + " on " + request.getKey());
            }
        }
    }

    @Test
    void anAccountStillSeesItsOwnGradesInAList() throws Exception {
        MockMvc mvc = mvcWith(List.of("ROLE_TEACHER", "ROLE_ADMIN"));
        var response = mvc.perform(get("/api/people").principal(signedInAs("ROLE_STUDENT"))).andReturn().getResponse();
        assertEquals(true, response.getContentAsString().contains("FAKE-TEST-GRADE-" + MINE));
    }

    @Test
    void withNoViewerRolesConfiguredNoOneSeesOthersGrades() throws Exception {
        MockMvc mvc = mvcWith(List.of());
        for (var request : requests().entrySet()) {
            assertEquals(false, showsOthersGrades(mvc, request.getValue(), "ROLE_ADMIN"), "ROLE_ADMIN on " + request.getKey());
        }
    }
}
