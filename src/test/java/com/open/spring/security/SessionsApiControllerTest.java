package com.open.spring.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;

import com.open.spring.mvc.person.Person;
import com.open.spring.mvc.person.PersonJpaRepository;

/** Signing out everywhere else ends the account's old tokens and sessions, and keeps this browser in. */
class SessionsApiControllerTest {

    private final PersonJpaRepository people = mock(PersonJpaRepository.class);
    private final JwtTokenUtil tokens = mock(JwtTokenUtil.class);
    private final CookieFactory cookies = mock(CookieFactory.class);
    private final ActiveSessions sessions = mock(ActiveSessions.class);
    private final SessionsApiController controller = new SessionsApiController(people, tokens, cookies, sessions);

    private final UserDetails toby = User.withUsername("toby").password("x")
            .authorities(new SimpleGrantedAuthority("ROLE_STUDENT")).build();

    @Test
    void bumpsTokenVersionExpiresOtherSessionsAndIssuesAFreshCookie() {
        Person person = new Person();
        person.setUid("toby");
        person.setTokenVersion(4L);
        when(people.findByUid("toby")).thenReturn(person);
        when(tokens.generateToken(toby, List.of("ROLE_STUDENT"))).thenReturn("fresh-token");
        when(cookies.jwtCookie("fresh-token")).thenReturn(ResponseCookie.from("jwt_java_spring", "fresh-token").build());
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpSession session = new MockHttpSession(null, "this-browser");
        request.setSession(session);

        var answer = controller.revoke(toby, request);

        assertEquals(HttpStatus.OK, answer.getStatusCode());
        assertEquals(5L, person.getTokenVersion());
        verify(people).save(person);
        verify(sessions).expire("toby", "this-browser");
        assertTrue(answer.getHeaders().getFirst(HttpHeaders.SET_COOKIE).startsWith("jwt_java_spring=fresh-token"));
    }

    @Test
    void anUnknownAccountChangesNothing() {
        var answer = controller.revoke(toby, new MockHttpServletRequest());
        assertEquals(HttpStatus.UNAUTHORIZED, answer.getStatusCode());
        verify(tokens, never()).generateToken(any(), anyList());
    }

    @Test
    void noLoginIsRefused() {
        assertEquals(HttpStatus.UNAUTHORIZED, controller.revoke(null, new MockHttpServletRequest()).getStatusCode());
    }
}
