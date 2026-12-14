package com.idm.test.engine;

import com.idm.test.engine.model.FixtureSpec;
import com.idm.test.engine.model.Scenario;
import com.idm.test.engine.model.ScenarioDocument;
import com.idm.test.engine.model.ScenarioGroup;
import com.idm.test.engine.model.StepSpec;
import com.idm.test.engine.model.TestCaseSpec;
import com.idm.test.engine.spi.Message;
import org.snakeyaml.engine.v2.exceptions.Mark;
import org.snakeyaml.engine.v2.exceptions.MarkedYamlEngineException;
import tools.jackson.core.JacksonException;
import tools.jackson.core.TokenStreamLocation;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Reads a scenario file into the model. Parsing only — see ScenarioValidator for checks.
 */
public final class ScenarioLoader {

    private static final YAMLMapper YAML = YAMLMapper.builder()
            // Jackson 3 rejects a second YAML document; Jackson 2 loaded the first and ignored the rest.
            .disable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    /** What may follow "found" in a YAML parser problem: never text from the file. */
    private static final Pattern PARSER_WORDING = Pattern.compile(
            " '(?:<[a-z ]+>|[-,{}\\[\\]?#:])'"
                    + "| (?:another document|unexpected end of stream|unexpected document separator"
                    + "|duplicate YAML directive|0)"
                    + "| character '\\\\t\\(TAB\\)' that cannot start any token\\..*");

    private static final Set<String> GROUP_KEYS =
            Set.of("name", "description", "fixtures", "setup", "cleanup", "tests");
    private static final Set<String> TEST_KEYS =
            Set.of("name", "description", "fixtures", "setup", "steps", "cleanup");

    private ScenarioLoader() {
    }

    /**
     * Loads a file that holds a single test. A group file is refused with {@code validation.load.isGroup};
     * use {@link #loadDocument} for either kind.
     *
     * @param yaml       the scenario file's contents; closed by this method
     * @param sourceName the file name, used in error messages
     */
    public static Scenario load(InputStream yaml, String sourceName) {
        return switch (loadDocument(yaml, sourceName)) {
            case ScenarioDocument.Single single -> single.scenario();
            case ScenarioGroup group -> throw new ValidationException(sourceName, Message.of("validation.load.isGroup"));
        };
    }

    /**
     * Loads a single-test file or a group file (one with top-level {@code tests:}). A source name that
     * holds {@code #} is refused with {@code validation.load.hashInName}: {@code #} selects a test case.
     *
     * @param yaml       the scenario file's contents; closed by this method
     * @param sourceName the file name, used in error messages
     */
    @SuppressWarnings("unchecked")
    public static ScenarioDocument loadDocument(InputStream yaml, String sourceName) {
        if (sourceName != null && sourceName.indexOf('#') >= 0) {
            // '#' separates a file from a test case in selections and test keys
            closeQuietly(yaml);
            throw new ValidationException(sourceName, Message.of("validation.load.hashInName"));
        }
        if (yaml == null) {
            throw new ValidationException(sourceName, Message.of("validation.load.notFound"));
        }

        Map<String, Object> root;
        try (InputStream in = yaml) {
            root = YAML.readValue(in, Map.class);
        } catch (JacksonException | IOException e) {
            throw parseError(sourceName, e);
        }

        if (root == null) {
            throw new ValidationException(sourceName, Message.of("validation.load.empty"));
        }

        String name = asString(root.get("name"));
        if (name == null || name.isBlank()) {
            throw new ValidationException(sourceName, Message.of("validation.load.nameRequired"));
        }

        if (root.containsKey("tests")) {
            return readGroup(root, name, sourceName);
        }
        return new ScenarioDocument.Single(new Scenario(
                name,
                asString(root.get("description")),
                readFixtures(root.get("fixtures"), sourceName),
                readSteps(root.get("steps"), sourceName, "steps", null, null),
                readSteps(root.get("cleanup"), sourceName, "cleanup", null, null)));
    }

    private static ScenarioGroup readGroup(Map<String, Object> root, String name, String sourceName) {
        if (root.containsKey("steps")) {
            throw new ValidationException(sourceName, Message.of("validation.load.stepsAndTests"));
        }
        for (String key : root.keySet()) {
            if (!GROUP_KEYS.contains(key)) {
                throw new ValidationException(sourceName, Message.of("validation.load.groupUnknownKey", key));
            }
        }
        if (!(root.get("tests") instanceof List<?> tests)) {
            throw new ValidationException(sourceName, Message.of("validation.load.testsNotList"));
        }
        if (tests.isEmpty()) {
            throw new ValidationException(sourceName, Message.of("validation.load.testsEmpty"));
        }

        List<TestCaseSpec> cases = new ArrayList<>();
        Set<String> names = new HashSet<>();
        for (int i = 0; i < tests.size(); i++) {
            cases.add(readTestCase(tests.get(i), i + 1, names, sourceName));
        }
        return new ScenarioGroup(
                name,
                asString(root.get("description")),
                readFixtures(root.get("fixtures"), sourceName),
                readSteps(root.get("setup"), sourceName, "setup", null, "group-setup"),
                readSteps(root.get("cleanup"), sourceName, "cleanup", null, "group-cleanup"),
                cases);
    }

    private static TestCaseSpec readTestCase(Object raw, int position, Set<String> names, String sourceName) {
        if (!(raw instanceof Map<?, ?> test)) {
            throw new ValidationException(sourceName, Message.of("validation.load.testNotMap", position));
        }
        String name = asString(test.get("name"));
        if (name == null || name.isBlank()) {
            throw new ValidationException(sourceName, Message.of("validation.load.testNameRequired", position));
        }
        if (name.indexOf('#') >= 0 || name.indexOf('\n') >= 0 || name.indexOf('\r') >= 0) {
            throw new ValidationException(sourceName, Message.of("validation.load.testNameInvalid", name));
        }
        if (!names.add(name)) {
            throw new ValidationException(sourceName, Message.of("validation.load.testNameDuplicate", name));
        }
        for (Object key : test.keySet()) {
            if (!TEST_KEYS.contains(String.valueOf(key))) {
                throw new ValidationException(sourceName, Message.of("validation.load.testUnknownKey", name, key));
            }
        }
        String path = "tests[" + position + "].";
        return new TestCaseSpec(
                name,
                asString(test.get("description")),
                readFixtures(test.get("fixtures"), sourceName),
                // setup: present with no value means no setup, like []; absent means the group's
                test.containsKey("setup") ? readSteps(test.get("setup"), sourceName, path + "setup", name, "setup")
                        : null,
                readSteps(test.get("steps"), sourceName, path + "steps", name, "steps"),
                readSteps(test.get("cleanup"), sourceName, path + "cleanup", name, "cleanup"));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, FixtureSpec> readFixtures(Object raw, String sourceName) {
        if (raw == null) {
            return Map.of();
        }
        if (!(raw instanceof Map<?, ?> fixtures)) {
            throw new ValidationException(sourceName, Message.of("validation.load.fixturesNotMap"));
        }

        Map<String, FixtureSpec> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : fixtures.entrySet()) {
            String fixtureName = entry.getKey().toString();
            if (!(entry.getValue() instanceof Map<?, ?> body)) {
                throw new ValidationException(sourceName, Message.of("validation.load.fixtureNotMap", fixtureName));
            }
            Object values = body.get("values");
            Map<String, Object> valuesMap;
            if (values == null) {
                valuesMap = Map.of();
            } else if (values instanceof Map<?, ?>) {
                valuesMap = (Map<String, Object>) values;
            } else {
                throw new ValidationException(sourceName, Message.of("validation.load.fixtureValuesNotMap",
                        fixtureName, values.getClass().getSimpleName()));
            }
            Object password = body.get("password");
            if (password != null && !(password instanceof Map<?, ?>)) {
                throw new ValidationException(sourceName, Message.of("validation.load.fixturePasswordNotMap",
                        fixtureName, password.getClass().getSimpleName()));
            }
            result.put(fixtureName, new FixtureSpec(
                    asString(body.get("generate")),
                    valuesMap,
                    (Map<String, Object>) password));
        }
        return result;
    }

    /**
     * Reads one section. {@code part} is null for a single-test file, else the part of the group it is
     * ({@code group-setup}, {@code group-cleanup}, or a test case's {@code setup}, {@code steps},
     * {@code cleanup}, with {@code testCase} its name), so a misshapen entry is framed by that part.
     */
    @SuppressWarnings("unchecked")
    private static List<StepSpec> readSteps(Object raw, String sourceName, String section, String testCase,
                                            String part) {
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> steps)) {
            throw new ValidationException(sourceName, Message.of("validation.load.sectionNotList", section));
        }

        List<StepSpec> result = new ArrayList<>();
        for (int i = 0; i < steps.size(); i++) {
            Object element = steps.get(i);
            boolean cleanup = section.endsWith("cleanup");
            if (!(element instanceof Map<?, ?> step) || step.size() != 1) {
                if (part != null) {
                    throw ValidationException.inTestCase(sourceName, testCase, part, new ValidationException.Where(
                            cleanup ? ValidationException.Section.CLEANUP : ValidationException.Section.STEP,
                            i, null, Message.of("validation.load.entryShape")));
                }
                throw new ValidationException(sourceName, Message.of(!cleanup
                        ? "validation.load.stepShape" : "validation.load.cleanupShape", i + 1));
            }

            Map.Entry<?, ?> only = step.entrySet().iterator().next();
            String stepType = only.getKey().toString();
            Object params = only.getValue();
            Map<String, Object> paramsMap;
            if (params == null) {
                paramsMap = Map.of();
            } else if (params instanceof Map<?, ?>) {
                paramsMap = (Map<String, Object>) params;
            } else {
                Message message = Message.of("validation.load.paramsNotMap", params.getClass().getSimpleName());
                if (part != null) {
                    throw ValidationException.inTestCase(sourceName, testCase, part, new ValidationException.Where(
                            cleanup ? ValidationException.Section.CLEANUP : ValidationException.Section.STEP,
                            i, stepType, message));
                }
                throw !cleanup
                        ? new ValidationException(sourceName, i, stepType, message)
                        : ValidationException.forCleanup(sourceName, i, stepType, message);
            }
            result.add(new StepSpec(stepType, paramsMap));
        }
        return result;
    }

    private static String asString(Object value) {
        return value == null ? null : value.toString();
    }
    /**
     * A YAML syntax error with the parser's description and position only. The parser's own message
     * quotes the offending line of the file, which may hold a password, so neither that message nor
     * the parser exception (whose message it is) is passed on.
     */
    private static ValidationException parseError(String sourceName, Exception e) {
        String description = null;
        int line = 0;
        int column = 0;
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof MarkedYamlEngineException marked) {
                description = Stream.of(marked.getContext(), withoutQuotedText(marked.getProblem()))
                        .filter(text -> text != null && !text.isBlank())
                        .map(String::strip)
                        .collect(Collectors.joining(": "));
                Mark mark = marked.getProblemMark().or(marked::getContextMark).orElse(null);
                if (mark != null) {
                    line = mark.getLine() + 1;
                    column = mark.getColumn() + 1;
                }
                break;
            }
            if (cause instanceof JacksonException jackson && description == null) {
                description = firstLine(jackson.getOriginalMessage());
                TokenStreamLocation location = jackson.getLocation();
                if (location != null && location.getLineNr() > 0) {
                    line = location.getLineNr();
                    column = Math.max(1, location.getColumnNr());
                }
            }
        }
        if (description == null || description.isBlank()) {
            description = e.getClass().getSimpleName();
        }
        Message problem = line > 0
                ? Message.of("validation.load.parse", description, line, column)
                : Message.of("validation.load.parseNoPosition", description);
        return new ValidationException(sourceName, problem);
    }

    /**
     * What the YAML parser says it found after the word "found" may be a piece of the value (a tag
     * handle, an escape sequence's characters, an alias or anchor name, one character), so it is kept
     * only when it is the parser's own wording: a token's name, a fixed phrase, or a TAB used for
     * indentation. Anything else is cut, keeping the text up to "found".
     */
    static String withoutQuotedText(String problem) {
        if (problem == null) {
            return null;
        }
        int at = problem.indexOf("found");
        if (at < 0) {
            return problem;
        }
        int end = at + "found".length();
        return PARSER_WORDING.matcher(problem.substring(end)).matches()
                ? problem
                : problem.substring(0, end) + " text from the file (left out)";
    }

    /** Jackson's own messages may carry a source excerpt on later lines. */
    private static String firstLine(String text) {
        if (text == null) {
            return null;
        }
        int end = text.indexOf('\n');
        return (end >= 0 ? text.substring(0, end) : text).strip();
    }

    private static void closeQuietly(InputStream yaml) {
        if (yaml == null) {
            return;
        }
        try {
            yaml.close();
        } catch (IOException ignored) {
            // the file is refused for its name; a failed close changes nothing about that
        }
    }
}
