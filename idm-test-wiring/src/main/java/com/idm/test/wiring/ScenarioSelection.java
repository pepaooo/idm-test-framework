package com.idm.test.wiring;

import com.idm.test.engine.ScenarioFiles;
import com.idm.test.engine.ScenarioValidator;
import com.idm.test.engine.ValidationException;
import com.idm.test.engine.model.Scenario;
import com.idm.test.engine.model.ScenarioFile;
import com.idm.test.engine.model.TestCase;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Which files and test cases a run covers, from {@code file-glob[#case-glob]} patterns. */
public final class ScenarioSelection {

    /**
     * @param files     the selected files, each with only the selected cases: in the order of the first
     *                  pattern that names each, in source order among the files of one pattern (in source
     *                  order when no pattern is given)
     * @param unmatched the patterns that matched no file, or (with a case part) no case of a loadable file
     */
    public record Selection(List<ScenarioFile> files, List<String> unmatched) {

        public Selection {
            files = List.copyOf(files);
            unmatched = List.copyOf(unmatched);
        }

        /** Every selected case, in file and then case order. */
        public List<TestCase> cases() {
            return files.stream().flatMap(file -> file.cases().stream()).toList();
        }

        /** The scenarios of the valid selected cases. */
        public List<Scenario> runnable() {
            return cases().stream().filter(TestCase::valid).map(TestCase::scenario).toList();
        }
    }

    private ScenarioSelection() {
    }

    /**
     * No patterns selects everything, in folder order. A pattern with a case part keeps only the matching
     * cases of the files its file part matches; a broken file stays, with its one problem. Files come in
     * the order of the first pattern that names each, in folder order among the files of one pattern;
     * each file's cases keep their order.
     *
     * @throws ScenarioGlob.InvalidPatternException for a bad pattern
     */
    public static Selection load(ScenarioSource source, List<String> patterns, ScenarioValidator validator) {
        List<String> names;
        try {
            names = source.names();
        } catch (IOException e) {
            throw new UncheckedIOException("Could not list scenarios in " + source.describe(), e);
        }
        if (patterns.isEmpty()) {
            return new Selection(names.stream().map(name -> read(source, name, validator)).toList(), List.of());
        }
        List<ScenarioPattern> parsed = patterns.stream().map(ScenarioPattern::parse).toList();
        Set<String> matchedPatterns = new HashSet<>();
        List<ScenarioFile> files = new ArrayList<>();
        // each file's place: the first pattern that names it
        Map<String, Integer> firstPattern = new HashMap<>();
        for (String name : names) {
            List<ScenarioPattern> hits = new ArrayList<>();
            for (int i = 0; i < parsed.size(); i++) {
                if (!ScenarioGlob.select(List.of(name), parsed.get(i).file()).isEmpty()) {
                    hits.add(parsed.get(i));
                    firstPattern.putIfAbsent(name, i);
                }
            }
            if (hits.isEmpty()) {
                continue;
            }
            ScenarioFile file = read(source, name, validator);
            boolean broken = file.cases().isEmpty() && !file.problems().isEmpty();
            boolean wholeFile = hits.stream().anyMatch(hit -> hit.testCase() == null);
            List<TestCase> kept = new ArrayList<>();
            for (TestCase testCase : file.cases()) {
                if (wholeFile) {
                    kept.add(testCase);
                    continue;
                }
                for (ScenarioPattern hit : hits) {
                    if (testCase.name() != null && ScenarioGlob.matchesCase(hit.testCase(), testCase.name())) {
                        kept.add(testCase);
                        break;
                    }
                }
            }
            for (ScenarioPattern hit : hits) {
                if (broken || hit.testCase() == null) {
                    matchedPatterns.add(hit.toString());
                    continue;
                }
                for (TestCase testCase : kept) {
                    if (testCase.name() != null && ScenarioGlob.matchesCase(hit.testCase(), testCase.name())) {
                        matchedPatterns.add(hit.toString());
                        break;
                    }
                }
            }
            if (broken) {
                files.add(file);
            } else if (!kept.isEmpty()) {
                files.add(kept.size() == file.cases().size() ? file
                        : new ScenarioFile(file.sourceName(), file.group(), kept, file.problems()));
            }
        }
        List<String> unmatched = new ArrayList<>();
        for (int i = 0; i < patterns.size(); i++) {
            if (!matchedPatterns.contains(parsed.get(i).toString())) {
                unmatched.add(patterns.get(i));
            }
        }
        // stable: folder order among the files of one pattern
        files.sort(Comparator.comparing(file -> firstPattern.get(file.sourceName())));
        return new Selection(files, unmatched);
    }

    /** A file that cannot be read is a broken file with that one problem, so the others still run. */
    private static ScenarioFile read(ScenarioSource source, String name, ScenarioValidator validator) {
        try (InputStream in = source.open(name)) {
            return ScenarioFiles.read(in, name, validator);
        } catch (IOException e) {
            return new ScenarioFile(name, null, List.of(), List.of(new ValidationException(name, e.toString(), e)));
        }
    }
}
