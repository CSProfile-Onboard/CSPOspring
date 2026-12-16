package com.open.spring.security;

import java.util.List;
import java.util.Map;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import com.open.spring.mvc.person.Person;
import com.open.spring.mvc.person.PersonJpaRepository;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;

/**
 * Signs the account out on every other browser, from the Security card on the profile: for a
 * student who signed in on a school computer and walked away.
 */
@RestController
@RequiredArgsConstructor
public class SessionsApiController {

    private final PersonJpaRepository personJpaRepository;
    private final JwtTokenUtil jwtTokenUtil;
    private final CookieFactory cookieFactory;
    private final ActiveSessions activeSessions;

    /**
     * POST /api/sessions/revoke: bumps tokenVersion, which ends every JWT issued so far (the same
     * way a password change does), and expires the account's other form-login sessions. This
     * browser gets a fresh token in the answer, so it stays signed in.
     */
    @PostMapping("/api/sessions/revoke")
    public ResponseEntity<Map<String, String>> revoke(@AuthenticationPrincipal UserDetails user, HttpServletRequest request) {
        if (user == null) return new ResponseEntity<>(HttpStatus.UNAUTHORIZED);
        Person person = personJpaRepository.findByUid(user.getUsername());
        if (person == null) return new ResponseEntity<>(HttpStatus.UNAUTHORIZED);

        person.setTokenVersion((person.getTokenVersion() == null ? 0L : person.getTokenVersion()) + 1);
        personJpaRepository.save(person);
        HttpSession session = request.getSession(false);
        activeSessions.expire(person.getUid(), session == null ? null : session.getId());

        List<String> roles = user.getAuthorities().stream().map(GrantedAuthority::getAuthority).toList();
        String token = jwtTokenUtil.generateToken(user, roles);
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookieFactory.jwtCookie(token).toString())
                .body(Map.of("message", "Signed out everywhere else."));
    }
}
