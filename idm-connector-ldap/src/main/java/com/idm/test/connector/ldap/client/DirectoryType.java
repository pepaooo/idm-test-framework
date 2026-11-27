package com.idm.test.connector.ldap.client;

import java.util.Locale;

/**
 * What kind of directory a configured one is ({@code idm.test.directories.<name>.type}). A directory
 * without a type is plain LDAP and behaves as it always did; {@code active-directory} turns on what
 * Active Directory needs (ITF-33): referrals ignored, {@code unicodePwd} passwords, account state.
 */
public enum DirectoryType {
    LDAP(""),
    ACTIVE_DIRECTORY("active-directory");

    private final String settingValue;

    DirectoryType(String settingValue) {
        this.settingValue = settingValue;
    }

    /** The value written in the settings; empty for plain LDAP, which is written by leaving the key out. */
    public String settingValue() {
        return settingValue;
    }

    /**
     * The type a directory's settings name.
     *
     * @throws IllegalStateException for a value other than {@code active-directory}, naming the directory
     */
    public static DirectoryType parse(String directory, String value) {
        if (value == null || value.isBlank()) {
            return LDAP;
        }
        if (ACTIVE_DIRECTORY.settingValue.equals(value.trim().toLowerCase(Locale.ROOT))) {
            return ACTIVE_DIRECTORY;
        }
        throw new IllegalStateException("idm.test.directories." + directory + ".type '" + value
                + "' is not supported; use active-directory or leave it out");
    }
}
