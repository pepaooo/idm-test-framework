package com.idm.test.runner.ui;

import com.idm.test.engine.result.CleanupResult;
import com.idm.test.engine.result.CleanupStatus;
import com.idm.test.engine.result.ScenarioResult;
import com.idm.test.engine.result.StepResult;
import com.idm.test.engine.spi.FailureKind;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads what a workspace's runs left in {@code reports/<run-id>/results.json}. Never throws: a
 * folder or file that cannot be read, or is not a results file, is passed over (except in the
 * workspace-wide {@link #history}, which lists it without a result). A run folder with no
 * {@code results.json} at all is never listed: runs are found by their results files.
 */
public final class LastRuns {

    private static final String RESULTS = "results.json";
    /** {@code yyyyMMdd-HHmmss-<profile>}, with {@code -2}, {@code -3} when that folder existed. */
    private static final Pattern RUN_ID = Pattern.compile("\\d{8}-\\d{6}-(.+?)(-\\d+)?");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private LastRuns() {
    }

    /**
     * How one run ended, as its results file tells it. Every scenario in it counts once, as {@link
     * com.idm.test.runner.run.RunOutcome} counts it: passed, a finding, a setup problem or stopped.
     *
     * @param runId the run folder's name
     * @param at    when the results file was last written (the end of the run, or its latest scenario),
     *              ISO-8601 in UTC
     * @param profile the profile, from the run id; null when the folder name is not a run id
     * @param stopped the scenarios only a stop failed ({@link ScenarioResult#stoppedOnly()}); not in
     *                {@code setupProblems}
     */
    public record LastRun(String runId, String at, String profile, int passed, int findings, int setupProblems,
                          int stopped) {
    }

    /** The run whose {@code results.json} was written last, or empty when the workspace never ran. */
    public static Optional<LastRun> newest(Path workspace) {
        for (Path file : resultFiles(workspace)) {
            Optional<LastRun> run = read(file, workspace);
            if (run.isPresent()) {
                return run;
            }
        }
        return Optional.empty();
    }

    /**
     * How a scenario ended in a run: as {@link LastRun} counts it. {@link #STOPPED} is a scenario only a
     * stop failed ({@link ScenarioResult#stoppedOnly()}): it did not finish, so it tells nothing of how
     * the scenario fares. A stopped scenario whose step had already failed counts by that step's kind.
     */
    public enum Outcome {
        PASSED("passed"), FINDING("finding"), SETUP("setup"), STOPPED("stopped");

        private final String json;

        Outcome(String json) {
            this.json = json;
        }

        /** {@code passed}, {@code finding}, {@code setup} or {@code stopped}. */
        public String json() {
            return json;
        }
    }

    /**
     * Each of the {@code wanted} tests' outcome in the newest results file that ran it to its end, by
     * test key: the source name (the path under {@code scenarios/}, with {@code /}) of a single-test file,
     * {@code <source name>#<case name>} for a test case of a group. A run of one test does not hide the
     * others', and a stopped run hides none — never {@link Outcome#STOPPED}; no entry when every run of
     * it was stopped.
     *
     * <p>A source name's own key means a result of the file as a whole: a single test's, or a group file's
     * that did not load. For a group file it counts only when it is newer than every result of the file's
     * cases, and then those cases get no entry: their older results no longer tell how the file fares.
     * When a case's result is newer, the file's own key gets no entry, and each wanted case keeps its own
     * latest result. A result of a case that is not wanted (a renamed or removed one) never shows, but as a
     * newer run of the file it still makes an older whole-file result stale. Results files are read newest
     * first, and no more once every wanted test is settled.
     */
    public static Map<String, Outcome> lastOutcomes(Path workspace, Set<String> wanted) {
        return lastOutcomes(workspace, wanted, path -> { });
    }

    /** As {@link #lastOutcomes(Path, Set)}; {@code onRead} is told of each results file before it is read. */
    static Map<String, Outcome> lastOutcomes(Path workspace, Set<String> wanted, Consumer<Path> onRead) {
        Map<String, Outcome> outcomes = new HashMap<>();
        Set<String> settled = new HashSet<>();
        // per source name, whether its newest deciding result was of the file as a whole (true) or a case
        Map<String, Boolean> wholeFirst = new HashMap<>();
        for (Path file : resultFiles(workspace)) {
            if (settled.size() == wanted.size()) {
                break;
            }
            onRead.accept(file);
            scenarios(file).ifPresent(list -> {
                for (ScenarioOutcome s : list) {
                    String source = s.sourceName();
                    boolean testCase = source != null && !s.key().equals(source);
                    if (source == null || s.outcome() == Outcome.STOPPED) {
                        continue;
                    }
                    if (testCase && !wanted.contains(s.key())) {
                        // a case since renamed or removed: its result counts for nothing, but a run of the
                        // file newer than a whole-file result still makes that result stale
                        if (wholeFirst.putIfAbsent(source, false) == null && wanted.contains(source)) {
                            settled.add(source);
                        }
                        continue;
                    }
                    Boolean whole = wholeFirst.putIfAbsent(source, !testCase);
                    if (whole == null && !testCase) {
                        // newer than every wanted case's result: the file's own result, and its cases get none
                        if (wanted.contains(source)) {
                            outcomes.put(source, s.outcome());
                            settled.add(source);
                        }
                        wanted.stream().filter(key -> caseOf(key, source)).forEach(settled::add);
                    } else if (whole == null || !whole && testCase) {
                        // a wanted case's result came first: the file has no result of its own
                        if (whole == null && wanted.contains(source)) {
                            settled.add(source);
                        }
                        if (outcomes.putIfAbsent(s.key(), s.outcome()) == null) {
                            settled.add(s.key());
                        }
                    }
                }
            });
        }
        return outcomes;
    }

    /**
     * Whether the test key {@code key} is a test case of the file {@code source}: {@code source#name},
     * where {@code name} is a case name, never the rest of another file's path (a case name holds no
     * {@code /} and does not end in {@code .yaml} or {@code .yml}).
     */
    private static boolean caseOf(String key, String source) {
        if (!key.startsWith(source + "#")) {
            return false;
        }
        String name = key.substring(source.length() + 1);
        return !name.contains("/") && !name.endsWith(".yaml") && !name.endsWith(".yml");
    }

    /** The worse of two outcomes: {@code setup}, then {@code finding}, then {@code stopped}, then {@code passed}. */
    static Outcome worst(Outcome a, Outcome b) {
        return rank(a) >= rank(b) ? a : b;
    }

    private static int rank(Outcome outcome) {
        return switch (outcome) {
            case PASSED -> 0;
            case STOPPED -> 1;
            case FINDING -> 2;
            case SETUP -> 3;
        };
    }

    /**
     * One run in a history.
     *
     * @param at      as {@link LastRun#at}
     * @param profile as {@link LastRun#profile}
     * @param result  null only in the workspace-wide history, for a run whose {@code results.json} cannot be
     *                read; for a scenario's history, its outcome in that run; for the workspace's, the run's
     *                worst: {@code setup} when a scenario had a setup problem, else {@code finding} when
     *                one had a finding, else {@code stopped} when one was stopped, else {@code passed}
     */
    public record HistoryEntry(String runId, String at, String profile, String result) {
    }

    /**
     * The newest {@code limit} runs, newest first: every run, or only those that ran {@code scenario}
     * (a test key, as {@link #lastOutcomes} takes it) when it is not null. For the source name of a group
     * file, a run that ran any of its cases, with the worst of their outcomes. A run whose results file
     * cannot be read is listed with a null result when {@code scenario} is null, and passed over otherwise.
     */
    public static List<HistoryEntry> history(Path workspace, String scenario, int limit) {
        List<HistoryEntry> entries = new ArrayList<>();
        for (Path file : resultFiles(workspace)) {
            if (entries.size() >= limit) {
                break;
            }
            Optional<List<ScenarioOutcome>> scenarios = scenarios(file);
            if (scenarios.isEmpty() && scenario != null) {
                continue;
            }
            String result;
            if (scenarios.isEmpty()) {
                result = null;
            } else if (scenario == null) {
                result = scenarios.get().stream().map(ScenarioOutcome::outcome).reduce(LastRuns::worst)
                        .orElse(Outcome.PASSED).json();
            } else {
                result = scenarios.get().stream().filter(s -> scenario.equals(s.key())).findFirst()
                        .or(() -> scenarios.get().stream()
                                .filter(s -> scenario.equals(s.sourceName()) && !scenario.equals(s.key()))
                                .reduce((a, b) -> worst(a.outcome(), b.outcome()) == a.outcome() ? a : b))
                        .map(s -> s.outcome().json()).orElse(null);
                if (result == null) {
                    continue;
                }
            }
            String runId = file.getParent().getFileName().toString();
            entries.add(new HistoryEntry(runId, modified(file).toInstant().toString(), profile(runId, workspace),
                    result));
        }
        return entries;
    }

    /** The run of one {@code results.json}, or empty when it cannot be read as one. */
    public static Optional<LastRun> read(Path resultsJson, Path workspace) {
        return scenarios(resultsJson).map(list -> {
            int passed = 0;
            int findings = 0;
            int setup = 0;
            int stopped = 0;
            for (ScenarioOutcome scenario : list) {
                switch (scenario.outcome()) {
                    case PASSED -> passed++;
                    case FINDING -> findings++;
                    case SETUP -> setup++;
                    case STOPPED -> stopped++;
                }
            }
            String runId = resultsJson.getParent().getFileName().toString();
            return new LastRun(runId, modified(resultsJson).toInstant().toString(),
                    profile(runId, workspace), passed, findings, setup, stopped);
        });
    }

    /** One result of a results file: its test key, its file and how it ended. */
    private record ScenarioOutcome(String key, String sourceName, Outcome outcome) {
    }

    /** Every {@code reports/*}{@code /results.json}, the last written first; empty when there are none. */
    private static List<Path> resultFiles(Path workspace) {
        List<Path> files = new ArrayList<>();
        try (DirectoryStream<Path> runs = Files.newDirectoryStream(workspace.resolve("reports"))) {
            for (Path run : runs) {
                Path file = run.resolve(RESULTS);
                if (Files.isRegularFile(file)) {
                    files.add(file);
                }
            }
        } catch (IOException | UncheckedIOException | SecurityException e) {
            return List.of();
        }
        // The last written first; for the same time, the later run id (run ids sort by their start).
        files.sort(Comparator.comparing(LastRuns::modified)
                .thenComparing(file -> file.getParent().getFileName().toString()).reversed());
        return files;
    }

    /** The scenarios of one results file with their outcomes, or empty when it is not a results file. */
    private static Optional<List<ScenarioOutcome>> scenarios(Path resultsJson) {
        try {
            JsonNode root = JSON.readTree(Files.readAllBytes(resultsJson));
            if (root == null || !root.isArray()) {
                return Optional.empty();
            }
            List<ScenarioOutcome> list = new ArrayList<>();
            for (JsonNode scenario : root) {
                ScenarioResult result = outline(scenario);
                Outcome outcome = result.stoppedOnly() ? Outcome.STOPPED : result.success() ? Outcome.PASSED
                        : result.failureKind() == FailureKind.FINDING ? Outcome.FINDING : Outcome.SETUP;
                list.add(new ScenarioOutcome(result.key(), result.sourceName(), outcome));
            }
            return Optional.of(list);
        } catch (IOException | JacksonException | IllegalArgumentException | SecurityException e) {
            return Optional.empty();
        }
    }

    /**
     * Just what {@link ScenarioResult#failureKind()} and {@link ScenarioResult#stoppedOnly()} look at —
     * success, each step's success, kind and message key, the failure detail and its key, each cleanup
     * entry's status, whether a stop interrupted it (a missing {@code stopped} is false: the engine
     * writes it only when true) — so the rules stay in one place.
     */
    private static ScenarioResult outline(JsonNode scenario) {
        List<StepResult> steps = new ArrayList<>();
        for (JsonNode step : scenario.path("steps")) {
            String kind = step.path("failureKind").isString() ? step.path("failureKind").asString() : null;
            if (kind != null) {
                FailureKind.valueOf(kind); // an unknown kind is not a results file of ours
            }
            String messageKey = step.path("messageKey").isString() ? step.path("messageKey").asString() : null;
            steps.add(new StepResult(step.path("index").asInt(), step.path("type").asString(null), null,
                    step.path("success").asBoolean(), 0, null, null, null, null, null, messageKey, null, kind,
                    null, null, step.path("section").asString(null)));
        }
        List<CleanupResult> cleanup = new ArrayList<>();
        for (JsonNode entry : scenario.path("cleanup")) {
            CleanupStatus status = entry.path("status").isString()
                    ? CleanupStatus.valueOf(entry.path("status").asString()) : null;
            cleanup.add(new CleanupResult(entry.path("index").asInt(), entry.path("type").asString(null), null,
                    status, 0, null));
        }
        String detail = scenario.path("failureDetail").isString() ? scenario.path("failureDetail").asString() : null;
        String detailKey = scenario.path("failureDetailKey").isString()
                ? scenario.path("failureDetailKey").asString() : null;
        return new ScenarioResult(scenario.path("name").asString(null), scenario.path("sourceName").asString(null),
                scenario.path("success").asBoolean(), 0, steps, cleanup, detail, null, detailKey, null,
                scenario.path("stopped").asBoolean(false), List.of(),
                scenario.path("group").asString(null), scenario.path("testCase").asString(null));
    }

    /**
     * The profile in {@code runId}. A trailing {@code -<n>} is the collision suffix unless the whole
     * rest names a profile file of the workspace (a profile called {@code test-2}).
     */
    private static String profile(String runId, Path workspace) {
        Matcher matcher = RUN_ID.matcher(runId);
        if (!matcher.matches()) {
            return null;
        }
        String whole = runId.substring(16);
        if (matcher.group(2) != null && Files.isRegularFile(workspace.resolve("config/application-" + whole + ".yml"))) {
            return whole;
        }
        return matcher.group(1);
    }

    private static FileTime modified(Path file) {
        try {
            return Files.getLastModifiedTime(file);
        } catch (IOException | SecurityException e) {
            return FileTime.fromMillis(0);
        }
    }
}
