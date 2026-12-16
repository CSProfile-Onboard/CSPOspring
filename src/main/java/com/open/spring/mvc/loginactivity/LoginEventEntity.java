package com.open.spring.mvc.loginactivity;

import java.time.Instant;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * One sign-in attempt at /authenticate on an account that exists: when, how it ended, and the
 * browser it came from. The account's owner reads them on their profile; a failure stays unseen
 * until they have looked.
 */
@Data
@NoArgsConstructor
@Entity(name = "LoginEvent")
@Table(name = "login_event")
public class LoginEventEntity {

    public static final String SUCCESS = "success";
    public static final String FAILURE = "failure";
    /** Refused without a password check, because too many wrong passwords locked the account. */
    public static final String LOCKED = "locked";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String uid;

    @Column(nullable = false)
    private Instant happenedAt;

    @Column(nullable = false, length = 10)
    private String outcome;

    /** The browser's User-Agent, cut to the column's length; null when it sent none. */
    private String userAgent;

    /** False for a failure the owner has not looked at yet; a success is always seen. */
    @Column(nullable = false)
    private boolean seen;

    LoginEventEntity(String uid, Instant happenedAt, String outcome, String userAgent) {
        this.uid = uid;
        this.happenedAt = happenedAt;
        this.outcome = outcome;
        this.userAgent = userAgent;
        this.seen = SUCCESS.equals(outcome);
    }
}
