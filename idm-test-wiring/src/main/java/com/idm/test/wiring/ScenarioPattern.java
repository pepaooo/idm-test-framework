package com.idm.test.wiring;

import java.util.List;

/**
 * A {@code -Dscenario} / {@code --scenario} pattern: {@code file-glob} or {@code file-glob#case-glob},
 * split at the first {@code #}. {@code testCase} is null when the pattern has no {@code #}.
 */
public record ScenarioPattern(String file, String testCase) {

    /**
     * Splits at the first {@code #} that is not escaped by a backslash, so {@link ScenarioGlob#escape}
     * and this agree. Both globs are checked here.
     *
     * @throws ScenarioGlob.InvalidPatternException for a {@code #} with nothing after it, or a bad glob
     */
    public static ScenarioPattern parse(String pattern) {
        int hash = -1;
        for (int i = 0; i < pattern.length(); i++) {
            char c = pattern.charAt(i);
            if (c == '\\') {
                i++;
            } else if (c == '#') {
                hash = i;
                break;
            }
        }
        if (hash < 0) {
            ScenarioGlob.select(List.of(), pattern);
            return new ScenarioPattern(pattern, null);
        }
        String file = pattern.substring(0, hash);
        String testCase = pattern.substring(hash + 1);
        if (testCase.isEmpty()) {
            throw new ScenarioGlob.InvalidPatternException(pattern, "nothing follows the '#'", null);
        }
        ScenarioGlob.select(List.of(), file);
        ScenarioGlob.compileCase(testCase);
        return new ScenarioPattern(file, testCase);
    }
}
