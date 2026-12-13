package com.idm.test.wiring;

/**
 * A {@code -Dscenario} / {@code --scenario} pattern: {@code file-glob} or {@code file-glob#case-glob},
 * split at the first {@code #}. {@code testCase} is null when the pattern has no {@code #}.
 */
public record ScenarioPattern(String file, String testCase) {

    /** @throws ScenarioGlob.InvalidPatternException when there is a {@code #} but nothing after it */
    public static ScenarioPattern parse(String pattern) {
        int hash = pattern.indexOf('#');
        if (hash < 0) {
            return new ScenarioPattern(pattern, null);
        }
        String testCase = pattern.substring(hash + 1);
        if (testCase.isEmpty()) {
            throw new ScenarioGlob.InvalidPatternException(pattern, "nothing follows the '#'", null);
        }
        return new ScenarioPattern(pattern.substring(0, hash), testCase);
    }
}
