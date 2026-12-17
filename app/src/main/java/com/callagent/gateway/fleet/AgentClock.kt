package com.callagent.gateway.fleet

import android.os.SystemClock

/**
 * Where the agent gets the time and waits.
 *
 * The timings of the agent's loop are the whole point of it: a report every
 * thirty seconds, a poll that never pauses for half a minute, a command that
 * is picked up within one poll.  None of that can be checked with the clock
 * of the phone — a test would have to wait half a minute for every step of
 * it.  A fake clock answers at once and moves the time on by itself, so the
 * same loop can be run through a whole minute in no time at all.
 *
 * The time it hands out is a monotonic one: the intervals of the agent have
 * to be the same length whatever the clock of the phone says, and a manual
 * change of the time — or a step of the network time — must not stretch
 * them.  The wall clock is still used where it belongs: the stamp of the
 * report.
 */
interface AgentClock {

    /** The time on the monotonic clock, in millis. */
    fun nowMs(): Long

    /** Wait for the given number of millis, then come back. */
    fun sleep(ms: Long)
}

/**
 * The clock of the phone: the monotonic time and a real sleep.
 *
 * The sleep is the one that may be interrupted, and the agent has to hear
 * about it: it is how the loop is told to stop.
 */
class SystemAgentClock : AgentClock {

    override fun nowMs(): Long = SystemClock.elapsedRealtime()

    override fun sleep(ms: Long) {
        Thread.sleep(ms)
    }
}
