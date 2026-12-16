package com.open.spring.mvc.calls;

/** A room is IDLE until someone is connected to it and LIVE while anyone is (set from what Spring's connection to the room hears). */
public enum CallState {
    IDLE, LIVE
}
