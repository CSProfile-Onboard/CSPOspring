package com.open.spring.mvc.calls;

import java.time.Duration;

/** Runs the calls' delayed work (CallSupervisor's checks, a finished room) later and off the thread that asked for it. */
public interface CallScheduler {

    void schedule(Runnable task, Duration delay);
}
