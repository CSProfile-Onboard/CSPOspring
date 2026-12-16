package com.open.spring.mvc.loginactivity;

import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import lombok.RequiredArgsConstructor;

/**
 * The signed-in account's own sign-in attempts, for the Security card on the profile. Nobody
 * reads another account's: the uid always comes from the login.
 */
@RestController
@RequestMapping("/api/login-activity")
@RequiredArgsConstructor
public class LoginActivityApiController {

    private final LoginActivityService service;

    /** GET /api/login-activity: the latest attempts and the count of unseen failures. */
    @GetMapping
    public ResponseEntity<Map<String, Object>> activity(@AuthenticationPrincipal UserDetails user) {
        if (user == null) return new ResponseEntity<>(HttpStatus.UNAUTHORIZED);
        return ResponseEntity.ok(service.activity(user.getUsername()));
    }

    /** POST /api/login-activity/seen: the owner has looked, so failures so far are no longer new. */
    @PostMapping("/seen")
    public ResponseEntity<Void> seen(@AuthenticationPrincipal UserDetails user) {
        if (user == null) return new ResponseEntity<>(HttpStatus.UNAUTHORIZED);
        service.markSeen(user.getUsername());
        return ResponseEntity.noContent().build();
    }
}
