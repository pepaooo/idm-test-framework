package com.idm.test.engine.model;

import java.util.Map;

/**
 * How one fixture is produced.
 *
 * @param generate a generator name such as "random-user", or null for literals only
 * @param values   literal values, which override anything the generator produced
 * @param password the rules for the generated password ({@code length}, {@code policy}, …), or null
 *                 for the default rules (ITF-78)
 */
public record FixtureSpec(String generate, Map<String, Object> values, Map<String, Object> password) {

    /** A fixture whose generated password follows the default rules. */
    public FixtureSpec(String generate, Map<String, Object> values) {
        this(generate, values, null);
    }
}
