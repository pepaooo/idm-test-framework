package com.idm.test.runner.ui;

import com.idm.test.engine.ScenarioFiles;
import com.idm.test.engine.ScenarioValidator;
import com.idm.test.engine.ValidationException;
import com.idm.test.engine.spi.Message;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.TokenStreamLocation;
import tools.jackson.dataformat.yaml.YAMLMapper;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads and validates one scenario's text the way {@code idmtest validate} does
 * ({@link ScenarioFiles#read}) and turns each of its problems into a {@link Problem} with a position:
 * a single-test file has at most one, a group file one for the group and one per broken test case. The
 * validator reports by step, so the line comes from the YAML — the parameter's own line when the problem
 * names one (an unknown parameter, {@code wait}, {@code as}, {@code description}), else the step's line,
 * a fixture's, a test case's (found by its name), a top-level key's, or the parser's position for a YAML
 * error; line 1 when nothing better is known.
 */
public final class ScenarioProblems {

    private static final YAMLMapper YAML = YAMLMapper.builder().build();
    private static final String TESTS = "tests";
    /** A section the loader names inside a test case: {@code tests[<1-based position>].<section>}. */
    private static final Pattern CASE_SECTION = Pattern.compile("tests\\[(\\d+)]\\.(\\w+)");

    private ScenarioProblems() {
    }

    /**
     * Every problem of the file, in the order {@link ScenarioFiles} reports them; none when it is valid.
     * The text is the framed message {@code idmtest validate} prints.
     */
    public static List<Problem> check(String yaml, String sourceName, ScenarioValidator validator) {
        List<ValidationException> problems = ScenarioFiles.read(
                new ByteArrayInputStream(yaml.getBytes(StandardCharsets.UTF_8)), sourceName, validator).problems();
        if (problems.isEmpty()) {
            return List.of();
        }
        Locations locations = Locations.of(yaml);
        return problems.stream().map(e -> problem(e, yaml, locations)).toList();
    }

    private static Problem problem(ValidationException e, String yaml, Locations locations) {
        Message framed = e.detail();
        if (framed == null) {
            // the loader and validator always give a keyed message; plain text is shown as it is
            return error(Position.START, "engine.text", Message.of("engine.text", e.getMessage()));
        }
        Message problem = framed.args().getLast() instanceof Message inner ? inner : framed;
        if ("validation.load.parse".equals(problem.key()) || "validation.load.parseNoPosition".equals(problem.key())) {
            return parseError(framed, problem, yaml);
        }
        List<Object> args = framed.args();
        boolean paramsNotMap = "validation.load.paramsNotMap".equals(problem.key());
        Position position = switch (framed.key()) {
            case "validation.frame.step" -> paramsNotMap
                    ? loaderStep(locations, false, number(args.get(1)) - 1)
                    : stepPosition(locations, "steps", number(args.get(1)) - 1, problem);
            case "validation.frame.cleanup" -> paramsNotMap
                    ? loaderStep(locations, true, number(args.get(1)) - 1)
                    : stepPosition(locations, "cleanup", number(args.get(1)) - 1, problem);
            case "validation.frame.groupStep" -> stepPosition(locations, "setup", number(args.get(2)) - 1, problem);
            case "validation.frame.groupCleanup" ->
                    stepPosition(locations, "cleanup", number(args.get(1)) - 1, problem);
            case "validation.frame.caseStep" -> caseStepPosition(locations, args, problem);
            case "validation.frame.case" -> casePosition(locations, locations.caseIndex(text(framed, 1), 1), problem);
            default -> filePosition(locations, problem);
        };
        return error(position, problem.key(), framed);
    }

    private static Problem error(Position position, String key, Message message) {
        return new Problem(Problem.Severity.ERROR, position.line(), position.column(), key, message);
    }

    /** A step of a test case: {@code {0}, test case "{1}", {2} step {3} ({4}): {5}}. */
    private static Position caseStepPosition(Locations locations, List<Object> args, Message problem) {
        int test = locations.caseIndex(String.valueOf(args.get(1)), 1);
        String part = args.get(2) instanceof Message word ? switch (word.key()) {
            case "validation.part.setup" -> "setup";
            case "validation.part.cleanup" -> "cleanup";
            default -> "steps";
        } : "steps";
        if (test < 0) {
            return Position.START;
        }
        String testPath = TESTS + "[" + test + "]";
        Position step = stepPosition(locations, testPath + "." + part, number(args.get(3)) - 1, problem);
        return step != Position.START ? step : locations.find(testPath).orElse(Position.START);
    }

    /** A problem of a test case as a whole: one of its fixtures, its empty steps, else its first line. */
    private static Position casePosition(Locations locations, int test, Message problem) {
        if (test < 0) {
            return Position.START;
        }
        String testPath = TESTS + "[" + test + "]";
        Optional<Position> found = switch (problem.key()) {
            case "validation.fixture.helperName", "validation.fixture.unknownGenerator" ->
                    locations.find(testPath + ".fixtures." + text(problem, 0))
                            .or(() -> locations.find("fixtures." + text(problem, 0)));
            case "validation.noSteps" -> locations.find(testPath + ".steps");
            default -> Optional.empty();
        };
        return found.or(() -> locations.find(testPath)).orElse(Position.START);
    }

    private static Position stepPosition(Locations locations, String section, int index, Message problem) {
        String param = switch (problem.key()) {
            case "validation.step.unknownParam", "validation.cleanup.reserved" -> text(problem, 0);
            case "validation.step.invalidWait", "validation.step.waitOnAction" -> "wait";
            case "validation.step.asInvalid" -> "as";
            case "validation.binding.helperName", "validation.binding.shadows" ->
                    "as:".equals(text(problem, 0)) ? "as" : text(problem, 1);
            case "validation.description.notText", "validation.description.expression" -> "description";
            default -> null;
        };
        String step = section + "[" + index + "]";
        return locations.find(param == null ? null : step + "." + param)
                .or(() -> locations.find(step))
                .or(() -> locations.find(section))
                .orElse(Position.START);
    }

    /**
     * A step the loader refused (not a one-key map, or parameters that are not a map). The loader names
     * only its number, so the section is the first, in the loader's reading order, whose entry at
     * {@code index} has that shape: a group's test cases' sections in order, then the group's own.
     */
    private static Position loaderStep(Locations locations, boolean cleanup, int index) {
        List<String> sections = new ArrayList<>();
        if (locations.find(TESTS).isPresent()) {
            for (int test = 0; test < locations.caseNames().size(); test++) {
                String testPath = TESTS + "[" + test + "]";
                if (cleanup) {
                    sections.add(testPath + ".cleanup");
                } else {
                    sections.add(testPath + ".setup");
                    sections.add(testPath + ".steps");
                }
            }
            sections.add(cleanup ? "cleanup" : "setup");
        } else {
            sections.add(cleanup ? "cleanup" : "steps");
        }
        String step = "[" + index + "]";
        return sections.stream().filter(section -> locations.bad().contains(section + step)).findFirst()
                .or(() -> sections.stream().filter(section -> locations.find(section + step).isPresent()).findFirst())
                .flatMap(section -> locations.find(section + step))
                .orElse(Position.START);
    }

    private static Position filePosition(Locations locations, Message problem) {
        return switch (problem.key()) {
            case "validation.fixture.helperName", "validation.fixture.unknownGenerator" ->
                    at(locations, "fixtures." + text(problem, 0));
            case "validation.load.fixturesNotMap" -> loaderFixture(locations, "", true);
            case "validation.load.fixtureNotMap" -> loaderFixture(locations, "." + text(problem, 0), true);
            case "validation.load.fixtureValuesNotMap", "validation.load.fixturePasswordNotMap" ->
                    loaderFixture(locations, "." + text(problem, 0), false);
            case "validation.noSteps", "validation.load.stepsAndTests" -> at(locations, "steps");
            case "validation.load.sectionNotList" -> at(locations, sectionPath(text(problem, 0)));
            case "validation.load.stepShape" -> loaderStep(locations, false, number(problem.args().getFirst()) - 1);
            case "validation.load.cleanupShape" -> loaderStep(locations, true, number(problem.args().getFirst()) - 1);
            case "validation.load.nameRequired" -> at(locations, "name");
            case "validation.load.groupUnknownKey" -> at(locations, text(problem, 0));
            case "validation.load.testsNotList", "validation.load.testsEmpty" -> at(locations, TESTS);
            case "validation.load.testNotMap", "validation.load.testNameRequired" ->
                    at(locations, TESTS + "[" + (number(problem.args().getFirst()) - 1) + "]");
            case "validation.load.testNameInvalid" -> caseKey(locations, text(problem, 0), 1, "name");
            case "validation.load.testNameDuplicate" -> caseKey(locations, text(problem, 0), 2, "name");
            case "validation.load.testUnknownKey" -> caseKey(locations, text(problem, 0), 1, text(problem, 1));
            default -> Position.START;
        };
    }

    private static Position at(Locations locations, String path) {
        return locations.find(path).orElse(Position.START);
    }

    /** A key of the {@code occurrence}-th test case named {@code name}, else that case's first line. */
    private static Position caseKey(Locations locations, String name, int occurrence, String key) {
        int test = locations.caseIndex(name, occurrence);
        if (test < 0) {
            return at(locations, TESTS);
        }
        String testPath = TESTS + "[" + test + "]";
        return locations.find(testPath + "." + key).or(() -> locations.find(testPath)).orElse(Position.START);
    }

    /**
     * A fixture the loader refused ({@code suffix} empty for the {@code fixtures} block itself): the
     * loader reads the test cases' fixtures before the group's, so the first of those in that order that
     * is not a map ({@code byShape}) or, failing that, exists.
     */
    private static Position loaderFixture(Locations locations, String suffix, boolean byShape) {
        List<String> candidates = new ArrayList<>();
        for (int test = 0; test < locations.caseNames().size(); test++) {
            candidates.add(TESTS + "[" + test + "].fixtures" + suffix);
        }
        candidates.add("fixtures" + suffix);
        return candidates.stream().filter(path -> byShape && locations.bad().contains(path)).findFirst()
                .or(() -> candidates.stream().filter(path -> locations.find(path).isPresent()).findFirst())
                .flatMap(locations::find)
                .orElse(Position.START);
    }

    /** The loader's name of a section ({@code tests[2].steps}, 1-based) as a path here (0-based). */
    private static String sectionPath(String section) {
        if (section == null) {
            return null;
        }
        Matcher matcher = CASE_SECTION.matcher(section);
        return matcher.matches()
                ? TESTS + "[" + (Integer.parseInt(matcher.group(1)) - 1) + "]." + matcher.group(2)
                : section;
    }

    /**
     * A YAML syntax error, at the line and column the engine's message names (clamped to the file's
     * last line). The engine never quotes the offending line, which may hold a password.
     */
    private static Problem parseError(Message framed, Message problem, String yaml) {
        Position at = Position.START;
        if ("validation.load.parse".equals(problem.key()) && problem.args().size() >= 3) {
            int lines = Math.max(1, (int) yaml.lines().count());
            int line = Math.max(1, number(problem.args().get(1)));
            int column = Math.max(1, number(problem.args().get(2)));
            at = line > lines ? new Position(lines, 1) : new Position(line, column);
        }
        return error(at, problem.key(), framed);
    }

    private static String text(Message message, int index) {
        return index < message.args().size() ? String.valueOf(message.args().get(index)) : null;
    }

    private static int number(Object value) {
        try {
            return value instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(value));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** A 1-based line and column. */
    record Position(int line, int column) {
        static final Position START = new Position(1, 1);
    }

    /**
     * Where things are in the YAML text, by a small path: {@code name}, {@code steps},
     * {@code fixtures.user}, {@code steps[0]} (the step type's key), {@code steps[0].dn} (a parameter's
     * key), the same for {@code setup} and {@code cleanup}, and for a group's test cases
     * {@code tests[0]} (its first key), {@code tests[0].name} (any of its keys), {@code tests[0].steps[1].dn}
     * and {@code tests[0].fixtures.user}. What a broken file has before the error. {@code bad} holds
     * the steps and fixtures the loader would refuse for their shape; {@code caseNames} each test case's
     * name by position (null when it has none).
     */
    record Locations(Map<String, Position> byPath, Set<String> bad, List<String> caseNames) {

        Optional<Position> find(String path) {
            return path == null ? Optional.empty() : Optional.ofNullable(byPath.get(path));
        }

        /** The position of the {@code occurrence}-th (1-based) test case named {@code name}; -1 when none. */
        int caseIndex(String name, int occurrence) {
            int seen = 0;
            for (int i = 0; i < caseNames.size(); i++) {
                if (name != null && name.equals(caseNames.get(i)) && ++seen == occurrence) {
                    return i;
                }
            }
            return -1;
        }

        static Locations of(String yaml) {
            Reader reader = new Reader();
            try (JsonParser parser = YAML.createParser(yaml)) {
                if (parser.nextToken() == JsonToken.START_OBJECT) {
                    reader.readRoot(parser);
                }
            } catch (RuntimeException broken) {
                // keep what was found before the error
            }
            return new Locations(Map.copyOf(reader.found), Set.copyOf(reader.bad),
                    java.util.Collections.unmodifiableList(new ArrayList<>(reader.caseNames)));
        }

        private static final class Reader {
            final Map<String, Position> found = new HashMap<>();
            final Set<String> bad = new HashSet<>();
            final List<String> caseNames = new ArrayList<>();

            void readRoot(JsonParser parser) {
                while (parser.nextToken() == JsonToken.PROPERTY_NAME) {
                    String key = parser.currentName();
                    found.putIfAbsent(key, at(parser.currentTokenLocation()));
                    JsonToken value = parser.nextToken();
                    if (TESTS.equals(key) && value == JsonToken.START_ARRAY) {
                        readTests(parser);
                    } else {
                        readPart(parser, key, key, value);
                    }
                }
            }

            /** A key of the file or of a test case: a section, the fixtures, or anything else (skipped). */
            void readPart(JsonParser parser, String key, String path, JsonToken value) {
                if (("steps".equals(key) || "setup".equals(key) || "cleanup".equals(key))
                        && value == JsonToken.START_ARRAY) {
                    readSection(parser, path);
                } else if ("fixtures".equals(key)) {
                    readFixtures(parser, path, value);
                } else {
                    parser.skipChildren();
                }
            }

            void readTests(JsonParser parser) {
                int index = 0;
                JsonToken item;
                while ((item = parser.nextToken()) != JsonToken.END_ARRAY && item != null) {
                    String test = TESTS + "[" + index++ + "]";
                    found.put(test, at(parser.currentTokenLocation()));
                    caseNames.add(null);
                    if (item != JsonToken.START_OBJECT) {
                        parser.skipChildren();
                        continue;
                    }
                    boolean first = true;
                    while (parser.nextToken() == JsonToken.PROPERTY_NAME) {
                        String key = parser.currentName();
                        Position position = at(parser.currentTokenLocation());
                        if (first) {
                            found.put(test, position);
                            first = false;
                        }
                        found.putIfAbsent(test + "." + key, position);
                        JsonToken value = parser.nextToken();
                        if ("name".equals(key) && value != null && value.isScalarValue()
                                && value != JsonToken.VALUE_NULL && caseNames.getLast() == null) {
                            caseNames.set(caseNames.size() - 1, parser.getString());
                        } else {
                            readPart(parser, key, test + "." + key, value);
                        }
                    }
                }
            }

            void readFixtures(JsonParser parser, String path, JsonToken value) {
                if (value != JsonToken.START_OBJECT) {
                    if (value != JsonToken.VALUE_NULL) {
                        bad.add(path);
                    }
                    parser.skipChildren();
                    return;
                }
                while (parser.nextToken() == JsonToken.PROPERTY_NAME) {
                    String fixture = path + "." + parser.currentName();
                    found.putIfAbsent(fixture, at(parser.currentTokenLocation()));
                    if (parser.nextToken() != JsonToken.START_OBJECT) {
                        bad.add(fixture);
                    }
                    parser.skipChildren();
                }
            }

            void readSection(JsonParser parser, String section) {
                int index = 0;
                JsonToken item;
                while ((item = parser.nextToken()) != JsonToken.END_ARRAY && item != null) {
                    String step = section + "[" + index++ + "]";
                    found.put(step, at(parser.currentTokenLocation()));
                    if (item != JsonToken.START_OBJECT) {
                        bad.add(step);
                        parser.skipChildren();
                        continue;
                    }
                    int keys = 0;
                    while (parser.nextToken() == JsonToken.PROPERTY_NAME) {
                        if (keys == 0) {
                            found.put(step, at(parser.currentTokenLocation()));
                        }
                        JsonToken params = parser.nextToken();
                        if (keys == 0 && params == JsonToken.START_OBJECT) {
                            while (parser.nextToken() == JsonToken.PROPERTY_NAME) {
                                found.putIfAbsent(step + "." + parser.currentName(),
                                        at(parser.currentTokenLocation()));
                                parser.nextToken();
                                parser.skipChildren();
                            }
                        } else {
                            if (params != JsonToken.VALUE_NULL) {
                                bad.add(step);
                            }
                            parser.skipChildren();
                        }
                        keys++;
                    }
                    if (keys != 1) {
                        bad.add(step);
                    }
                }
            }
        }

        private static Position at(TokenStreamLocation location) {
            return new Position(Math.max(1, location.getLineNr()), Math.max(1, location.getColumnNr()));
        }
    }
}
