package com.idm.test.connector.ldap.client;

import javax.naming.AuthenticationException;
import javax.naming.InvalidNameException;
import javax.naming.NamingException;
import javax.naming.ldap.LdapName;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** How a login check reads a refused bind, and the DN it binds as (ITF-33). */
public final class LoginCheck {

    /** AD's reason in a refused bind's message: {@code …AcceptSecurityContext error, data 52e, v1db1}. */
    private static final Pattern AD_DATA = Pattern.compile("data ([0-9a-fA-F]+)");

    private LoginCheck() {
    }

    public static LoginOutcome classify(DirectoryType type, NamingException e) {
        if (!(e instanceof AuthenticationException)) {
            return LoginOutcome.OTHER;
        }
        // AD's reason is read wherever it appears: an AD set up without type: still gives it.
        Matcher data = AD_DATA.matcher(String.valueOf(e.getMessage()));
        if (!data.find()) {
            return type == DirectoryType.ACTIVE_DIRECTORY ? LoginOutcome.OTHER : LoginOutcome.WRONG_PASSWORD;
        }
        return switch (data.group(1).toLowerCase(Locale.ROOT)) {
            case "52e" -> LoginOutcome.WRONG_PASSWORD;
            case "533" -> LoginOutcome.DISABLED;
            case "775" -> LoginOutcome.LOCKED;
            case "773" -> LoginOutcome.ACCEPTED_MUST_CHANGE;
            case "532" -> LoginOutcome.ACCEPTED_EXPIRED;
            case "701" -> LoginOutcome.ACCOUNT_EXPIRED;
            default -> LoginOutcome.OTHER;
        };
    }

    /** {@code relativeDn} under {@code baseDn}, parsed as DNs so escapes ({@code \,}) survive. */
    public static String fullDn(String relativeDn, String baseDn) {
        if (baseDn == null || baseDn.isBlank()) {
            return relativeDn;
        }
        try {
            LdapName full = new LdapName(baseDn);
            full.addAll(new LdapName(relativeDn));
            return full.toString();
        } catch (InvalidNameException e) {
            throw new IllegalArgumentException("not a DN: " + e.getMessage(), e);
        }
    }
}
