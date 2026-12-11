package com.idm.test.engine;

import com.idm.test.engine.model.FixtureSpec;
import com.idm.test.engine.model.Scenario;
import com.idm.test.engine.model.StepSpec;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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

    private ScenarioLoader() {
    }

    /**
     * @param yaml       the scenario file's contents; closed by this method
     * @param sourceName the file name, used in error messages
     */
    @SuppressWarnings("unchecked")
    public static Scenario load(InputStream yaml, String sourceName) {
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

        return new Scenario(
                name,
                asString(root.get("description")),
                readFixtures(root.get("fixtures"), sourceName),
                readSteps(root.get("steps"), sourceName, "steps"),
                readSteps(root.get("cleanup"), sourceName, "cleanup"));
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

    @SuppressWarnings("unchecked")
    private static List<StepSpec> readSteps(Object raw, String sourceName, String section) {
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> steps)) {
            throw new ValidationException(sourceName, Message.of("validation.load.sectionNotList", section));
        }

        List<StepSpec> result = new ArrayList<>();
        for (int i = 0; i < steps.size(); i++) {
            Object element = steps.get(i);
            if (!(element instanceof Map<?, ?> step) || step.size() != 1) {
                throw new ValidationException(sourceName, Message.of("steps".equals(section)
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
                throw "steps".equals(section)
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
}
