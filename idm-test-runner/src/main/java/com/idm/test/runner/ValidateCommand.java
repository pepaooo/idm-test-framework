package com.idm.test.runner;

import com.idm.test.engine.ScenarioValidator;
import com.idm.test.engine.ValidationException;
import com.idm.test.engine.i18n.Messages;
import com.idm.test.engine.i18n.ReportLocale;
import com.idm.test.engine.model.ScenarioFile;
import com.idm.test.engine.model.TestCase;
import com.idm.test.engine.spi.Message;
import com.idm.test.runner.ui.PlainSecretLint;
import com.idm.test.wiring.DirectoryScenarioSource;
import com.idm.test.wiring.EngineFactory;
import com.idm.test.wiring.ScenarioGlob;
import com.idm.test.wiring.ScenarioPattern;
import com.idm.test.wiring.ScenarioSelection;
import com.idm.test.wiring.ScenarioSelection.Selection;
import com.idm.test.wiring.StepRegistry;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** {@code idmtest validate}: loads and validates scenarios; starts no Spring context and connects to nothing. */
public final class ValidateCommand {

    private ValidateCommand() {
    }

    public static int run(CommandLine line, PrintStream out, PrintStream err) {
        Locale locale;
        try {
            locale = ReportLocale.resolve(line.locale(), System.getenv("IDM_TEST_LOCALE"),
                    System.getProperty("idm.test.locale"));
        } catch (ReportLocale.UnsupportedLocaleException e) {
            err.println(e.getMessage());
            return ExitCodes.CANNOT_START;
        }
        try {
            Workspace workspace = Workspace.open(line.workspace());
            if (line.profile() != null) {
                Workspace.requireProfile(workspace, line.profile());
            }
            DirectoryScenarioSource source = new DirectoryScenarioSource(workspace.scenarios());
            ScenarioValidator validator = EngineFactory.validator(StepRegistry.forValidation());
            List<String> patterns = line.scenario() == null ? List.of() : List.of(line.scenario());
            return validate(source, select(source, patterns, validator), out, locale);
        } catch (UsageException e) {
            err.println(Messages.render(e.detail(), locale));
            return ExitCodes.CANNOT_START;
        }
    }

    /**
     * The files and test cases {@code patterns} ({@code file-glob[#case-glob]}) select; none selects
     * everything. An invalid pattern, a pattern that matches nothing, or an empty folder is a
     * {@link UsageException}.
     */
    public static Selection select(DirectoryScenarioSource source, List<String> patterns, ScenarioValidator validator) {
        List<String> given = patterns.stream().filter(pattern -> pattern != null && !pattern.isBlank()).toList();
        Selection selection;
        try {
            selection = ScenarioSelection.load(source, given, validator);
        } catch (ScenarioGlob.InvalidPatternException e) {
            throw new UsageException(Message.of("runner.scenario.invalid", e.pattern(), e.reason()));
        }
        if (!selection.unmatched().isEmpty()) {
            throw new UsageException(Message.of("runner.scenario.noMatch", selection.unmatched().getFirst()));
        }
        if (selection.files().isEmpty()) {
            throw new UsageException(Message.of("runner.guard.noScenariosIn", source.describe()));
        }
        return inPatternOrder(selection, given);
    }

    /**
     * The files in the order of the first pattern that names each (folder order among the files of
     * one pattern), as a run has always taken them; each file's cases keep their order.
     */
    private static Selection inPatternOrder(Selection selection, List<String> patterns) {
        if (patterns.size() < 2) {
            return selection;
        }
        List<String> fileGlobs = patterns.stream().map(pattern -> ScenarioPattern.parse(pattern).file()).toList();
        Map<String, Integer> first = new HashMap<>();
        for (ScenarioFile file : selection.files()) {
            int index = 0;
            while (index < fileGlobs.size()
                    && ScenarioGlob.select(List.of(file.sourceName()), fileGlobs.get(index)).isEmpty()) {
                index++;
            }
            first.put(file.sourceName(), index);
        }
        List<ScenarioFile> files = new ArrayList<>(selection.files());
        files.sort(Comparator.comparing(file -> first.get(file.sourceName())));
        return new Selection(files, selection.unmatched());
    }

    /**
     * One {@code invalid} line per problem of the selected test cases of each file (a problem shared
     * by several, such as one in the group setup, once), then one {@code validated} line per valid test case. The totals
     * count test cases, and a file broken as a whole as one.
     */
    private static int validate(DirectoryScenarioSource source, Selection selection, PrintStream out,
                                Locale locale) {
        ConsoleProgress progress = new ConsoleProgress(out, locale);
        int total = 0;
        int valid = 0;
        for (ScenarioFile file : selection.files()) {
            List<ValidationException> problems = selectedProblems(file);
            if (!problems.isEmpty()) {
                // as the workbench does: a value under a secret-looking key is never printed
                SecretMask mask = SecretMask.ofValues(PlainSecretLint.literals(text(source, file.sourceName())));
                for (ValidationException problem : problems) {
                    progress.invalid(where(file, problem), mask.apply(problem.detail() != null
                            ? Messages.render(problem.detail(), locale) : problem.getMessage()));
                }
            }
            total += file.cases().isEmpty() ? 1 : file.cases().size();
            for (TestCase testCase : file.cases()) {
                if (testCase.valid()) {
                    progress.validated(testCase.label());
                    valid++;
                }
            }
        }
        progress.summary(total, valid, total - valid, null);
        return valid == total ? ExitCodes.OK : ExitCodes.FAILED;
    }

    /**
     * The problems of the selected test cases, each once; a file broken as a whole, which has no
     * cases, its one problem. A problem of a case that was not selected is not listed.
     */
    private static List<ValidationException> selectedProblems(ScenarioFile file) {
        if (file.cases().isEmpty()) {
            return file.problems();
        }
        return file.problems().stream()
                .filter(problem -> file.cases().stream().anyMatch(testCase -> testCase.problem() == problem))
                .toList();
    }

    /** The test case a problem belongs to when it is one case's alone; else the file. */
    private static String where(ScenarioFile file, ValidationException problem) {
        List<TestCase> owners = file.cases().stream().filter(testCase -> testCase.problem() == problem).toList();
        return owners.size() == 1 ? owners.getFirst().label() : file.sourceName();
    }

    /** The file's text, for masking; empty when it cannot be read (its problem then says so). */
    private static String text(DirectoryScenarioSource source, String name) {
        try (InputStream in = source.open(name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }
}
