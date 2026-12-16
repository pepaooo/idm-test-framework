package com.idm.test.wiring;

import com.idm.test.engine.model.Scenario;
import com.idm.test.engine.model.StepSpec;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * What the selected scenarios use: LDAP directories (by name; {@link #DEFAULT_DIRECTORY} for a
 * step that names none), named databases, the Role and Resource services, REST targets, and the
 * named folders the file steps read ({@code file.verify}) and write ({@code file.write},
 * {@code file.delete}), and the registered commands the exec steps run. The real-environment guards check, and the run contacts, only these. Read
 * from every scenario's steps and cleanup. A name containing {@code ${} is only known at run
 * time and is skipped; a null name is skipped; anything else is converted with
 * {@code String.valueOf}, as the steps themselves do. Also which directories a step sends a
 * password to or checks a login on ({@code password:}, {@code login:}), and which a step uses
 * Active Directory's parameters on ({@code password:}, {@code enabled:}) (ITF-33). {@code functionCalls} is
 * whether any step is a {@code function.call}, which runs user code from the function library (ITF-98).
 */
public record ScenarioNeeds(Set<String> directories, Set<String> databases, boolean roles, boolean resources,
                     Set<String> restTargets, Set<String> readFolders, Set<String> writeFolders,
                     Set<String> commands, Set<String> passwordDirectories, Set<String> adOnlyDirectories,
                     Set<String> passwordPolicies, Set<String> encryptionKeys, boolean functionCalls) {

    /** Stands for "the default directory" in {@link #directories()}: an ldap.* step that names none. */
    public static final String DEFAULT_DIRECTORY = "<default>";

    public static final String LDAP = "ldap";
    public static final String DB = "db";
    public static final String REST = "rest";
    public static final String FILE = "file";
    public static final String EXEC = "exec";
    private static final String ROLES = "roles";
    private static final String RESOURCES = "resources";
    /** The parameter that names the connection a step of each named kind uses. */
    private static final Map<String, String> NAME_KEYS =
            Map.of(LDAP, "directory", DB, "database", REST, "target", FILE, "folder", EXEC, "command");
    /** The one file step that reads; every other file step writes. */
    private static final String FILE_VERIFY = "file.verify";
    private static final String FUNCTION_CALL = "function.call";

    public ScenarioNeeds {
        directories = Collections.unmodifiableSortedSet(new TreeSet<>(directories));
        databases = Collections.unmodifiableSortedSet(new TreeSet<>(databases));
        restTargets = Collections.unmodifiableSortedSet(new TreeSet<>(restTargets));
        readFolders = Collections.unmodifiableSortedSet(new TreeSet<>(readFolders == null ? Set.of() : readFolders));
        writeFolders = Collections.unmodifiableSortedSet(new TreeSet<>(writeFolders == null ? Set.of() : writeFolders));
        commands = Collections.unmodifiableSortedSet(new TreeSet<>(commands == null ? Set.of() : commands));
        passwordDirectories = Collections.unmodifiableSortedSet(
                new TreeSet<>(passwordDirectories == null ? Set.of() : passwordDirectories));
        adOnlyDirectories = Collections.unmodifiableSortedSet(
                new TreeSet<>(adOnlyDirectories == null ? Set.of() : adOnlyDirectories));
        passwordPolicies = Collections.unmodifiableSortedSet(
                new TreeSet<>(passwordPolicies == null ? Set.of() : passwordPolicies));
        encryptionKeys = Collections.unmodifiableSortedSet(
                new TreeSet<>(encryptionKeys == null ? Set.of() : encryptionKeys));
    }

    /** Needs that call no user function (ITF-98). */
    public ScenarioNeeds(Set<String> directories, Set<String> databases, boolean roles, boolean resources,
                         Set<String> restTargets, Set<String> readFolders, Set<String> writeFolders,
                         Set<String> commands, Set<String> passwordDirectories, Set<String> adOnlyDirectories,
                         Set<String> passwordPolicies, Set<String> encryptionKeys) {
        this(directories, databases, roles, resources, restTargets, readFolders, writeFolders, commands,
                passwordDirectories, adOnlyDirectories, passwordPolicies, encryptionKeys, false);
    }

    /** Needs with no named password policies or encryption keys (ITF-78). */
    public ScenarioNeeds(Set<String> directories, Set<String> databases, boolean roles, boolean resources,
                         Set<String> restTargets, Set<String> readFolders, Set<String> writeFolders,
                         Set<String> commands, Set<String> passwordDirectories, Set<String> adOnlyDirectories) {
        this(directories, databases, roles, resources, restTargets, readFolders, writeFolders, commands,
                passwordDirectories, adOnlyDirectories, Set.of(), Set.of());
    }

    /** Needs with no Active Directory parameters (ITF-33). */
    public ScenarioNeeds(Set<String> directories, Set<String> databases, boolean roles, boolean resources,
                         Set<String> restTargets, Set<String> readFolders, Set<String> writeFolders,
                         Set<String> commands) {
        this(directories, databases, roles, resources, restTargets, readFolders, writeFolders, commands,
                Set.of(), Set.of());
    }

    /** Needs without commands. */
    public ScenarioNeeds(Set<String> directories, Set<String> databases, boolean roles, boolean resources,
                         Set<String> restTargets, Set<String> readFolders, Set<String> writeFolders) {
        this(directories, databases, roles, resources, restTargets, readFolders, writeFolders, Set.of());
    }

    /** Needs without folders. */
    public ScenarioNeeds(Set<String> directories, Set<String> databases, boolean roles, boolean resources,
                         Set<String> restTargets) {
        this(directories, databases, roles, resources, restTargets, Set.of(), Set.of(), Set.of());
    }

    public static ScenarioNeeds of(List<Scenario> scenarios) {
        Set<String> directories = new TreeSet<>();
        boolean roles = false;
        boolean resources = false;
        Set<String> databases = new TreeSet<>();
        Set<String> targets = new TreeSet<>();
        Set<String> readFolders = new TreeSet<>();
        Set<String> writeFolders = new TreeSet<>();
        Set<String> commands = new TreeSet<>();
        Set<String> passwordDirectories = new TreeSet<>();
        Set<String> adOnlyDirectories = new TreeSet<>();
        boolean functionCalls = false;
        for (StepSpec step : entries(scenarios)) {
            if (FUNCTION_CALL.equals(step.type())) {
                functionCalls = true;
            }
            String kind = kind(step.type());
            if (kind == null) {
                continue;
            }
            Object name = NAME_KEYS.containsKey(kind) ? step.params().get(NAME_KEYS.get(kind)) : null;
            switch (kind) {
                case LDAP -> {
                    Set<String> named = new TreeSet<>();
                    if (name == null) {
                        named.add(DEFAULT_DIRECTORY);
                    } else {
                        addLiteral(named, name);
                    }
                    directories.addAll(named);
                    // ITF-33: which directories receive passwords, and which need type: active-directory.
                    Map<String, Object> params = step.params();
                    if (params.containsKey("password") || params.containsKey("login")) {
                        passwordDirectories.addAll(named);
                    }
                    if (params.containsKey("password") || params.containsKey("enabled")) {
                        adOnlyDirectories.addAll(named);
                    }
                }
                case DB -> addLiteral(databases, name);
                case REST -> addLiteral(targets, name);
                case FILE -> addLiteral(FILE_VERIFY.equals(step.type()) ? readFolders : writeFolders, name);
                case EXEC -> addLiteral(commands, name);
                case ROLES -> roles = true;
                default -> resources = true;
            }
        }
        Set<String> policies = new TreeSet<>();
        Set<String> keys = new TreeSet<>();
        for (Scenario scenario : scenarios) {
            scenario.fixtures().values().forEach(fixture -> {
                if (fixture.password() != null && fixture.password().get("policy") != null) {
                    policies.add(String.valueOf(fixture.password().get("policy")));
                }
            });
        }
        for (StepSpec step : entries(scenarios)) {
            collectEncryptionKeys(step.params(), keys);
        }
        return new ScenarioNeeds(directories, databases, roles, resources, targets, readFolders, writeFolders,
                commands, passwordDirectories, adOnlyDirectories, policies, keys, functionCalls);
    }

    /** {@code encrypt('name'} or {@code encrypt("name"} with a literal name, in any expression (ITF-78). */
    private static final java.util.regex.Pattern ENCRYPT =
            java.util.regex.Pattern.compile("\\bencrypt\\s*\\(\\s*(['\"])([^'\"]*)\\1");

    private static void collectEncryptionKeys(Object value, Set<String> keys) {
        if (value instanceof Map<?, ?> map) {
            map.values().forEach(inner -> collectEncryptionKeys(inner, keys));
        } else if (value instanceof java.util.Collection<?> list) {
            list.forEach(inner -> collectEncryptionKeys(inner, keys));
        } else if (value instanceof String text && text.contains("js:{")) {
            java.util.regex.Matcher matcher = ENCRYPT.matcher(text);
            while (matcher.find()) {
                keys.add(matcher.group(2));
            }
        }
    }

    /**
     * The kinds of connection ({@value #LDAP}, {@value #DB}, {@value #REST}, {@value #FILE},
     * {@value #EXEC}) that a step of the scenarios names only at run time: a name containing {@code ${},
     * or a db.*, rest.*, file.* or exec.* step that names none. {@link #of} skips those names, so such a step may use any connection of its kind.
     */
    public static Set<String> unresolvedKinds(List<Scenario> scenarios) {
        Set<String> kinds = new TreeSet<>();
        for (StepSpec step : entries(scenarios)) {
            String kind = kind(step.type());
            String key = kind == null ? null : NAME_KEYS.get(kind);
            if (key == null) {
                continue;
            }
            Object name = step.params().get(key);
            if (name == null ? !LDAP.equals(kind) : String.valueOf(name).contains("${")) {
                kinds.add(kind);
            }
        }
        return kinds;
    }

    private static List<StepSpec> entries(List<Scenario> scenarios) {
        List<StepSpec> entries = new ArrayList<>();
        for (Scenario scenario : scenarios) {
            entries.addAll(scenario.steps());
            entries.addAll(scenario.cleanup());
        }
        return entries;
    }

    /** The connection kind a step type uses, or null for a step that uses none. */
    private static String kind(String type) {
        if (type.startsWith("ldap.")) {
            return LDAP;
        } else if (type.startsWith("db.")) {
            return DB;
        } else if (type.startsWith("roles.")) {
            return ROLES;
        } else if (type.startsWith("resources.")) {
            return RESOURCES;
        } else if (type.startsWith("rest.") || type.startsWith("http.")) {
            return REST;
        } else if (type.startsWith("file.")) {
            return FILE;
        } else if (type.startsWith("exec.")) {
            return EXEC;
        }
        return null;
    }

    /** Every folder a file step uses, read or written. */
    public Set<String> folders() {
        TreeSet<String> all = new TreeSet<>(readFolders);
        all.addAll(writeFolders);
        return Collections.unmodifiableSortedSet(all);
    }

    /** Whether any ldap.* step is used. */
    public boolean ldap() {
        return !directories.isEmpty();
    }

    /** Whether any SOAP service is used, which is when guard 5 checks SOAP credentials. */
    public boolean soap() {
        return roles || resources;
    }

    private static void addLiteral(Set<String> into, Object value) {
        if (value == null) {
            return;
        }
        String text = String.valueOf(value);
        if (!text.contains("${")) {
            into.add(text);
        }
    }
}
