package com.idm.test.scenarios.engine;

import com.idm.test.engine.ScenarioEngine;
import com.idm.test.engine.ScenarioValidator;
import com.idm.test.engine.ValidationException;
import com.idm.test.engine.model.Scenario;
import com.idm.test.engine.model.ScenarioFile;
import com.idm.test.engine.model.TestCase;
import com.idm.test.engine.ScenarioFiles;
import com.idm.test.engine.i18n.Messages;
import com.idm.test.engine.i18n.ReportLocale;
import com.idm.test.engine.result.RunInfo;
import com.idm.test.engine.result.ScenarioResult;
import com.idm.test.engine.spi.Message;
import com.idm.test.wiring.ClasspathScenarioSource;
import com.idm.test.wiring.RunRecorder;
import com.idm.test.wiring.ScenarioGlob;
import com.idm.test.wiring.ScenarioSelection;
import com.idm.test.wiring.ScenarioSelection.Selection;
import org.junit.jupiter.api.DynamicContainer;
import org.junit.jupiter.api.DynamicNode;
import org.junit.jupiter.api.DynamicTest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * The scenario helpers every JUnit runner shares: file discovery and
 * {@code -Dscenario} selection, and turning files into dynamic tests.
 * <p>
 * Extends nothing, on purpose. {@code BaseIntegrationTest} starts the embedded LDAP servers and
 * WireMock in its static initialisers, so helpers reached through a subclass of it would start
 * them for the real-environment and container runners too (ITF-17).
 * {@code ScenarioSupportIsolationTest} checks this.
 */
final class ScenarioSupport {

    private static final Logger LOG = LoggerFactory.getLogger(ScenarioSupport.class);

    private ScenarioSupport() {
    }

    /** System property naming the scenario file, or glob of files, to run. */
    static final String SCENARIO_PROPERTY = ScenarioGlob.SCENARIO_PROPERTY;

    /** The header used when describing the run failed; always English. */
    private static RunInfo minimalRun() {
        return RunInfo.minimal(Messages.english(Message.of("runner.name.scenarios")));
    }

    /**
     * Builds a test for every scenario file in {@code scenarioDir}, unfiltered.
     */
    static List<DynamicNode> buildTests(
            String scenarioDir, ScenarioValidator validator, ScenarioEngine engine, Path resultsPath)
            throws URISyntaxException {
        return buildTests(scenarioDir, validator, engine, resultsPath, scenarios -> minimalRun());
    }

    /** As above, describing the run in the HTML report with {@code runInfo}. */
    static List<DynamicNode> buildTests(
            String scenarioDir, ScenarioValidator validator, ScenarioEngine engine, Path resultsPath,
            Function<List<Scenario>, RunInfo> runInfo) throws URISyntaxException {
        return buildTests(scenarioDir, scenarioFiles(scenarioDir), validator, engine, resultsPath, runInfo);
    }

    static List<DynamicNode> buildTests(
            String scenarioDir, List<String> files, ScenarioValidator validator, ScenarioEngine engine,
            Path resultsPath) throws URISyntaxException {
        return buildTests(scenarioDir, files, validator, engine, resultsPath,
                scenarios -> minimalRun());
    }

    /**
     * Reads each of {@code files} (names within {@code scenarioDir}) as it is, with no selection:
     * a name that is not there becomes a failing test, as before. See
     * {@link #buildTests(Selection, ScenarioEngine, Path, Function)}.
     */
    static List<DynamicNode> buildTests(
            String scenarioDir, List<String> files, ScenarioValidator validator, ScenarioEngine engine,
            Path resultsPath, Function<List<Scenario>, RunInfo> runInfo) {
        List<ScenarioFile> read = new ArrayList<>();
        for (String file : files) {
            read.add(ScenarioFiles.read(resource(scenarioDir, file), file, validator));
        }
        return buildTests(new Selection(read, List.of()), engine, resultsPath, runInfo);
    }

    /**
     * The files and test cases of {@code scenarioDir} that {@code -Dscenario} selects, or all of them
     * when it is not set. The only place that reads the property.
     */
    static Selection selectedScenarios(String scenarioDir, ScenarioValidator validator) {
        return select(scenarioDir, System.getProperty(SCENARIO_PROPERTY), validator);
    }

    /**
     * What {@code pattern}, a {@code file-glob} or {@code file-glob#case-glob}, selects in
     * {@code scenarioDir}. A {@code null} pattern means no filter was asked for and selects everything.
     * <p>
     * Every other outcome that would select nothing throws instead: a blank pattern, an invalid
     * glob, or a pattern matching no file or no test case. A filtered run that ran zero tests and
     * reported green would be the vacuous success this project keeps closing.
     */
    static Selection select(String scenarioDir, String pattern, ScenarioValidator validator) {
        ClasspathScenarioSource source = new ClasspathScenarioSource(scenarioDir);
        if (pattern == null) {
            return ScenarioSelection.load(source, List.of(), validator);
        }
        if (pattern.isBlank()) {
            throw new IllegalStateException("-D" + SCENARIO_PROPERTY + " is set but empty. Name a scenario file or"
                    + " glob, for example -D" + SCENARIO_PROPERTY + "=provisioning-user-to-ldap.yaml, or leave it"
                    + " unset to run every scenario in " + scenarioDir + ".");
        }
        Selection selection = ScenarioSelection.load(source, List.of(pattern), validator);
        if (!selection.unmatched().isEmpty()) {
            List<String> files = source.names();
            throw new IllegalStateException("-D" + SCENARIO_PROPERTY + "=" + pattern
                    + " matches no scenario or test case in " + scenarioDir + ". Available: "
                    + (files.isEmpty() ? "none" : String.join(", ", files)));
        }
        return selection;
    }

    /**
     * A dynamic node for every file of {@code selection}, built up front, before any test runs, so
     * a malformed twentieth file is reported immediately rather than after its predecessors have
     * already spent minutes waiting on provisioning.
     * <p>
     * A single-test file is one dynamic test; a group file is a dynamic container named after the
     * file, holding one dynamic test per test case, named after the case. A file that fails to load
     * is one failing test named after it, and an invalid test case of a group is a failing test
     * carrying its problem, so a typo in one never hides the tests that are fine, and every test still
     * ends up with a {@link ScenarioResult} in the JSON output.
     * <p>
     * Every result is written as JSON and, beside it, as an HTML report (ITF-36); a result of a test
     * case of a group is labelled with its group and case name first.
     */
    static List<DynamicNode> buildTests(
            Selection selection, ScenarioEngine engine, Path resultsPath,
            Function<List<Scenario>, RunInfo> runInfo) {

        RunInfo run;
        try {
            run = runInfo.apply(selection.runnable());
        } catch (ReportLocale.UnsupportedLocaleException e) {
            // A misconfigured language is a configuration error, like a bad URL: stop the run.
            throw e;
        } catch (RuntimeException e) {
            LOG.warn("Could not describe the run for the HTML report, using a minimal header: {}", e.toString());
            run = minimalRun();
        }
        RunInfo reportRun = run;
        // JUnit's failure text follows the report's language; English when the run could not be described.
        Locale locale = reportRun.locale();

        List<ScenarioResult> collected = Collections.synchronizedList(new ArrayList<>());
        List<DynamicNode> nodes = new ArrayList<>();
        for (ScenarioFile file : selection.files()) {
            if (file.cases().isEmpty()) {
                // The file could not be read, or its group structure is broken: one failure, no group.
                nodes.add(failing(file.sourceName(), file.sourceName(), null, file.sourceName(), file.problems().get(0),
                        collected, resultsPath, reportRun, locale));
            } else if (file.group() == null) {
                nodes.add(test(file.cases().get(0), file.sourceName(), engine, collected, resultsPath,
                        reportRun, locale));
            } else {
                List<DynamicTest> cases = new ArrayList<>();
                for (TestCase testCase : file.cases()) {
                    cases.add(test(testCase, testCase.name(), engine, collected, resultsPath, reportRun, locale));
                }
                nodes.add(DynamicContainer.dynamicContainer(file.sourceName(), cases));
            }
        }
        return nodes;
    }

    private static DynamicTest test(
            TestCase testCase, String displayName, ScenarioEngine engine, List<ScenarioResult> collected,
            Path resultsPath, RunInfo reportRun, Locale locale) {
        if (!testCase.valid()) {
            return failing(displayName, testCase.sourceName(), testCase.group(), testCase.name(), testCase.problem(),
                    collected,
                    resultsPath, reportRun, locale);
        }
        return DynamicTest.dynamicTest(displayName, () -> {
            ScenarioResult result = testCase.label(engine.run(testCase.scenario(), testCase.sourceName()));
            collected.add(result);
            RunRecorder.write(collected, resultsPath, RunRecorder.reportPath(resultsPath), reportRun);

            assertThat(result.success())
                    .as(result.failureSummary(locale))
                    .isTrue();
        });
    }

    /**
     * A test that fails at once with {@code problem}, recording a failed result for it first. A test
     * case of a group ({@code group} set) carries its group and name so the report files it under its
     * file; a broken file has neither.
     */
    private static DynamicTest failing(
            String displayName, String sourceName, String group, String resultName, ValidationException problem,
            List<ScenarioResult> collected, Path resultsPath, RunInfo reportRun, Locale locale) {
        return DynamicTest.dynamicTest(displayName, () -> {
            Message detail = problem.detail();
            ScenarioResult result = new ScenarioResult(resultName, sourceName, false, 0L, List.of(),
                    List.of(), problem.getMessage(), null, detail == null ? null : detail.key(),
                    detail == null ? null : detail.args());
            collected.add(group == null ? result : result.withTestCase(group, resultName));
            RunRecorder.write(collected, resultsPath, RunRecorder.reportPath(resultsPath), reportRun);
            fail(detail == null ? problem.getMessage() : Messages.render(detail, locale));
        });
    }

    private static InputStream resource(String scenarioDir, String file) {
        return new ClasspathScenarioSource(scenarioDir).open(file);
    }

    /**
     * Lists the scenario file names on the classpath, under {@code scenarioDir}.
     */
    static List<String> scenarioFiles(String scenarioDir) throws URISyntaxException {
        return new ClasspathScenarioSource(scenarioDir).names();
    }
}
