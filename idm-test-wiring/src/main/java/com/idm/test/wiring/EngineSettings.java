package com.idm.test.wiring;

import com.idm.test.engine.expr.EncryptionKeys;
import com.idm.test.utils.data.PasswordRules;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.Environment;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * The settings the Spring-free engine needs as plain values (ITF-78): the named password policies
 * ({@code idm.test.password-policies.<name>}) and the encryption keys
 * ({@code idm.test.encryption.<name>}).
 */
public final class EngineSettings {

    static final String POLICIES = "idm.test.password-policies";
    static final String ENCRYPTION = "idm.test.encryption";

    private EngineSettings() {
    }

    /** One policy as written; an unset property keeps the default rules' value. */
    public static class PolicySettings {
        private Integer length;
        private Integer upper;
        private Integer lower;
        private Integer digits;
        private Integer symbols;
        private String symbolSet;

        public Integer getLength() { return length; }
        public void setLength(Integer length) { this.length = length; }
        public Integer getUpper() { return upper; }
        public void setUpper(Integer upper) { this.upper = upper; }
        public Integer getLower() { return lower; }
        public void setLower(Integer lower) { this.lower = lower; }
        public Integer getDigits() { return digits; }
        public void setDigits(Integer digits) { this.digits = digits; }
        public Integer getSymbols() { return symbols; }
        public void setSymbols(Integer symbols) { this.symbols = symbols; }
        public String getSymbolSet() { return symbolSet; }
        public void setSymbolSet(String symbolSet) { this.symbolSet = symbolSet; }

        PasswordRules rules() {
            PasswordRules d = PasswordRules.DEFAULT;
            return new PasswordRules(or(length, d.length()), or(upper, d.upper()), or(lower, d.lower()),
                    or(digits, d.digits()), or(symbols, d.symbols()), symbolSet != null ? symbolSet : d.symbolSet());
        }

        private static int or(Integer value, int fallback) {
            return value != null ? value : fallback;
        }
    }

    /** One key as written. {@link #toString} never shows the key. */
    public static class KeySettings {
        private String key;
        private Integer nonceLength;
        private Integer tagLength;

        public String getKey() { return key; }
        public void setKey(String key) { this.key = key; }
        public Integer getNonceLength() { return nonceLength; }
        public void setNonceLength(Integer nonceLength) { this.nonceLength = nonceLength; }
        public Integer getTagLength() { return tagLength; }
        public void setTagLength(Integer tagLength) { this.tagLength = tagLength; }

        /** The problem's message key, or empty when usable. Never echoes the key. */
        Optional<String> problem() {
            return EncryptionKeys.problem(key, nonceLength, tagLength);
        }

        @Override
        public String toString() {
            return "KeySettings[key=***, nonceLength=" + nonceLength + ", tagLength=" + tagLength + "]";
        }
    }

    /** Every named policy, as rules; invalid ones are kept, for the guard to name. */
    public static Map<String, PasswordRules> passwordPolicies(Environment environment) {
        Map<String, PasswordRules> rules = new LinkedHashMap<>();
        policySettings(environment).forEach((name, settings) -> rules.put(name, settings.rules()));
        return rules;
    }

    /** Every usable key; one with a problem is left out, for the guard to name. */
    public static EncryptionKeys encryptionKeys(Environment environment) {
        Map<String, EncryptionKeys.Key> keys = new LinkedHashMap<>();
        keySettings(environment).forEach((name, settings) -> {
            if (settings.problem().isEmpty()) {
                keys.put(name, EncryptionKeys.key(settings.getKey(), settings.getNonceLength(), settings.getTagLength()));
            }
        });
        return EncryptionKeys.of(keys);
    }

    static Map<String, PolicySettings> policySettings(Environment environment) {
        return Binder.get(environment).bind(POLICIES, Bindable.mapOf(String.class, PolicySettings.class)).orElse(Map.of());
    }

    static Map<String, KeySettings> keySettings(Environment environment) {
        return Binder.get(environment).bind(ENCRYPTION, Bindable.mapOf(String.class, KeySettings.class)).orElse(Map.of());
    }

    /**
     * Makes a run's login secrets secret by value (ITF-78): each REST target's login password now, and
     * every token (bare and as its header) the authenticator obtains from now on. Every runner calls this
     * with the values it hands the engine.
     */
    public static void maskLogins(com.idm.test.connector.rest.client.RestAuthenticator authenticator,
                                  com.idm.test.connector.rest.config.RestProperties rest,
                                  com.idm.test.engine.result.SecretValues values) {
        authenticator.onToken(values::add);
        rest.getRest().values().stream()
                .filter(config -> config.getLogin() != null && config.getLogin().getPassword() != null)
                .forEach(config -> values.add(config.getLogin().getPassword()));
    }
}
