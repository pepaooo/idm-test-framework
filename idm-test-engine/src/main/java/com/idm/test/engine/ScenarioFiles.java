package com.idm.test.engine;

import com.idm.test.engine.ValidationException.Section;
import com.idm.test.engine.ValidationException.Where;
import com.idm.test.engine.model.FixtureSpec;
import com.idm.test.engine.model.Scenario;
import com.idm.test.engine.model.ScenarioDocument;
import com.idm.test.engine.model.ScenarioFile;
import com.idm.test.engine.model.ScenarioGroup;
import com.idm.test.engine.model.StepSpec;
import com.idm.test.engine.model.TestCase;
import com.idm.test.engine.model.TestCaseSpec;
import com.idm.test.engine.spi.Message;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reads a scenario file into its test cases, each an ordinary validated {@link Scenario}.
 * <p>
 * A group's test case expands to: the group fixtures, then its own (a case fixture replaces the
 * group's of the same name whole); its own setup, or else the group's; its steps; its own cleanup,
 * then the group's. The group setup and cleanup are checked once, so a problem there is reported
 * once; a problem in one test case fails that case only, never its neighbours.
 */
public final class ScenarioFiles {

    private static final String SET_STEP = "set";

    private ScenarioFiles() {
    }

    /**
     * Never throws {@link ValidationException}: a file that cannot be loaded, or whose group
     * structure or group fixtures are broken, becomes a {@link ScenarioFile} with no cases and that one problem.
     */
    public static ScenarioFile read(InputStream yaml, String sourceName, ScenarioValidator validator) {
        ScenarioDocument document;
        try {
            document = ScenarioLoader.loadDocument(yaml, sourceName);
        } catch (ValidationException broken) {
            return new ScenarioFile(sourceName, null, List.of(), List.of(broken));
        }
        return switch (document) {
            case ScenarioDocument.Single single -> single(single.scenario(), sourceName, validator);
            case ScenarioGroup group -> group(group, sourceName, validator);
        };
    }

    private static ScenarioFile single(Scenario scenario, String sourceName, ScenarioValidator validator) {
        try {
            validator.validate(scenario, sourceName);
        } catch (ValidationException problem) {
            return new ScenarioFile(sourceName, null,
                    List.of(new TestCase(sourceName, null, null, null, problem, 0, 0)), List.of(problem));
        }
        TestCase only = new TestCase(sourceName, null, null, scenario, null, 0, scenario.cleanup().size());
        return new ScenarioFile(sourceName, null, List.of(only), List.of());
    }

    private static ScenarioFile group(ScenarioGroup group, String sourceName, ScenarioValidator validator) {
        try {
            // A bad group fixture breaks the file as a whole: reported once, no test case is usable.
            validator.validateFixtures(group.fixtures(), sourceName);
        } catch (ValidationException broken) {
            return new ScenarioFile(sourceName, null, List.of(), List.of(broken));
        }
        ValidationException setupProblem = checkGroupSetup(group, sourceName, validator);
        ValidationException cleanupProblem = checkGroupCleanup(group, sourceName, validator);

        List<ValidationException> problems = new ArrayList<>();
        if (setupProblem != null) {
            problems.add(setupProblem);
        }
        if (cleanupProblem != null) {
            problems.add(cleanupProblem);
        }
        List<TestCase> cases = new ArrayList<>();
        for (TestCaseSpec spec : group.tests()) {
            TestCase testCase = testCase(group, spec, setupProblem, cleanupProblem, sourceName, validator);
            if (!testCase.valid() && !problems.contains(testCase.problem())) {
                problems.add(testCase.problem());
            }
            cases.add(testCase);
        }
        return new ScenarioFile(sourceName, group.name(), cases, problems);
    }

    /** The group setup with the group fixtures; skipped when there is no setup. */
    private static ValidationException checkGroupSetup(
            ScenarioGroup group, String sourceName, ScenarioValidator validator) {
        if (group.setup().isEmpty()) {
            return null;
        }
        try {
            validator.validate(new Scenario(group.name(), group.description(), group.fixtures(), group.setup(),
                    List.of()), sourceName);
            return null;
        } catch (ValidationException problem) {
            return groupProblem(problem, sourceName, "group-setup");
        }
    }

    /**
     * The group cleanup, once, against the group fixtures and what the group setup binds. A case that
     * overrides the setup may leave those names unbound; the engine then skips the entry.
     */
    private static ValidationException checkGroupCleanup(
            ScenarioGroup group, String sourceName, ScenarioValidator validator) {
        Set<String> known = new LinkedHashSet<>(group.fixtures().keySet());
        known.addAll(bindings(group.setup()));
        try {
            validator.validateCleanup(group.cleanup(), known, sourceName);
            return null;
        } catch (ValidationException problem) {
            return groupProblem(problem, sourceName, "group-cleanup");
        }
    }

    /**
     * A test case's effective scenario, not validated: the group fixtures with the case's own over them
     * (by name, whole), the group's description unless the case has one, its own setup or else the
     * group's followed by its steps, and its own cleanup followed by the group's.
     */
    public static Scenario expand(ScenarioGroup group, TestCaseSpec spec) {
        Map<String, FixtureSpec> fixtures = new LinkedHashMap<>(group.fixtures());
        fixtures.putAll(spec.fixtures());
        String description = spec.description() != null ? spec.description() : group.description();
        List<StepSpec> setup = spec.setup() == null ? group.setup() : spec.setup();
        return new Scenario(spec.name(), description, Collections.unmodifiableMap(fixtures),
                concat(setup, spec.steps()), concat(spec.cleanup(), group.cleanup()));
    }

    private static TestCase testCase(ScenarioGroup group, TestCaseSpec spec, ValidationException setupProblem,
                                     ValidationException cleanupProblem, String sourceName,
                                     ScenarioValidator validator) {
        boolean inherits = spec.setup() == null;
        int setupSize = (inherits ? group.setup() : spec.setup()).size();
        int cleanupSize = spec.cleanup().size();

        ValidationException groupProblem = inherits && setupProblem != null ? setupProblem : cleanupProblem;
        if (groupProblem != null) {
            return failed(group, spec, groupProblem, sourceName, setupSize, cleanupSize);
        }
        if (spec.steps().isEmpty()) {
            Where noSteps = new Where(Section.FILE, -1, null, Message.of("validation.noSteps"));
            return failed(group, spec, ValidationException.inTestCase(sourceName, spec.name(), "steps", noSteps),
                    sourceName, setupSize, cleanupSize);
        }

        Scenario expanded = expand(group, spec);
        try {
            // The group cleanup is left out: it was checked once, against the group's own names.
            validator.validate(new Scenario(expanded.name(), expanded.description(), expanded.fixtures(),
                    expanded.steps(), spec.cleanup()), sourceName);
        } catch (ValidationException problem) {
            return failed(group, spec, caseProblem(problem, sourceName, spec.name(), setupSize),
                    sourceName, setupSize, cleanupSize);
        }
        return new TestCase(sourceName, group.name(), spec.name(), expanded, null, setupSize, cleanupSize);
    }

    private static TestCase failed(ScenarioGroup group, TestCaseSpec spec, ValidationException problem,
                                   String sourceName, int setupSize, int cleanupSize) {
        return new TestCase(sourceName, group.name(), spec.name(), null, problem, setupSize, cleanupSize);
    }

    /** Maps a problem in the expanded scenario back to the part of the test case it is in. */
    private static ValidationException caseProblem(ValidationException problem, String sourceName, String testCase,
                                                   int setupSize) {
        if (problem.where().isEmpty()) {
            return problem;
        }
        Where where = problem.where().get();
        return switch (where.section()) {
            case FILE -> ValidationException.inTestCase(sourceName, testCase, "fixtures", where);
            case CLEANUP -> ValidationException.inTestCase(sourceName, testCase, "cleanup", where);
            // The group setup passed on its own when we get here, so a failure in it is this case's doing.
            case STEP -> where.index() < setupSize
                    ? ValidationException.inTestCase(sourceName, testCase, "setup", where)
                    : ValidationException.inTestCase(sourceName, testCase, "steps",
                            new Where(Section.STEP, where.index() - setupSize, where.stepType(), where.problem()));
        };
    }

    private static ValidationException groupProblem(ValidationException problem, String sourceName, String part) {
        return problem.where()
                .map(where -> ValidationException.inTestCase(sourceName, null, part, where))
                .orElse(problem);
    }

    /** The names a list of steps binds: every {@code as:} and every {@code set:} entry. */
    private static Set<String> bindings(List<StepSpec> steps) {
        Set<String> names = new LinkedHashSet<>();
        for (StepSpec step : steps) {
            if (SET_STEP.equals(step.type())) {
                step.params().keySet().stream().filter(name -> !"description".equals(name)).forEach(names::add);
            } else if (step.params().get("as") != null) {
                names.add(String.valueOf(step.params().get("as")));
            }
        }
        return names;
    }

    private static List<StepSpec> concat(List<StepSpec> first, List<StepSpec> second) {
        List<StepSpec> all = new ArrayList<>(first);
        all.addAll(second);
        return List.copyOf(all);
    }
}
