package com.idm.test.connector.exec.client;

/**
 * A command as it will run, with its definition as written and the hash of that: what an approval on
 * this machine must match before it runs (ADR 0008). A command with a host carries it, or {@code null} for
 * {@link #host()} when its host is not declared; its hash covers the host (ADR 0009). Show {@link #asWritten()}, never {@link #definition()}:
 * the definition as it runs holds resolved secrets.
 */
public record RegisteredCommand(CommandDefinition definition, CommandDefinition asWritten, String hash,
                                RegisteredHost host) {

    /**
     * @param resolved  the definition with its secret references resolved, as it will run
     * @param asWritten the same definition as written in the settings, {@code ${NAME}} kept
     */
    public static RegisteredCommand of(CommandDefinition resolved, CommandDefinition asWritten) {
        return new RegisteredCommand(resolved, asWritten, DefinitionHash.of(asWritten), null);
    }

    /** A command that runs on {@code host} ({@code null} when its host is not declared). */
    public static RegisteredCommand of(CommandDefinition resolved, CommandDefinition asWritten, RegisteredHost host) {
        return new RegisteredCommand(resolved, asWritten,
                DefinitionHash.of(asWritten, asWritten.host(), host == null ? null : host.asWritten()), host);
    }
}
