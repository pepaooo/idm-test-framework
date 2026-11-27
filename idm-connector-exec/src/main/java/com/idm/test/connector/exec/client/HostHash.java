package com.idm.test.connector.exec.client;

/**
 * The SHA-256 of a host as written ({@code idmtest-host-v1}): what a host approval on this machine holds,
 * so the workbench's Test connection never logs in to a host nobody here approved (ADR 0009).
 */
public final class HostHash {

    private HostHash() {
    }

    public static String of(String name, HostDefinition asWritten) {
        StringBuilder text = new StringBuilder("idmtest-host-v1\n");
        DefinitionHash.host(text, name, asWritten);
        return DefinitionHash.sha256(text);
    }
}
