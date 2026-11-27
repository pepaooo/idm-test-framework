package com.idm.test.engine.steps;

import com.idm.test.connector.ldap.client.AccountControl;
import com.idm.test.connector.ldap.client.AdPassword;
import com.idm.test.connector.ldap.client.DirectorySettings;
import com.idm.test.engine.spi.Message;
import com.idm.test.engine.spi.StepOutcome;

import java.util.Map;

/**
 * A write step's Active Directory parameters (ITF-33): {@code password:}, written to
 * {@code unicodePwd}, and {@code enabled:}, the "disabled" flag of {@code userAccountControl}.
 * Every rule is checked here, before any I/O, and a broken one is a final failure: no wait can
 * change the directory's type, its URL or the scenario's text. No message quotes the password.
 */
final class AdAccountParams {

    static final String PASSWORD = "password";
    static final String ENABLED = "enabled";

    private final String password;
    private final Boolean enabled;
    private final StepOutcome failure;
    /** The scenario wrote userAccountControl itself, so the step writes none of its own. */
    private final boolean accountControlGiven;

    private AdAccountParams(String password, Boolean enabled, StepOutcome failure) {
        this(password, enabled, failure, false);
    }

    private AdAccountParams(String password, Boolean enabled, StepOutcome failure, boolean accountControlGiven) {
        this.password = password;
        this.enabled = enabled;
        this.failure = failure;
        this.accountControlGiven = accountControlGiven;
    }

    /**
     * @param attributes the step's {@code attributes:}, or null
     * @param creating   true for ldap.create, where {@code enabled: true} needs a password
     */
    static AdAccountParams read(String step, Map<String, Object> params, Map<String, Object> attributes,
                                DirectorySettings settings, Object where, boolean creating) {
        boolean hasPassword = params.containsKey(PASSWORD);
        boolean hasEnabled = params.containsKey(ENABLED);
        if (!hasPassword && !hasEnabled) {
            return new AdAccountParams(null, null, null);
        }
        if (!settings.activeDirectory()) {
            return refused(Message.of("step.ldap.ad.notActiveDirectory", step, where, hasPassword ? PASSWORD : ENABLED));
        }
        String password = null;
        if (hasPassword) {
            if (!(params.get(PASSWORD) instanceof String text) || text.isEmpty()) {
                return refused(Message.of("step.ldap.ad.passwordNotText", step, where));
            }
            if (!settings.ldaps()) {
                return refused(Message.of("step.ldap.ad.needsLdaps", step, where, PASSWORD));
            }
            String named = named(attributes, AdPassword.ATTRIBUTE, "userPassword");
            if (named != null) {
                return refused(Message.of("step.ldap.ad.passwordAttribute", step, where, named));
            }
            password = text;
        }
        Boolean enabled = null;
        if (hasEnabled) {
            if (!(params.get(ENABLED) instanceof Boolean flag)) {
                return refused(Message.of("step.ldap.ad.enabledNotBoolean", step, where));
            }
            if (named(attributes, AccountControl.ATTRIBUTE) != null) {
                return refused(Message.of("step.ldap.ad.enabledAndAccountControl", step, where));
            }
            if (creating && flag && password == null) {
                return refused(Message.of("step.ldap.ad.enabledNeedsPassword", step, where));
            }
            enabled = flag;
        }
        return new AdAccountParams(password, enabled, null, named(attributes, AccountControl.ATTRIBUTE) != null);
    }

    /** The first of {@code names} that {@code attributes} has, ignoring case, as the scenario wrote it. */
    private static String named(Map<String, Object> attributes, String... names) {
        if (attributes == null) {
            return null;
        }
        for (String key : attributes.keySet()) {
            for (String name : names) {
                if (name.equalsIgnoreCase(key)) {
                    return key;
                }
            }
        }
        return null;
    }

    private static AdAccountParams refused(Message message) {
        return new AdAccountParams(null, null, StepOutcome.finalFailure(message));
    }

    boolean isFailure() {
        return failure != null;
    }

    StepOutcome failure() {
        return failure;
    }

    /** The password to write, or null. */
    String password() {
        return password;
    }

    /** The account state to set, or null to leave it. */
    Boolean enabled() {
        return enabled;
    }

    /**
     * The {@code userAccountControl} an ldap.create writes: 512 when enabled, 514 when disabled;
     * with no {@code enabled:}, enabled when a password is given (a scenario that gives one means
     * an account someone can use), else nothing, and AD's own default applies. When the scenario
     * writes {@code userAccountControl} itself (only possible without {@code enabled:}), its value
     * stands and the step writes none.
     */
    Integer createAccountControl() {
        if (accountControlGiven) {
            return null;
        }
        boolean on = enabled != null ? enabled : password != null;
        if (enabled == null && password == null) {
            return null;
        }
        return on ? AccountControl.NORMAL : AccountControl.withEnabled(AccountControl.NORMAL, false);
    }
}
