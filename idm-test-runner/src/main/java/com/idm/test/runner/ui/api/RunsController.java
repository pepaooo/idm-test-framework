package com.idm.test.runner.ui.api;

import com.idm.test.engine.ScenarioLoader;
import com.idm.test.engine.model.ScenarioGroup;
import com.idm.test.engine.model.TestCaseSpec;
import com.idm.test.engine.result.PdfReportWriter;
import com.idm.test.engine.result.RunFolder;
import com.idm.test.engine.spi.Message;
import com.idm.test.runner.IdmTest;
import com.idm.test.runner.ui.LastRuns;
import com.idm.test.runner.ui.RunSessions;
import com.idm.test.runner.ui.UiSession;
import com.idm.test.runner.ui.WorkspaceFiles;
import com.idm.test.wiring.DirectoryScenarioSource;
import com.idm.test.wiring.ScenarioGlob;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Runs from the workbench, one at a time ({@link RunSessions}):
 * <ul>
 *   <li>{@code POST /api/runs} {@code {profile, scenarios, onlyFindings, locale}} starts a run of the current
 *       workspace and answers 202 {@code {runId}} (null when the run was refused before it had a folder;
 *       the events say why); 409 {@code ui.run.busy} while one is active, 409 {@code ui.workspace.switched}
 *       when another tab opened another workspace meanwhile. {@code scenarios} is a list of
 *       workspace-relative scenario paths (a test case of a group file as
 *       {@code scenarios/<path>#<case name>}), {@code "all"} (also when left out) or {@code {"folder":
 *       "scenarios/<sub>"}}; {@code onlyFindings} keeps the tests (a group file's test cases one by one)
 *       whose last result was a finding or a setup problem. {@code locale} ({@code en}, {@code es}) is the
 *       run's language, the UI's by default.</li>
 *   <li>{@code GET /api/runs/current/events}: Server-Sent Events of the current or most recent run —
 *       those so far, then the new ones; the stream ends after the run's last event; 204 before any run.
 *       Events have ids {@code <process>.<run>:<index>}; with {@code Last-Event-ID} of the same run and process the stream
 *       resumes after that event, and is 204 when the run has ended and nothing is newer.
 *       {@code runStarted}, {@code scenarioStarted}, {@code stepStarted}, {@code attempt},
 *       {@code stepFinished} (the masked step result as in {@code results.json}), {@code scenarioFinished}
 *       {@code {result, failureLine}}, {@code warning} and {@code refused} {@code {key, message}},
 *       {@code runFinished} (the outcome without the folder, with {@code reportUrl}).</li>
 *   <li>{@code POST /api/runs/current/stop} stops the active run at once (202 {@code {runId}}); 409
 *       {@code ui.run.none} when no run is active — a conflict with the workbench's state, like busy.</li>
 *   <li>{@code GET /api/runs/history?scenario=} the newest 200 runs of {@code reports/} (a run whose
 *       results file cannot be read has a null {@code result}), or the newest 10 of one scenario or test case
 *       ({@code scenarios/<path>#<case name>}; unreadable ones left out), as {@code {runId, at, profile, result}}.</li>
 *   <li>{@code GET /reports/<runId>/report.html} a run's report; 404 unless {@code runId} is a run id and
 *       the file's real location is in the workspace's {@code reports/<runId>/}.</li>
 *   <li>{@code GET /reports/<runId>/report.pdf?kind=summary|detailed} the run's PDF, built in memory on
 *       request and never stored; 404 as for the HTML report or when {@code results.json} is unreadable,
 *       409 while that run is active, 400 for another {@code kind}.</li>
 * </ul>
 * Paths follow {@link WorkspaceFiles}'s rules (400 {@code ui.file.badPath}). GETs only read.
 */
@RestController
class RunsController {

    private static final int HISTORY = 10;
    private static final int HISTORY_ALL = 200;
    /** A run folder's name ({@code yyyyMMdd-HHmmss-<profile>}, maybe {@code -<n>}); the profile as runs accept it. */
    private static final Pattern RUN_ID = Pattern.compile("\\d{8}-\\d{6}-[A-Za-z0-9_.-]+");
    private static final String REPORT = "report" + ".html";
    private static final String PDF = "report" + ".pdf";
    private static final Logger LOG = LoggerFactory.getLogger(RunsController.class);

    private final UiSession session;
    private final RunSessions runs;

    RunsController(UiSession session, RunSessions runs) {
        this.session = session;
        this.runs = runs;
    }

    record StartRequest(String profile, JsonNode scenarios, Boolean onlyFindings, String locale) {
    }

    record Started(String runId) {
    }

    @PostMapping("/api/runs")
    ResponseEntity<Started> start(@RequestBody StartRequest request) {
        Path workspace = workspace();
        if (runs.active()) {
            throw busy();
        }
        String profile = LabController.profile(request.profile());
        Locale locale = locale(request.locale());
        List<String> patterns = select(workspace, request.scenarios(), Boolean.TRUE.equals(request.onlyFindings()));
        try {
            String runId = runs.start(workspace, profile, patterns, locale, session::workspace);
            return ResponseEntity.status(HttpStatus.ACCEPTED).body(new Started(runId));
        } catch (RunSessions.BusyException e) {
            throw busy();
        } catch (RunSessions.SwitchedException e) {
            // another tab opened another workspace since this request was let in
            Path current = session.workspace();
            Path name = current == null ? null : current.getFileName();
            throw new ApiError(HttpStatus.CONFLICT, Message.of("runner.ui.workspace.switched",
                    name != null ? name.toString() : String.valueOf(current)));
        }
    }

    @GetMapping(value = "/api/runs/current/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    ResponseEntity<SseEmitter> events(@RequestHeader(value = "Last-Event-ID", required = false) String lastEventId) {
        SseEmitter emitter = runs.subscribe(lastEventId);
        if (emitter == null) {
            return ResponseEntity.noContent().build();
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(emitter);
    }

    @PostMapping("/api/runs/current/stop")
    ResponseEntity<Started> stop() {
        if (!runs.stop()) {
            throw new ApiError(HttpStatus.CONFLICT, Message.of("runner.ui.run.none"));
        }
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(new Started(runs.activeRunId()));
    }

    @GetMapping("/api/runs/history")
    List<LastRuns.HistoryEntry> history(@RequestParam(required = false) String scenario) {
        Path workspace = workspace();
        String key = scenario == null || scenario.isBlank() ? null : historyKey(workspace, scenario);
        return LastRuns.history(workspace, key, key == null ? HISTORY_ALL : HISTORY);
    }

    @GetMapping("/reports/{runId}/" + REPORT)
    ResponseEntity<byte[]> report(@PathVariable String runId) {
        Path folder = runFolder(runId);
        try {
            Path file = folder.resolve(REPORT).toRealPath();
            if (!file.startsWith(folder) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                throw notFound();
            }
            return ResponseEntity.ok()
                    .contentType(new MediaType(MediaType.TEXT_HTML, StandardCharsets.UTF_8))
                    .cacheControl(CacheControl.noStore())
                    // The report's own script runs in a sandbox: not with the workbench's origin and cookie.
                    .header("Content-Security-Policy", "sandbox allow-scripts; frame-ancestors 'none'")
                    .body(Files.readAllBytes(file));
        } catch (IOException e) {
            // missing, unreadable (access denied), a loop of links: no report to serve
            throw notFound();
        }
    }

    @GetMapping("/reports/{runId}/" + PDF)
    ResponseEntity<byte[]> pdf(@PathVariable String runId, @RequestParam(defaultValue = "summary") String kind) {
        Path folder = runFolder(runId);
        PdfReportWriter.Kind parsed;
        try {
            parsed = PdfReportWriter.Kind.parse(kind);
        } catch (IllegalArgumentException e) {
            throw ApiError.badRequest("runner.ui.request.invalid", "kind");
        }
        if (runId.equals(runs.activeRunId())) {
            throw new ApiError(HttpStatus.CONFLICT, Message.of("runner.ui.run.busy"));
        }
        contained(folder, "results.json", true);
        contained(folder, "run.json", false);
        byte[] bytes;
        try {
            RunFolder read = RunFolder.read(folder, null, session.locale());
            bytes = PdfReportWriter.render(read, parsed, "idmtest " + IdmTest.version());
        } catch (RunFolder.Unreadable e) {
            throw notFound();
        } catch (RuntimeException e) {
            // Nothing of the exception goes out or into the log: its message may carry run data.
            LOG.warn("PDF report of run {} could not be rendered", runId);
            throw new ApiError(HttpStatus.INTERNAL_SERVER_ERROR, Message.of("runner.ui.unexpected", e.getClass().getSimpleName()));
        }
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(PdfReportWriter.fileName(runId, parsed)).build().toString())
                .body(bytes);
    }

    /**
     * Requires {@code folder/name}, when it exists (always when {@code required}), to be a regular file
     * whose real location is in {@code folder}, as {@code report.html} is: the PDF is rendered from these
     * files, which {@link RunFolder} would follow wherever a link points.
     *
     * @throws ApiError 404 when it is not
     */
    private static void contained(Path folder, String name, boolean required) {
        Path file = folder.resolve(name);
        if (!required && !Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try {
            Path real = file.toRealPath();
            if (!real.startsWith(folder) || !Files.isRegularFile(real, LinkOption.NOFOLLOW_LINKS)) {
                throw notFound();
            }
        } catch (IOException e) {
            throw notFound();
        }
    }

    /**
     * The real folder {@code reports/<runId>/} of the open workspace.
     *
     * @throws ApiError 404 unless {@code runId} is a run id and the folder's real location is in the
     *                  workspace's {@code reports/}
     */
    private Path runFolder(String runId) {
        Path workspace = session.workspace();
        if (workspace == null || !RUN_ID.matcher(runId).matches() || runId.contains("..")) {
            throw notFound();
        }
        try {
            Path reports = workspace.resolve("reports").toRealPath();
            Path folder = reports.resolve(runId).toRealPath();
            if (!folder.equals(reports.resolve(runId))) {
                throw notFound();
            }
            return folder;
        } catch (IOException e) {
            throw notFound();
        }
    }

    @PreDestroy
    void close() {
        runs.shutdown();
    }

    // --- selection --------------------------------------------------------------------------------

    /**
     * The scenario patterns for the run: none for all of them, else each chosen test's pattern — its
     * file's name, and for one test case {@code #} and the case's name — with glob characters escaped so
     * that it matches only itself. With {@code onlyFindings}, a chosen group file stands for its test
     * cases, and each test is kept by its own last result; a group file whose cases have no result, and
     * whose newest result of the file as a whole is a finding or setup problem, is kept as the whole file.
     */
    private static List<String> select(Path workspace, JsonNode scenarios, boolean onlyFindings) {
        List<String> names = names(workspace);
        List<Chosen> chosen;
        String where = "scenarios/";
        boolean all = false;
        WorkspaceFiles files = new WorkspaceFiles(workspace);
        if (scenarios == null || scenarios.isNull() || scenarios.isString() && scenarios.asString().equals("all")) {
            chosen = files(names);
            all = true;
        } else if (scenarios.isArray() && !scenarios.isEmpty()) {
            Set<Chosen> set = new LinkedHashSet<>();
            for (JsonNode path : scenarios) {
                if (!path.isString()) {
                    throw ApiError.badRequest("runner.ui.request.invalid", "scenarios");
                }
                Chosen one = chosen(workspace, path.asString(), names);
                if (one == null) {
                    throw new ApiError(HttpStatus.NOT_FOUND, Message.of("runner.ui.run.noSuchScenario", path.asString()));
                }
                set.add(one);
            }
            chosen = List.copyOf(set);
        } else if (scenarios.isObject() && scenarios.size() == 1 && scenarios.path("folder").isString()) {
            String folder = scenarios.get("folder").asString();
            String prefix = under(files, folder);
            where = folder;
            all = prefix.isEmpty();
            chosen = files(all ? names : names.stream().filter(name -> name.startsWith(prefix + "/")).toList());
        } else {
            throw ApiError.badRequest("runner.ui.request.invalid", "scenarios");
        }
        if (onlyFindings) {
            // each chosen test, and for a group file its file too: its cases' keys
            Map<Chosen, List<Chosen>> tests = new LinkedHashMap<>();
            Set<String> keys = new HashSet<>();
            for (Chosen one : chosen) {
                List<String> cases = one.testCase() == null ? testCases(workspace, one.file()) : List.of();
                List<Chosen> of = cases.stream().map(name -> new Chosen(one.file(), name)).toList();
                tests.put(one, of);
                keys.add(one.key());
                of.forEach(test -> keys.add(test.key()));
            }
            Map<String, LastRuns.Outcome> last = LastRuns.lastOutcomes(workspace, keys);
            List<Chosen> kept = new ArrayList<>();
            tests.forEach((one, cases) -> {
                List<Chosen> found = cases.stream().filter(test -> foundSomething(last.get(test.key()))).toList();
                boolean noCaseResult = cases.stream().allMatch(test -> last.get(test.key()) == null);
                if (!found.isEmpty()) {
                    kept.addAll(found);
                } else if ((cases.isEmpty() || noCaseResult) && foundSomething(last.get(one.key()))) {
                    // a single test, or a group file whose newest result is a failure of the file as a
                    // whole (newer than any case's): it runs as the whole file
                    kept.add(one);
                }
            });
            chosen = kept;
            if (chosen.isEmpty()) {
                throw ApiError.badRequest("runner.ui.run.noFindings");
            }
            all = false;
        }
        if (chosen.isEmpty()) {
            throw ApiError.badRequest("runner.ui.run.noScenarios", where);
        }
        if (all) {
            return List.of();
        }
        return chosen.stream().map(Chosen::pattern).toList();
    }

    private static boolean foundSomething(LastRuns.Outcome outcome) {
        return outcome == LastRuns.Outcome.FINDING || outcome == LastRuns.Outcome.SETUP;
    }

    /** A chosen test: a whole file ({@code testCase} null) or one test case of a group file. */
    private record Chosen(String file, String testCase) {

        /** The test key, as runs and their results name it. */
        String key() {
            return testCase == null ? file : file + "#" + testCase;
        }

        String pattern() {
            return testCase == null ? ScenarioGlob.escape(file)
                    : ScenarioGlob.escape(file) + "#" + ScenarioGlob.escape(testCase);
        }
    }

    private static List<Chosen> files(List<String> names) {
        return names.stream().map(name -> new Chosen(name, null)).toList();
    }

    /**
     * The test at the workspace-relative {@code path}: a scenario file, or {@code <file>#<case name>}
     * for a test case of a group file (a case name never holds {@code #}, so the last one splits); null
     * when there is no such file or case.
     *
     * @throws ApiError 400 when the path is not one under {@code scenarios/}
     */
    private static Chosen chosen(Path workspace, String path, List<String> names) {
        int hash = path.lastIndexOf('#');
        if (hash >= 0) {
            String file = quietName(workspace, path.substring(0, hash));
            if (file != null && names.contains(file)) {
                String testCase = path.substring(hash + 1);
                if (testCases(workspace, file).contains(testCase)) {
                    return new Chosen(file, testCase);
                }
                // a file whose own name holds '#', or no such case
                String whole = quietName(workspace, path);
                return whole != null && names.contains(whole) ? new Chosen(whole, null) : null;
            }
        }
        String name = scenarioName(workspace, path);
        return names.contains(name) ? new Chosen(name, null) : null;
    }

    /** As {@link #scenarioName}, or null when {@code path} is not a scenario path. */
    private static String quietName(Path workspace, String path) {
        try {
            return scenarioName(workspace, path);
        } catch (ApiError e) {
            return null;
        }
    }

    /**
     * The test case names of the group file {@code name}, in file order, read without validating it;
     * none for a single-test file or a file that does not load.
     */
    private static List<String> testCases(Path workspace, String name) {
        try (InputStream in = new DirectoryScenarioSource(workspace.resolve("scenarios")).open(name)) {
            if (in != null && ScenarioLoader.loadDocument(in, name) instanceof ScenarioGroup group) {
                return group.tests().stream().map(TestCaseSpec::name).toList();
            }
            return List.of();
        } catch (IOException | RuntimeException e) {
            return List.of();
        }
    }

    /** The scenarios of the workspace, as the runner names them (paths under {@code scenarios/}). */
    private static List<String> names(Path workspace) {
        try {
            return new DirectoryScenarioSource(workspace.resolve("scenarios")).names();
        } catch (NoSuchFileException e) {
            return List.of();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * The test key of {@code path} for its history: as {@link #chosen} when the scenario exists, else
     * as written (a deleted file or case still has its runs).
     */
    private static String historyKey(Path workspace, String path) {
        Chosen chosen = chosen(workspace, path, names(workspace));
        if (chosen != null) {
            return chosen.key();
        }
        int hash = path.lastIndexOf('#');
        String file = hash >= 0 ? quietName(workspace, path.substring(0, hash)) : null;
        return file != null ? file + path.substring(hash) : scenarioName(workspace, path);
    }

    /** The runner's name of the scenario at the workspace-relative {@code path}. */
    private static String scenarioName(Path workspace, String path) {
        String name = under(new WorkspaceFiles(workspace), path);
        if (name.isEmpty()) {
            throw ApiError.badRequest("runner.ui.file.badPath", path);
        }
        return name;
    }

    private static String under(WorkspaceFiles files, String path) {
        try {
            return files.underScenarios(path);
        } catch (WorkspaceFiles.FileException e) {
            throw ApiError.badRequest("runner.ui.file.badPath", e.subject());
        }
    }

    // --- helpers ------------------------------------------------------------------------------------

    private Path workspace() {
        Path workspace = session.workspace();
        if (workspace == null) {
            throw ApiError.badRequest("runner.ui.workspace.none");
        }
        return workspace;
    }

    private Locale locale(String tag) {
        if (tag == null || tag.isBlank()) {
            return session.locale();
        }
        return switch (tag) {
            case "en" -> Locale.ENGLISH;
            case "es" -> Locale.of("es");
            default -> throw ApiError.badRequest("runner.ui.run.badLocale", tag);
        };
    }

    private static ApiError busy() {
        return new ApiError(HttpStatus.CONFLICT, Message.of("runner.ui.run.busy"));
    }

    private static ApiError notFound() {
        return new ApiError(HttpStatus.NOT_FOUND, Message.of("runner.ui.request.notFound"));
    }
}
