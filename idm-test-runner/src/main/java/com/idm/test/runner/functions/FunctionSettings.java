package com.idm.test.runner.functions;

import com.idm.test.engine.functions.FunctionEnvironment;
import com.idm.test.engine.functions.JavaClassList;
import com.idm.test.engine.result.Secrets;
import com.idm.test.engine.spi.Message;
import com.idm.test.runner.UsageException;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.core.env.Environment;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A profile's {@code idm.test.functions.*} settings.
 *
 * @param javaClasses       the allow-list ({@code java-classes}); the default when the profile sets none
 * @param timeout           the default timeout of a call ({@code timeout}); 60 s when not set
 * @param settingsAsWritten {@code settings} as written: a secret reference stays {@code ${NAME}}. This is what
 *                          the approval hash covers and what {@code idmtest functions} shows (ADR 0008's rule)
 * @param settingsResolved  {@code settings} with every reference resolved, as the functions see them
 * @param referenceValues   the resolved value of each {@code ${NAME}} the written settings reference, on its own,
 *                          so {@code Bearer ${TOKEN}} also masks TOKEN's value; never shown, never hashed
 */
public record FunctionSettings(List<String> javaClasses, Duration timeout,
                               Map<String, String> settingsAsWritten, Map<String, String> settingsResolved,
                               List<String> referenceValues) {

    private static final String PREFIX = "idm.test.functions.";

    /** A {@code ${NAME}} or {@code ${NAME:default}} reference; group 1 is NAME. */
    private static final Pattern REFERENCE = Pattern.compile("\\$\\{([^}:]+)(?::[^}]*)?}");

    public FunctionSettings {
        javaClasses = List.copyOf(javaClasses);
        settingsAsWritten = Collections.unmodifiableMap(new TreeMap<>(settingsAsWritten));
        settingsResolved = Collections.unmodifiableMap(new TreeMap<>(settingsResolved));
        referenceValues = List.copyOf(referenceValues);
    }

    /** Settings with no reference values of their own, as tests and hashes build them. */
    public FunctionSettings(List<String> javaClasses, Duration timeout,
                            Map<String, String> settingsAsWritten, Map<String, String> settingsResolved) {
        this(javaClasses, timeout, settingsAsWritten, settingsResolved, List.of());
    }

    /**
     * Binds the settings of {@code environment}. {@code settings} is bound twice: as written (without resolving
     * {@code ${…}}, as {@code CommandProperties.CommandText} is) and resolved.
     *
     * @throws UsageException for an allow-list entry that is neither a class name nor {@code package.*}
     */
    public static FunctionSettings from(Environment environment) {
        Binder resolving = Binder.get(environment);
        List<String> classes = resolving.bind(PREFIX + "java-classes", Bindable.listOf(String.class))
                .orElse(JavaClassList.DEFAULT_PATTERNS);
        try {
            JavaClassList.of(classes);
        } catch (IllegalArgumentException e) {
            throw new UsageException(Message.of("engine.text", PREFIX + "java-classes: " + e.getMessage()));
        }
        Duration timeout = resolving.bind(PREFIX + "timeout", Duration.class).orElse(FunctionEnvironment.DEFAULT_TIMEOUT);
        Bindable<Map<String, String>> map = Bindable.mapOf(String.class, String.class);
        Map<String, String> written = new Binder(ConfigurationPropertySources.get(environment))
                .bind(PREFIX + "settings", map).orElseGet(Map::of);
        Map<String, String> resolved = resolving.bind(PREFIX + "settings", map).orElseGet(Map::of);
        return new FunctionSettings(classes, timeout, new LinkedHashMap<>(written), new LinkedHashMap<>(resolved),
                referenceValues(written.values(), environment));
    }

    /** The resolved value of each reference in {@code written}, in order, once each; one that does not resolve is left out. */
    private static List<String> referenceValues(Collection<String> written, Environment environment) {
        Set<String> values = new LinkedHashSet<>();
        for (String value : written) {
            Matcher reference = REFERENCE.matcher(value);
            while (reference.find()) {
                String resolved = environment.getProperty(reference.group(1).trim());
                if (resolved != null && !resolved.contains("${")) {
                    values.add(resolved);
                }
            }
        }
        return List.copyOf(values);
    }

    /**
     * The values the run must mask, as they resolved: each setting written with a reference ({@code ${NAME}}), and
     * each whose key looks secret ({@link Secrets#isSecret}), literal or not; then each reference's own value
     * ({@link #referenceValues}). A reference that did not resolve is left out: it holds no value.
     */
    public List<String> secretValues() {
        List<String> values = new ArrayList<>(settingsAsWritten.entrySet().stream()
                .filter(entry -> entry.getValue().contains("${") || Secrets.isSecret(entry.getKey()))
                .map(entry -> settingsResolved.get(entry.getKey()))
                .filter(value -> value != null && !value.contains("${"))
                .toList());
        values.addAll(referenceValues);
        return List.copyOf(values);
    }

    /**
     * {@code settings} as {@code idmtest functions} and the workbench show them: as written, a reference by its
     * name ({@code ${NAME}}); a literal under a secret-looking key is a password written into the settings, and
     * shows as {@link Secrets#MASK}.
     */
    public Map<String, String> settingsShown() {
        Map<String, String> shown = new TreeMap<>();
        settingsAsWritten.forEach((key, value) ->
                shown.put(key, Secrets.isSecret(key) && !value.contains("${") ? Secrets.MASK : value));
        return Collections.unmodifiableMap(shown);
    }

    /** Names the settings but never their values. */
    @Override
    public String toString() {
        return "FunctionSettings[javaClasses=" + javaClasses + ", timeout=" + timeout + ", settings="
                + settingsAsWritten.keySet() + "]";
    }
}
