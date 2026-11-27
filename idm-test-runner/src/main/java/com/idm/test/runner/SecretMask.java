package com.idm.test.runner;

import com.idm.test.engine.result.CleanupResult;
import com.idm.test.engine.result.ResultText;
import com.idm.test.engine.result.RunInfo;
import com.idm.test.engine.result.ScenarioResult;
import com.idm.test.engine.result.Secrets;
import com.idm.test.engine.result.StepResult;
import com.idm.test.engine.spi.Message;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertiesPropertySource;
import org.springframework.core.env.PropertySourcesPropertyResolver;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Hides secret values in text bound for the console, {@code run.log} and the reports (ITF-23): every
 * occurrence of a value becomes {@code ****}. Values shorter than {@link #MIN_LENGTH} characters
 * are left alone: replacing a one- or two-character value everywhere would garble unrelated text
 * (every {@code 1} in a message), and so short a value is no credential worth hiding.
 */
public final class SecretMask {

    static final int MIN_LENGTH = 4;
    static final String MASK = "****";

    /**
     * Variables the shell keeps that the key-name rule would call secret ({@code pwd}) but that hold
     * the current folder: masking them would hide every path in the log.
     */
    private static final Set<String> NOT_SECRET = Set.of("PWD", "OLDPWD");

    private final List<String> values;

    /** A mask for exactly these values (the workbench's, for text about a file being edited). */
    public static SecretMask ofValues(Collection<String> values) {
        return new SecretMask(values);
    }

    SecretMask(Collection<String> values) {
        // Longest first, so a value that contains another is replaced whole.
        this.values = values.stream()
                .filter(value -> value != null && value.length() >= MIN_LENGTH)
                .distinct()
                .sorted(Comparator.comparingInt(String::length).reversed())
                .toList();
    }

    /**
     * The mask for a run: each {@code secrets.env} key's value as the run's settings resolve it (an
     * environment variable or a system property of the same name wins, as in Spring) and the file's
     * own value, plus every environment variable whose name looks secret ({@link Secrets#isSecret}).
     */
    public static SecretMask of(Map<String, String> secretsEnv, Map<String, String> environment) {
        // The run's layers in Spring's order, highest first; secrets.env sits just below the environment.
        MutablePropertySources sources = new MutablePropertySources();
        sources.addLast(new PropertiesPropertySource(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME,
                System.getProperties()));
        sources.addLast(new SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                new LinkedHashMap<String, Object>(environment)));
        sources.addLast(RunnerSettings.secrets(secretsEnv));
        PropertySourcesPropertyResolver resolver = new PropertySourcesPropertyResolver(sources);
        resolver.setIgnoreUnresolvableNestedPlaceholders(true);

        List<String> values = new ArrayList<>(secretsEnv.values());
        for (String key : secretsEnv.keySet()) {
            values.add(resolver.getProperty(key));
        }
        environment.forEach((name, value) -> {
            if (Secrets.isSecret(name) && !NOT_SECRET.contains(name.toUpperCase(Locale.ROOT))) {
                values.add(value);
            }
        });
        return new SecretMask(values);
    }

    public String apply(String text) {
        if (text == null) {
            return null;
        }
        String masked = text;
        for (String value : values) {
            masked = masked.replace(value, MASK);
        }
        return masked;
    }

    /** The stack trace of {@code e}, masked. */
    public String stackTrace(Throwable e) {
        StringWriter trace = new StringWriter();
        e.printStackTrace(new PrintWriter(trace));
        return apply(trace.toString());
    }

    /** The walk over a result's texts, shared with the engine (ITF-33). */
    private ResultText text() {
        return new ResultText(this::apply);
    }

    /**
     * {@code result} with every text in it masked: failure detail and its arguments, each step's
     * and cleanup entry's message, arguments, description, resolved parameters and evidence, each
     * waiting-history message, each check's name, expected and found text, and the entries a stop skipped. Names and step types stay as they are.
     */
    public ScenarioResult result(ScenarioResult result) {
        if (values.isEmpty() || result == null) {
            return result;
        }
        return text().result(result);
    }

    /** {@code run} with its endpoint URLs masked. */
    public RunInfo runInfo(RunInfo run) {
        if (values.isEmpty() || run == null) {
            return run;
        }
        return text().runInfo(run);
    }

    /** {@code message} with its arguments masked, at any depth; null stays null. */
    public Message message(Message message) {
        return text().message(message);
    }

    /** {@code step} with every text in it masked, as in {@link #result}. */
    public StepResult step(StepResult step) {
        return text().step(step);
    }

    /** {@code entry} with every text in it masked, as in {@link #result}. */
    public CleanupResult cleanup(CleanupResult entry) {
        return text().cleanup(entry);
    }
}
