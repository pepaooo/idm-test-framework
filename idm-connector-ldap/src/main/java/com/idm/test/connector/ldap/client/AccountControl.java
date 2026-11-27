package com.idm.test.connector.ldap.client;

import java.util.OptionalInt;

/**
 * Active Directory's {@code userAccountControl}: a set of flags in one number. The steps change
 * and check only the "account disabled" flag, leaving the others (password never expires, …) as
 * IdM or AD set them.
 */
public final class AccountControl {

    public static final String ATTRIBUTE = "userAccountControl";

    /** A normal, enabled account. */
    public static final int NORMAL = 512;

    /** The "account disabled" flag. */
    public static final int DISABLED_BIT = 0x2;

    private AccountControl() {
    }

    public static int withEnabled(int current, boolean enabled) {
        return enabled ? current & ~DISABLED_BIT : current | DISABLED_BIT;
    }

    public static boolean enabled(int value) {
        return (value & DISABLED_BIT) == 0;
    }

    /** The one number an attribute value holds; empty for null, a list, or anything else. */
    public static OptionalInt parse(Object attributeValue) {
        if (attributeValue instanceof Number number) {
            return OptionalInt.of(number.intValue());
        }
        if (attributeValue instanceof String text) {
            try {
                return OptionalInt.of(Integer.parseInt(text.trim()));
            } catch (NumberFormatException e) {
                return OptionalInt.empty();
            }
        }
        return OptionalInt.empty();
    }
}
