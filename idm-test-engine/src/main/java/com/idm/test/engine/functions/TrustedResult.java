package com.idm.test.engine.functions;

import com.idm.test.engine.spi.Message;

/**
 * How one trusted call or evaluation ended.
 *
 * @param value           the returned value as plain Java (String, Double, Boolean, Map, List or null)
 * @param returnedNothing whether it returned {@code undefined} or {@code null}
 * @param log             the {@code console.log} lines, cut at {@code Evidence.MAX_BODY_CHARS}; empty when none
 * @param durationMillis  from start to end, or to the timeout
 * @param timedOut        whether it was stopped (or left running) at its timeout
 * @param error           why it failed; null when it succeeded
 * @param location        where it failed in the library, for example {@code functions/hr/ids.js:3}; or null
 */
public record TrustedResult(Object value, boolean returnedNothing, String log, long durationMillis,
                            boolean timedOut, Message error, String location) {

    public boolean success() {
        return error == null;
    }
}
