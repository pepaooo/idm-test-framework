package com.idm.test.runner.run;

import com.idm.test.connector.database.client.MultiDatabaseConnector;
import com.idm.test.connector.database.config.DatabaseProperties;
import com.idm.test.connector.exec.client.CommandConnector;
import com.idm.test.connector.file.client.DelimitedFileConnector;
import com.idm.test.connector.ldap.client.LdapDirectories;
import com.idm.test.connector.rest.client.IdmRestConnector;
import com.idm.test.connector.rest.client.RestAuthenticator;
import com.idm.test.connector.rest.config.RestProperties;
import com.idm.test.connector.soap.client.ResourceServiceConnector;
import com.idm.test.connector.soap.client.RoleServiceConnector;
import com.idm.test.connector.soap.config.SoapProperties;
import com.idm.test.core.config.TestExecutorProperties;
import com.idm.test.core.engine.TestExecutor;
import com.idm.test.engine.ScenarioEngine;
import com.idm.test.engine.ValidationException;
import com.idm.test.engine.functions.FunctionEnvironment;
import com.idm.test.engine.i18n.Messages;
import com.idm.test.engine.i18n.ReportLocale;
import com.idm.test.engine.model.Scenario;
import com.idm.test.engine.model.ScenarioFile;
import com.idm.test.engine.model.TestCase;
import com.idm.test.engine.result.CleanupResult;
import com.idm.test.engine.result.RunInfo;
import com.idm.test.engine.result.ScenarioResult;
import com.idm.test.engine.result.StepResult;
import com.idm.test.engine.spi.FailureKind;
import com.idm.test.engine.spi.Message;
import com.idm.test.engine.spi.RunListener;
import com.idm.test.engine.spi.CommandApproval;
import com.idm.test.engine.spi.StepType;
import com.idm.test.runner.DriverCheck;
import com.idm.test.runner.DriverLoader;
import com.idm.test.runner.ExitCodes;
import com.idm.test.runner.GitTracking;
import com.idm.test.runner.RunLog;
import com.idm.test.runner.RunnerApplication;
import com.idm.test.runner.RunnerSettings;
import com.idm.test.runner.commands.ApprovalStore;
import com.idm.test.runner.functions.FunctionApprovals;
import com.idm.test.runner.functions.RunFunctions;
import com.idm.test.engine.result.SecretValues;
import com.idm.test.runner.SecretMask;
import com.idm.test.runner.SecretsEnv;
import com.idm.test.runner.SecretsInitializer;
import com.idm.test.runner.UsageException;
import com.idm.test.runner.ValidateCommand;
import com.idm.test.runner.Workspace;
import com.idm.test.utils.data.TestDataGenerator;
import com.idm.test.wiring.DirectoryScenarioSource;
import com.idm.test.wiring.EngineFactory;
import com.idm.test.wiring.EngineSettings;
import com.idm.test.wiring.RealEnvironmentGuards;
import com.idm.test.wiring.RunInfos;
import com.idm.test.wiring.RunRecorder;
import com.idm.test.wiring.ScenarioNeeds;
import com.idm.test.wiring.ScenarioSelection.Selection;
import com.idm.test.wiring.StepRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.logging.LoggingApplicationListener;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Runs a workspace's scenarios against the systems of a profile, telling a {@link RunEvents} as it
 * goes: {@code idmtest run} and the workbench both run through it. The order is fixed: workspace and
 * profile file, {@code secrets.env}, the Git warning, the run folder and its log, the workspace's
 * JDBC drivers, Spring, the function library (its files, JARs, settings and approval), scenario
 * selection, loading and validation, the driver check, then the guards; only then does any scenario
 * run. The library's JARs are closed when the run ends, or once an abandoned call has ended. The context starts lazily, so the guards read settings
 * before any connector is even built.
 * <p>
 * Every text the events carry, and every result written, is masked with the run's secret values.
 * A stop requested between scenarios starts no more; one requested during a scenario is the
 * engine's to notice, and the scenario's cleanup does not run.
 */
public final class RunService {

    private static final Logger LOG = LoggerFactory.getLogger(RunService.class);

    private static final String RESULTS_FILE = "results.json";

    /** The last run's secret values, for tests that need to know what a run generated. */
    private volatile SecretValues lastSecretValues;
    /** Concatenated so CatalogTest, which reads {@code "report.*"} literals as message keys, skips it. */
    private static final String REPORT_FILE = "report" + ".html";

    private final Clock clock;
    private final boolean verbose;
    /** Applies a run's logging settings in a process that has its own logging (the workbench); null for Spring Boot's. */
    private final Consumer<Environment> hostLogging;

    /** A service on the system clock whose run log stays off the console. */
    public RunService() {
        this(Clock.systemDefaultZone(), false);
    }

    /**
     * @param clock   names the run folders
     * @param verbose whether the console echoes the (masked) run log, as {@code --verbose} does
     */
    public RunService(Clock clock, boolean verbose) {
        this(clock, verbose, null);
    }

    /**
     * @param hostLogging when not null, a run does not let Spring Boot initialise logging — that resets
     *                    the process's Logback, under a host such as the workbench serving requests —
     *                    and this applies the run's logging settings instead, from the run's environment,
     *                    once it is prepared; null (the CLI) leaves logging to Spring Boot
     */
    public RunService(Clock clock, boolean verbose, Consumer<Environment> hostLogging) {
        this.clock = clock;
        this.verbose = verbose;
        this.hostLogging = hostLogging;
    }

    /**
     * Runs {@code request}; {@code stopRequested} is polled between scenarios and by the engine
     * during each one. Returns how it ended, which {@link RunEvents#runFinished} also hears when
     * the run got to the end.
     */
    public RunOutcome run(RunRequest request, RunEvents listener, BooleanSupplier stopRequested) {
        // A listener that throws (a browser gone mid-run) never changes the run or what it writes.
        RunEvents events = new Guarded(listener);
        Map<String, String> environment = request.environmentOverride();
        Map<String, String> variables = environment == null ? System.getenv() : environment;
        // One language for the run: the request's, then IDM_TEST_LOCALE, then -Didm.test.locale, then
        // the profile's idm.test.report.locale, then English. The first three are known now and are
        // handed to Spring as the command-line idm.test.report.locale, so the events and the report
        // agree; only messages before Spring starts cannot see the profile file.
        String localeTag = request.locale() != null ? request.locale().toLanguageTag()
                : firstNonBlank(variables.get("IDM_TEST_LOCALE"), System.getProperty("idm.test.locale"));
        Locale early;
        try {
            early = ReportLocale.resolve(localeTag);
        } catch (ReportLocale.UnsupportedLocaleException e) {
            return refused(events, Message.of("engine.text", e.getMessage()), e.getMessage(), null, null);
        }
        if (request.profile() == null) {
            Message reason = Message.of("runner.run.needsProfile");
            return refused(events, reason, Messages.render(reason, early), null, null);
        }

        Workspace workspace;
        Map<String, String> secrets;
        try {
            workspace = Workspace.open(request.workspace());
            Workspace.requireProfile(workspace, request.profile());
            secrets = SecretsEnv.read(workspace.secretsFile());
        } catch (UsageException e) {
            return refused(events, e.detail(), Messages.render(e.detail(), early), null, null);
        }
        if (Files.exists(workspace.secretsFile()) && GitTracking.isTracked(workspace.root(), workspace.secretsFile())) {
            Message warning = GitTracking.trackedWarning();
            events.warning(warning, Messages.render(warning, early));
        }
        // The values the run will use, environment variables included, not only the file's.
        // Plus every password the run generates or is given under a secret-looking key (ITF-33).
        SecretValues live = new SecretValues();
        lastSecretValues = live;
        SecretMask mask = SecretMask.of(secrets, variables).with(live);

        Path folder = workspace.newRunFolder(request.profile(), clock);
        events.runFolder(folder.getFileName().toString());
        Context run = new Context(workspace, request, secrets, folder, mask, events, stopRequested, variables);
        try (RunLog runLog = RunLog.start(folder.resolve("run.log"), verbose, mask)) {
            LOG.info("idmtest run: workspace {}, profile {}", workspace.root(), request.profile());
            Thread thread = Thread.currentThread();
            ClassLoader previousLoader = thread.getContextClassLoader();
            DriverLoader.Drivers drivers;
            try {
                // Before Spring starts, so every pool the context builds can reach the drivers.
                drivers = DriverLoader.open(workspace.drivers(), previousLoader);
            } catch (RuntimeException | Error e) {
                return run.startFailed(e, early);
            }
            for (Path skipped : drivers.skipped()) {
                Message warning = Message.of("runner.drivers.tracked", DriverLoader.shown(workspace.drivers(), skipped));
                events.warning(warning, Messages.render(warning, early));
            }
            List<Path> jars = new ArrayList<>(DriverLoader.installJars(System.getProperty("loader.path")));
            jars.addAll(drivers.jars());
            LOG.info("driver jars loaded: {}", jars);
            try (drivers) {
                if (drivers.loader() != null) {
                    // A pool loads a driver-class-name through the context class loader.
                    thread.setContextClassLoader(drivers.loader());
                }
                return run.startAndRun(localeTag, runLog, early);
            } finally {
                thread.setContextClassLoader(previousLoader);
            }
        }
    }

    /**
     * Hands the run's prepared environment to {@link #hostLogging}: a class, not a lambda, so Spring sees
     * the event type.
     */
    private ApplicationListener<ApplicationEnvironmentPreparedEvent> hostLoggingListener() {
        return new ApplicationListener<>() {
            @Override
            public void onApplicationEvent(ApplicationEnvironmentPreparedEvent event) {
                hostLogging.accept(event.getEnvironment());
            }
        };
    }

    /** A refusal before the run has a folder. */
    private static RunOutcome refused(RunEvents events, Message reason, String text, String trace, Path folder) {
        events.refused(reason, text, trace);
        return new RunOutcome(folder == null ? null : folder.getFileName().toString(), folder, 0, 0, 0, 0, 0, false,
                ExitCodes.CANNOT_START);
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.strip();
            }
        }
        return null;
    }

    /** The deepest cause's first line: the part of a Spring start-up failure that names the problem. */
    private static String describe(Throwable e) {
        Throwable root = e;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        String message = root.getMessage();
        if (message == null || message.isBlank()) {
            return root.getClass().getSimpleName();
        }
        return message.lines().findFirst().orElse(message).strip();
    }

    /**
     * The command-line arguments for Spring: the profile and the run's language, with lazy
     * initialisation and the logging outputs pinned so that no configuration file can change them. A
     * lazy context builds no connector before the guards have read the settings.
     */
    private static String[] springArgs(String profile, String localeTag) {
        List<String> args = new ArrayList<>(List.of(RunnerSettings.commandLineArgs(profile, localeTag)));
        args.add("--spring.main.lazy-initialization=true");
        // The run's masked run.log is the only log output: no settings file may add a log file
        // or a Logback configuration of its own, which would receive secrets.env values unmasked.
        args.add("--logging.file.name=");
        args.add("--logging.file.path=");
        args.add("--logging.config=");
        return args.toArray(String[]::new);
    }

    /** One run, from its folder to the outcome. */
    private final class Context {

        private final Workspace workspace;
        private final RunRequest request;
        private final Map<String, String> secrets;
        private final Path folder;
        private final String runId;
        private final SecretMask mask;
        private final RunEvents events;
        private final BooleanSupplier stopRequested;
        private final Map<String, String> variables;
        private ConfigurableApplicationContext context;

        Context(Workspace workspace, RunRequest request, Map<String, String> secrets, Path folder, SecretMask mask, RunEvents events,
                BooleanSupplier stopRequested, Map<String, String> variables) {
            this.workspace = workspace;
            this.request = request;
            this.secrets = secrets;
            this.folder = folder;
            this.runId = folder.getFileName().toString();
            this.mask = mask;
            this.events = events;
            this.stopRequested = stopRequested;
            this.variables = variables;
        }

        /** The run cannot start: the reason masked, and the masked stack trace; exit 2. */
        RunOutcome startFailed(Throwable e, Locale locale) {
            LOG.error("The run could not start", e);
            Message reason = Message.of("runner.run.startFailed", mask.apply(describe(e)));
            return refusedHere(reason, Messages.render(reason, locale), mask.stackTrace(e));
        }

        RunOutcome refusedHere(Message reason, String text, String trace) {
            return refused(events, reason, text, trace, folder);
        }

        /**
         * Starts Spring with the run's settings and runs the scenarios; the context is closed after.
         * The request's environment, when not null, replaces the real environment variables in Spring.
         */
        RunOutcome startAndRun(String localeTag, RunLog runLog, Locale early) {
            Map<String, String> fakeEnvironment = request.environmentOverride();
            try {
                SpringApplicationBuilder builder = new SpringApplicationBuilder(RunnerApplication.class)
                        .web(WebApplicationType.NONE)
                        .lazyInitialization(true)
                        .registerShutdownHook(false)
                        .properties(RunnerSettings.defaultProperties(workspace))
                        .initializers(new SecretsInitializer(secrets))
                        .listeners(runLog.listener());
                if (hostLogging != null) {
                    SpringApplication application = builder.application();
                    List<ApplicationListener<?>> listeners = new ArrayList<>(application.getListeners());
                    listeners.removeIf(LoggingApplicationListener.class::isInstance);
                    listeners.add(hostLoggingListener());
                    application.setListeners(listeners);
                }
                if (fakeEnvironment != null) {
                    builder.initializers(started -> started.getEnvironment().getPropertySources().replace(
                            StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                            new SystemEnvironmentPropertySource(
                                    StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                                    new LinkedHashMap<String, Object>(fakeEnvironment))));
                }
                context = builder.run(springArgs(request.profile(), localeTag));
            } catch (RuntimeException | Error e) {
                return startFailed(e, early);
            }
            try (ConfigurableApplicationContext started = context) {
                return execute();
            }
        }

        private RunOutcome execute() {
            Environment environment = context.getEnvironment();
            Locale locale;
            try {
                locale = RunInfos.locale(environment, variables.get("IDM_TEST_LOCALE"),
                        System.getProperty("idm.test.locale"));
            } catch (ReportLocale.UnsupportedLocaleException e) {
                String text = mask.apply(e.getMessage());
                return refusedHere(Message.of("engine.text", text), text, null);
            }
            // The workspace's function library, its JARs and settings, before validation needs the library
            RunFunctions functions;
            try {
                functions = RunFunctions.open(workspace, request.profile(), environment, mask.live(), runId,
                        FunctionApprovals.inUserHome());
            } catch (UsageException e) {
                return refusedUsage(e, locale);
            } catch (RuntimeException e) {
                return startFailed(e, locale);
            }
            try (functions) {
                return execute(environment, locale, functions.environment());
            }
        }

        private RunOutcome execute(Environment environment, Locale locale, FunctionEnvironment functions) {
            DirectoryScenarioSource source = new DirectoryScenarioSource(workspace.scenarios());
            Loaded loaded;
            try {
                loaded = load(ValidateCommand.select(source, request.scenarios(),
                        EngineFactory.validator(StepRegistry.forValidation(), functions.library())));
                checkDrivers(loaded);
                requireNotEmbedded(environment);
                RealEnvironmentGuards.checkSelected(environment, source, loaded.runnable(), locale,
                        context.getBean(RestProperties.class), context.getBean(DatabaseProperties.class),
                        soapProperties(environment), context.getBean(DelimitedFileConnector.class),
                        context.getBean(CommandConnector.class), commandApproval(), functions);
            } catch (UsageException e) {
                return refusedUsage(e, locale);
            } catch (RealEnvironmentGuards.Refusal e) {
                String message = mask.apply(e.getMessage());
                LOG.error("Refused: {}", message);
                Message reason = e.detail() == null ? Message.of("engine.text", message) : mask.message(e.detail());
                return refusedHere(reason, message, null);
            } catch (RuntimeException e) {
                return startFailed(e, locale);
            }

            ScenarioEngine engine;
            RunInfo runInfo;
            try {
                engine = engine(functions);
                runInfo = mask.runInfo(runInfo(environment, loaded));
            } catch (ReportLocale.UnsupportedLocaleException e) {
                String text = mask.apply(e.getMessage());
                return refusedHere(Message.of("engine.text", text), text, null);
            } catch (RuntimeException e) {
                return startFailed(e, locale);
            }
            Tally tally = new Tally(loaded.keys().size());
            try {
                return runAll(loaded, engine, runInfo, locale, tally);
            } catch (RuntimeException e) {
                // Scenarios have run: what was written so far stays, and the run counts as failed.
                LOG.error("The run stopped", e);
                Message reason = Message.of("runner.run.stopped", mask.apply(describe(e)));
                events.refused(reason, Messages.render(reason, locale), mask.stackTrace(e));
                return tally.outcome(ExitCodes.FAILED);
            }
        }

        /** A refusal for a {@link UsageException}: its text masked, in {@code locale}; exit 2. */
        private RunOutcome refusedUsage(UsageException e, Locale locale) {
            String message = mask.apply(Messages.render(e.detail(), locale));
            LOG.error("The run could not start: {}", message);
            return refusedHere(mask.message(e.detail()), message, null);
        }

        /**
         * Guard 1 in the runner's words: the user chose the profile with {@code --profile}, not with
         * the JUnit runners' {@code IDM_TEST_PROFILE}.
         */
        private static void requireNotEmbedded(Environment environment) {
            List<String> profiles = List.of(environment.getActiveProfiles());
            if (profiles.contains(RealEnvironmentGuards.EMBEDDED_PROFILE)) {
                throw new UsageException(Message.of("runner.guard.embeddedProfile", profiles.toString(),
                        RealEnvironmentGuards.EMBEDDED_PROFILE));
            }
        }

        /**
         * The SOAP settings for the guards. {@code SoapProperties} is a bean only when
         * {@code idm.test.soap.url} is set, so without it the settings are bound here, and the
         * guards still see a half-given credential.
         */
        private SoapProperties soapProperties(Environment environment) {
            return context.getBeanProvider(SoapProperties.class).getIfAvailable(() -> Binder.get(environment)
                    .bind("idm.test.soap", SoapProperties.class).orElseGet(SoapProperties::new));
        }

        /** Every database the selected test cases use must have a JDBC driver, before any of them runs. */
        private void checkDrivers(Loaded loaded) {
            ScenarioNeeds needs = ScenarioNeeds.of(loaded.runnable());
            DriverCheck.check(context.getBean(DatabaseProperties.class), needs.databases(), workspace.drivers());
        }

        /** Runs every selected test, by its test key: each valid test case, and a failed result for the rest. */
        private RunOutcome runAll(Loaded loaded, ScenarioEngine engine, RunInfo runInfo, Locale locale, Tally tally) {
            List<String> keys = loaded.keys();
            events.runStarted(runId, keys, locale);
            List<ScenarioResult> results = new ArrayList<>();
            for (String key : keys) {
                if (stopRequested.getAsBoolean()) {
                    tally.stopped = true;
                    break;
                }
                ScenarioResult result;
                String failureLine;
                TestCase testCase = loaded.cases().get(key);
                if (testCase == null) {
                    result = mask.result(loaded.failures().get(key));
                    Message detail = result.failureDetailMessage();
                    failureLine = mask.apply(detail != null ? Messages.render(detail, locale) : result.failureDetail());
                } else {
                    events.scenarioStarted(key);
                    result = mask.result(testCase.label(runOne(engine, testCase, masked(events, testCase))));
                    failureLine = result.success() ? null : mask.apply(result.failureSummary(locale));
                }
                LOG.info("{} {}", result.success() ? "passed" : "failed", result.label());
                tally.count(result);
                // Each result is masked like the events: the reports are the files people share. Written
                // before the listener hears it, so what it does then cannot keep a result out of them.
                results.add(result);
                RunRecorder.write(results, folder.resolve(RESULTS_FILE), folder.resolve(REPORT_FILE), runInfo);
                events.scenarioFinished(result, failureLine);
                if (result.stopped()) {
                    tally.stopped = true;
                    break;
                }
            }
            RunOutcome outcome = tally.outcome(tally.passed == keys.size() ? ExitCodes.OK : ExitCodes.FAILED);
            events.runFinished(outcome);
            return outcome;
        }

        /**
         * The engine's events while {@code testCase} runs, every text in them masked before
         * {@code events} hears it, and each finished step in the section it came from.
         */
        private RunListener masked(RunEvents target, TestCase testCase) {
            return new RunListener() {
                @Override
                public void stepStarted(int index, String type, String description) {
                    target.stepStarted(index, type, mask.apply(description));
                }

                @Override
                public void attempt(int index, int attempt, long elapsedMillis, String message) {
                    target.attempt(index, attempt, elapsedMillis, mask.apply(message));
                }

                @Override
                public void stepFinished(StepResult result) {
                    target.stepFinished(mask.step(testCase.label(result)));
                }

                @Override
                public void cleanupFinished(CleanupResult result) {
                    target.cleanupFinished(mask.cleanup(result));
                }
            };
        }

        /** The engine's result; an unexpected exception becomes a failed result, and the run goes on. */
        private ScenarioResult runOne(ScenarioEngine engine, TestCase testCase, RunListener listener) {
            String sourceName = testCase.sourceName();
            // as for an invalid test case: a case of a group is named after the case
            String name = testCase.name() == null ? sourceName : testCase.name();
            long start = System.nanoTime();
            try {
                return engine.run(testCase.scenario(), sourceName, listener, stopRequested);
            } catch (RuntimeException e) {
                LOG.error("Scenario {} stopped unexpectedly", testCase.label(), e);
                long millis = (System.nanoTime() - start) / 1_000_000;
                return new ScenarioResult(name, sourceName, false, millis, List.of(), List.of(),
                        mask.apply(e.toString()), null);
            }
        }

        /**
         * The selected tests by test key, in order: each valid test case runs; an invalid test case, or
         * a file that could not be read or is broken as a whole, becomes one failed result, as in the
         * JUnit runners. A failed test case of a group carries its group and name; a broken file neither.
         */
        private Loaded load(Selection selection) {
            Map<String, TestCase> cases = new LinkedHashMap<>();
            Map<String, ScenarioResult> failures = new LinkedHashMap<>();
            List<String> keys = new ArrayList<>();
            for (ScenarioFile file : selection.files()) {
                if (file.cases().isEmpty()) {
                    keys.add(file.sourceName());
                    failures.put(file.sourceName(), failed(file.sourceName(), file.sourceName(),
                            file.problems().getFirst()));
                    continue;
                }
                for (TestCase testCase : file.cases()) {
                    keys.add(testCase.key());
                    if (testCase.valid()) {
                        cases.put(testCase.key(), testCase);
                    } else {
                        String name = testCase.name() == null ? testCase.sourceName() : testCase.name();
                        ScenarioResult result = failed(name, testCase.sourceName(), testCase.problem());
                        failures.put(testCase.key(), testCase.name() == null ? result
                                : result.withTestCase(testCase.group(), testCase.name()));
                    }
                }
            }
            return new Loaded(keys, cases, failures);
        }

        private static ScenarioResult failed(String name, String sourceName, ValidationException problem) {
            Message detail = problem.detail();
            return new ScenarioResult(name, sourceName, false, 0L, List.of(), List.of(), problem.getMessage(),
                    null, detail == null ? null : detail.key(), detail == null ? null : detail.args());
        }

        /** The approvals of this machine for this workspace and profile (ADR 0008). */
        private CommandApproval commandApproval() {
            return ApprovalStore.inUserHome().forWorkspace(workspace.root(), request.profile());
        }

        private ScenarioEngine engine(FunctionEnvironment functions) {
            // Stop reaches a running command: it is ended here, or on its host (ADR 0009)
            context.getBean(CommandConnector.class).stopWhen(stopRequested);
            Map<String, StepType> registry = StepRegistry.of(
                    context.getBean(LdapDirectories.class),
                    context.getBean(MultiDatabaseConnector.class),
                    context.getBeanProvider(RoleServiceConnector.class).getIfAvailable(),
                    context.getBeanProvider(ResourceServiceConnector.class).getIfAvailable(),
                    context.getBean(IdmRestConnector.class),
                    context.getBean(RestProperties.class),
                    context.getBean(RestAuthenticator.class),
                    context.getBean(DelimitedFileConnector.class),
                    context.getBean(CommandConnector.class),
                    commandApproval(), functions);
            // A login target's token and login password are secrets by value (ITF-78)
            EngineSettings.maskLogins(context.getBean(RestAuthenticator.class), context.getBean(RestProperties.class),
                    mask.live());
            Environment environment = context.getEnvironment();
            return EngineFactory.engine(registry, context.getBean(TestDataGenerator.class),
                    context.getBean(TestExecutor.class), context.getBean(TestExecutorProperties.class), mask.live(),
                    EngineSettings.passwordPolicies(environment), EngineSettings.encryptionKeys(environment), functions);
        }

        /** The report header, its filter being the request's patterns rather than the JUnit runners' property. */
        private RunInfo runInfo(Environment environment, Loaded loaded) {
            RunInfo base = RunInfos.of("runner.name.workspace", environment, loaded.runnable());
            String filter = request.scenarios().isEmpty() ? null : String.join(", ", request.scenarios());
            return new RunInfo(base.runner(), base.startedAt(), base.profiles(), filter, base.endpoints(),
                    base.locale());
        }

        /** The counts so far; see {@link RunOutcome} for the rule. */
        private final class Tally {

            private final int total;
            private int passed;
            private int findings;
            private int setupProblems;
            private int stoppedScenarios;
            private boolean stopped;

            Tally(int total) {
                this.total = total;
            }

            void count(ScenarioResult result) {
                if (result.stoppedOnly()) {
                    stoppedScenarios++;
                } else if (result.success()) {
                    passed++;
                } else if (result.failureKind() == FailureKind.FINDING) {
                    findings++;
                } else {
                    setupProblems++;
                }
            }

            RunOutcome outcome(int exitCode) {
                return new RunOutcome(runId, folder, total, passed, findings, setupProblems, stoppedScenarios,
                        stopped, exitCode);
            }
        }
    }

    /**
     * Hands every event on to a listener and drops what it throws (logging the exception's class
     * only: its message could quote a value); the engine does the same for the step events.
     */
    private static final class Guarded implements RunEvents {

        private final RunEvents target;

        Guarded(RunEvents target) {
            this.target = target;
        }

        private void safely(String event, Runnable call) {
            try {
                call.run();
            } catch (RuntimeException e) {
                LOG.warn("Run listener {} threw {} at {}; ignored", target.getClass().getName(),
                        e.getClass().getName(), event);
            }
        }

        @Override
        public void runFolder(String runId) {
            safely("runFolder", () -> target.runFolder(runId));
        }

        @Override
        public void runStarted(String runId, List<String> scenarios, Locale locale) {
            safely("runStarted", () -> target.runStarted(runId, scenarios, locale));
        }

        @Override
        public void scenarioStarted(String name) {
            safely("scenarioStarted", () -> target.scenarioStarted(name));
        }

        @Override
        public void stepStarted(int index, String type, String description) {
            safely("stepStarted", () -> target.stepStarted(index, type, description));
        }

        @Override
        public void attempt(int index, int attempt, long elapsedMillis, String message) {
            safely("attempt", () -> target.attempt(index, attempt, elapsedMillis, message));
        }

        @Override
        public void stepFinished(StepResult result) {
            safely("stepFinished", () -> target.stepFinished(result));
        }

        @Override
        public void cleanupFinished(CleanupResult result) {
            safely("cleanupFinished", () -> target.cleanupFinished(result));
        }

        @Override
        public void scenarioFinished(ScenarioResult result, String failureLine) {
            safely("scenarioFinished", () -> target.scenarioFinished(result, failureLine));
        }

        @Override
        public void runFinished(RunOutcome outcome) {
            safely("runFinished", () -> target.runFinished(outcome));
        }

        @Override
        public void refused(Message reason, String text, String stackTrace) {
            safely("refused", () -> target.refused(reason, text, stackTrace));
        }

        @Override
        public void warning(Message warning, String text) {
            safely("warning", () -> target.warning(warning, text));
        }
    }

    /**
     * The selected tests: their keys in run order, the valid test cases by key, and a failed result
     * for each of the other keys.
     */
    private record Loaded(List<String> keys, Map<String, TestCase> cases, Map<String, ScenarioResult> failures) {

        /** The scenarios of the valid test cases, for the guards, the driver check and the report header. */
        List<Scenario> runnable() {
            return cases.values().stream().map(TestCase::scenario).toList();
        }
    }

    /** The secret values the last run met (generated passwords and the like); for tests. */
    SecretValues lastSecretValues() {
        return lastSecretValues;
    }
}
