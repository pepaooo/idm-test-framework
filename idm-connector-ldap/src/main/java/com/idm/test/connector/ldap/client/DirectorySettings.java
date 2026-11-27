package com.idm.test.connector.ldap.client;

import java.util.Locale;

/**
 * What a connector knows about its directory beyond the template: its type, its URL (a login check
 * opens its own connection there) and its base DN (DNs in steps are relative to it).
 */
public record DirectorySettings(DirectoryType type, String url, String baseDn) {

    public DirectorySettings {
        type = type == null ? DirectoryType.LDAP : type;
    }

    /** A plain LDAP directory with no URL or base known: connectors built from a template alone. */
    public static DirectorySettings plain() {
        return new DirectorySettings(DirectoryType.LDAP, null, null);
    }

    public boolean activeDirectory() {
        return type == DirectoryType.ACTIVE_DIRECTORY;
    }

    /** Whether the URL is {@code ldaps://}: AD accepts passwords only over an encrypted connection. */
    public boolean ldaps() {
        return url != null && url.trim().toLowerCase(Locale.ROOT).startsWith("ldaps://");
    }
}
