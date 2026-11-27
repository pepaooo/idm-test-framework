package com.idm.test.connector.ldap.client;

/**
 * How a login check ended (ITF-33). Active Directory says why it refused a bind; it gives the
 * reasons other than "wrong password" only when the password was right, so only
 * {@link #WRONG_PASSWORD} raises its bad-password count toward lockout.
 */
public enum LoginOutcome {
    /** The password logged in. */
    ACCEPTED,
    /** The password is right; the account must change it at next logon (AD 773). */
    ACCEPTED_MUST_CHANGE,
    /** The password is right but has expired (AD 532). */
    ACCEPTED_EXPIRED,
    /** The password is wrong (AD 52e; elsewhere, invalid credentials). */
    WRONG_PASSWORD,
    /** The account is disabled; the password is right (AD 533). */
    DISABLED,
    /** The account is locked out (AD 775). */
    LOCKED,
    /** The account has expired; the password is right (AD 701). */
    ACCOUNT_EXPIRED,
    /** Anything else: the directory could not be reached, or refused for another reason. */
    OTHER;

    /** Whether this outcome says the password itself was right. */
    public boolean passwordRight() {
        return this == ACCEPTED || this == ACCEPTED_MUST_CHANGE || this == ACCEPTED_EXPIRED
                || this == DISABLED || this == ACCOUNT_EXPIRED;
    }

    /** Whether this outcome raises the directory's bad-password count. */
    public boolean countsTowardLockout() {
        return this == WRONG_PASSWORD;
    }
}
