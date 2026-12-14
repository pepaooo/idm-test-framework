package com.idm.test.engine;

import com.idm.test.engine.i18n.Messages;
import com.idm.test.engine.spi.Message;

import java.util.Optional;

/**
 * A scenario could not be loaded or is not valid.
 * <p>
 * Always names the source file, and the step when one is implicated, because the reader is
 * often not a Java developer and cannot infer position from a stack trace.
 * <p>
 * The {@link Message} constructors keep the framed problem by key ({@link #detail()}), so it can be
 * shown in the run's language; {@link #getMessage()} is its English text. They also keep where the
 * problem is ({@link #where()}), so a group's test case can be framed by its own parts.
 */
public class ValidationException extends RuntimeException {

    /** The part of a scenario a problem is in: the file as a whole, a step, or a cleanup entry. */
    public enum Section { FILE, STEP, CLEANUP }

    /**
     * Where a problem is, unframed. {@code index} is 0-based and {@code stepType} is null for
     * {@link Section#FILE}, where {@code index} is -1.
     */
    public record Where(Section section, int index, String stepType, Message problem) {
    }

    private final transient Message detail;
    private final transient Where where;

    public ValidationException(String sourceName, String message) {
        super(sourceName + ": " + message);
        this.detail = null;
        this.where = null;
    }

    public ValidationException(String sourceName, int stepIndex, String stepType, String message) {
        super(sourceName + ", step " + (stepIndex + 1) + " (" + stepType + "): " + message);
        this.detail = null;
        this.where = null;
    }

    public ValidationException(String sourceName, String message, Throwable cause) {
        super(sourceName + ": " + message, cause);
        this.detail = null;
        this.where = null;
    }

    public ValidationException(String sourceName, Message problem) {
        this(Message.of("validation.frame.file", sourceName, problem), null,
                new Where(Section.FILE, -1, null, problem));
    }

    public ValidationException(String sourceName, int stepIndex, String stepType, Message problem) {
        this(Message.of("validation.frame.step", sourceName, stepIndex + 1, stepType, problem), null,
                new Where(Section.STEP, stepIndex, stepType, problem));
    }

    public ValidationException(String sourceName, Message problem, Throwable cause) {
        this(Message.of("validation.frame.file", sourceName, problem), cause,
                new Where(Section.FILE, -1, null, problem));
    }

    private ValidationException(Message framed, Throwable cause, Where where) {
        super(Messages.english(framed), cause);
        this.detail = framed;
        this.where = where;
    }

    /** For a {@code cleanup:} entry: "{source}: cleanup entry N (type): message". */
    public static ValidationException forCleanup(String sourceName, int index, String stepType, String message) {
        return new ValidationException(sourceName, "cleanup entry " + (index + 1) + " (" + stepType + "): " + message);
    }

    /** As {@link #forCleanup(String, int, String, String)}, with the problem by key. */
    public static ValidationException forCleanup(String sourceName, int index, String stepType, Message problem) {
        return new ValidationException(
                Message.of("validation.frame.cleanup", sourceName, index + 1, stepType, problem), null,
                new Where(Section.CLEANUP, index, stepType, problem));
    }

    /**
     * A problem in one part of a group file, framed by that part: {@code part} is one of
     * {@code group-setup}, {@code group-cleanup}, {@code setup}, {@code steps}, {@code cleanup} or
     * {@code fixtures}. {@code where} is already relative to that part (step 1 is the part's first
     * entry). {@code testCase} is ignored for the group parts. A {@link Section#FILE} problem in the
     * group setup is framed by the file alone; any other {@link Section#FILE} problem by the test case.
     */
    public static ValidationException inTestCase(String sourceName, String testCase, String part, Where where) {
        int number = where.index() + 1;
        // An entry the loader refused for its shape has no step type: framed without one.
        boolean typed = where.stepType() != null;
        Message framed = switch (part) {
            case "group-setup" -> where.section() == Section.FILE
                    ? Message.of("validation.frame.file", sourceName, where.problem())
                    : typed
                    ? Message.of("validation.frame.groupStep", sourceName, Message.of("validation.part.setup"),
                            number, where.stepType(), where.problem())
                    : Message.of("validation.frame.groupEntry", sourceName, Message.of("validation.part.setup"),
                            number, where.problem());
            case "group-cleanup" -> typed
                    ? Message.of("validation.frame.groupCleanup", sourceName, number, where.stepType(),
                            where.problem())
                    : Message.of("validation.frame.groupCleanupEntry", sourceName, number, where.problem());
            case "setup", "steps", "cleanup" -> where.section() == Section.FILE
                    ? Message.of("validation.frame.case", sourceName, testCase, where.problem())
                    : typed
                    ? Message.of("validation.frame.caseStep", sourceName, testCase, partInWords(part), number,
                            where.stepType(), where.problem())
                    : Message.of("validation.frame.caseEntry", sourceName, testCase, partInWords(part), number,
                            where.problem());
            case "fixtures" -> Message.of("validation.frame.case", sourceName, testCase, where.problem());
            default -> throw new IllegalArgumentException("unknown part of a test case: " + part);
        };
        return new ValidationException(framed, null, where);
    }

    private static Message partInWords(String part) {
        return Message.of(switch (part) {
            case "setup" -> "validation.part.setup";
            case "steps" -> "validation.part.steps";
            default -> "validation.part.cleanup";
        });
    }

    /** The framed problem by key, or null when it was given as plain text. */
    public Message detail() {
        return detail;
    }

    /** Where the problem is, when it was given by key; empty for a plain-text problem. */
    public Optional<Where> where() {
        return Optional.ofNullable(where);
    }
}
