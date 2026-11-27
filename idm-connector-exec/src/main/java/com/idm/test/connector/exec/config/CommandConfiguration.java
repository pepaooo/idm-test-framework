package com.idm.test.connector.exec.config;

import com.idm.test.connector.exec.client.CommandConnector;
import com.idm.test.connector.exec.client.CommandDefinition;
import com.idm.test.connector.exec.client.CommandProblem;
import com.idm.test.connector.exec.client.HostDefinition;
import com.idm.test.connector.exec.client.RegisteredCommand;
import com.idm.test.connector.exec.client.RegisteredHost;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.OriginTrackedMapPropertySource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Environment;
import org.springframework.core.env.PropertySource;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** The {@link CommandConnector} over {@code idm.test.commands} and {@code idm.test.hosts}, starting commands in the workspace. */
@Configuration
@EnableConfigurationProperties(CommandProperties.class)
public class CommandConfiguration {

    /** The workspace folder, where a command without {@code working-dir} starts; set by the runner. */
    public static final String WORKSPACE_PROPERTY = "idm.test.workspace";

    private static final String HOSTS = "idm.test.hosts";

    @Bean
    public CommandConnector commandConnector(CommandProperties properties, Environment environment) {
        Map<String, RegisteredHost> hosts = hosts(properties, environment);
        return new CommandConnector(registered(properties, environment, hosts), hosts,
                Path.of(environment.getProperty(WORKSPACE_PROPERTY, ".")).toAbsolutePath());
    }

    /**
     * Each command as it will run, with the hash of its definition as written. The text fields
     * (executable, arguments, parameters, environment, working directory, host) are read a second time
     * without resolving {@code ${…}}, so a secret counts by its name; the other fields are taken as bound.
     */
    public static Map<String, RegisteredCommand> registered(CommandProperties properties, Environment environment) {
        return registered(properties, environment, hosts(properties, environment));
    }

    private static Map<String, RegisteredCommand> registered(CommandProperties properties, Environment environment,
                                                            Map<String, RegisteredHost> hosts) {
        Map<String, CommandProperties.CommandText> written = new Binder(ConfigurationPropertySources.get(environment))
                .bind("idm.test.commands", Bindable.mapOf(String.class, CommandProperties.CommandText.class))
                .orElseGet(Map::of);
        Map<String, RegisteredCommand> registered = new LinkedHashMap<>();
        properties.getCommands().forEach((name, config) -> {
            CommandDefinition resolved = config.toDefinition();
            CommandProperties.CommandText text = written.get(name);
            CommandDefinition asWritten = text == null ? resolved : new CommandDefinition(text.getExecutable(),
                    text.getArgs(), text.getParams(), text.getEnv(), text.getWorkingDir(), resolved.timeout(),
                    resolved.maxOutput(), resolved.exitCodes(), resolved.encoding(), text.getHost());
            registered.put(name, resolved.host() == null ? RegisteredCommand.of(resolved, asWritten)
                    : RegisteredCommand.of(resolved, asWritten, hosts.get(resolved.host())));
        });
        return registered;
    }

    /** The declared hosts, binding the settings as a run does. */
    public static Map<String, RegisteredHost> hosts(Environment environment) {
        CommandProperties properties = Binder.get(environment).bind("idm.test", CommandProperties.class)
                .orElseGet(CommandProperties::new);
        return hosts(properties, environment);
    }

    /**
     * The declared hosts. Each is bound twice more without resolving {@code ${…}}: over every property
     * source, and over the settings files only. A field that differs came from outside the files (an
     * environment variable, {@code secrets.env}, a command-line option) and the host is refused, so what was
     * approved is what connects (ADR 0009); so is a {@code ${…}} in a field that must be literal.
     */
    public static Map<String, RegisteredHost> hosts(CommandProperties properties, Environment environment) {
        if (properties.getHosts().isEmpty()) {
            return Map.of();
        }
        Map<String, CommandProperties.HostText> all = new Binder(ConfigurationPropertySources.get(environment))
                .bind(HOSTS, Bindable.mapOf(String.class, CommandProperties.HostText.class)).orElseGet(Map::of);
        Map<String, CommandProperties.HostText> files = new Binder(ConfigurationPropertySources.from(files(environment)))
                .bind(HOSTS, Bindable.mapOf(String.class, CommandProperties.HostText.class)).orElseGet(Map::of);
        Map<String, RegisteredHost> hosts = new LinkedHashMap<>();
        properties.getHosts().forEach((name, config) -> {
            CommandProperties.HostText text = all.getOrDefault(name, new CommandProperties.HostText());
            CommandProperties.HostText inFiles = files.getOrDefault(name, new CommandProperties.HostText());
            HostDefinition resolved = config.toDefinition();
            HostDefinition asWritten = new HostDefinition(resolved.address(), resolved.port(), resolved.user(),
                    resolved.hostKey(), text.getPassword(), text.getPrivateKeyFile(), text.getPrivateKeyPassphrase(),
                    resolved.connectTimeout());
            hosts.put(name, RegisteredHost.of(name, resolved, asWritten, bindingProblem(name, text, inFiles)));
        });
        return hosts;
    }

    private static Optional<CommandProblem> bindingProblem(String name, CommandProperties.HostText all,
                                                           CommandProperties.HostText inFiles) {
        Map<String, String> fromFiles = inFiles.allFields();
        for (Map.Entry<String, String> field : all.allFields().entrySet()) {
            if (!Objects.equals(field.getValue(), fromFiles.get(field.getKey()))) {
                return Optional.of(CommandProblem.of(CommandProblem.Kind.BAD_HOST, name, field.getKey()
                        + " is set outside the settings files (for example by the variable " + variable(name, field.getKey())
                        + " or in secrets.env); write it in the profile's settings, so its approval covers it"));
            }
        }
        for (Map.Entry<String, String> field : inFiles.literalFields().entrySet()) {
            if (field.getValue() != null && field.getValue().contains("${")) {
                return Optional.of(CommandProblem.of(CommandProblem.Kind.BAD_HOST, name, field.getKey()
                        + " must be written literally, not as ${...}: its approval covers the settings as written"));
            }
        }
        return Optional.empty();
    }

    /** The environment variable that sets a host field, in the all-underscores form Spring binds (ITF-28). */
    static String variable(String host, String field) {
        return ("IDM_TEST_HOSTS_" + host + "_" + field).toUpperCase(Locale.ROOT).replace('-', '_').replace('.', '_');
    }

    /** The settings files: the profile's YAML and application.yml, as Spring's config data loads them. */
    private static List<PropertySource<?>> files(Environment environment) {
        List<PropertySource<?>> files = new ArrayList<>();
        if (environment instanceof ConfigurableEnvironment configurable) {
            configurable.getPropertySources().stream()
                    .filter(OriginTrackedMapPropertySource.class::isInstance)
                    .forEach(files::add);
        }
        return files;
    }
}
