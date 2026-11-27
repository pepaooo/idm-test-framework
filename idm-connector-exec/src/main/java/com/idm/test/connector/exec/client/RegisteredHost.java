package com.idm.test.connector.exec.client;

import java.util.Optional;

/**
 * A host as a run will use it, with its settings as written and the hash of those (ADR 0009). When
 * {@link #problem()} is present the host is not usable and nothing connects to it. Show
 * {@link #asWritten()}, never {@link #resolved()}: it holds the credentials.
 */
public record RegisteredHost(String name, HostDefinition resolved, HostDefinition asWritten, String hash,
                             Optional<CommandProblem> problem) {

    /**
     * @param bindingProblem a problem found while binding (an override, a reference where a literal
     *                       belongs); the host rules are checked only when there is none
     */
    public static RegisteredHost of(String name, HostDefinition resolved, HostDefinition asWritten,
                                    Optional<CommandProblem> bindingProblem) {
        Optional<CommandProblem> problem = bindingProblem.isPresent() ? bindingProblem
                : HostRules.check(name, asWritten, resolved);
        return new RegisteredHost(name, resolved, asWritten, HostHash.of(name, asWritten), problem);
    }

    @Override
    public String toString() {
        return "RegisteredHost[name=" + name + ", asWritten=" + asWritten + ", problem=" + problem + "]";
    }
}
