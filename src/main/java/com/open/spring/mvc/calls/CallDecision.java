package com.open.spring.mvc.calls;

/**
 * What the safety rules say about someone asking to join: ALLOW, or WAIT / DENY with the reason the
 * page shows. listed marks a call of one adult and one minor.
 */
public record CallDecision(Outcome outcome, String reason, boolean listed) {

    public enum Outcome { ALLOW, WAIT, DENY }

    static CallDecision refused(Outcome outcome, String reason) {
        return new CallDecision(outcome, reason, false);
    }
}
