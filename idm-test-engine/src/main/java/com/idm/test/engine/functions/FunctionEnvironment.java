package com.idm.test.engine.functions;

import com.idm.test.engine.spi.FunctionApproval;

import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * What a trusted function call runs with: the library, the Java classes it may name, the run's JAR class
 * loader, its {@code settings}, its default timeout, and whether the library is approved.
 *
 * @param library     the function library
 * @param javaClasses the allow-list ({@code idm.test.functions.java-classes})
 * @param jars        the class loader over {@code functions/lib/*.jar}, whose parent is the platform loader;
 *                    null when there are none. The runner owns and closes it.
 * @param settings    {@code idm.test.functions.settings}, secrets resolved
 * @param timeout     the default for a call that names none ({@code idm.test.functions.timeout})
 * @param libraryHash the hash the approval is checked against
 * @param approval    whether a library hash is approved on this machine
 * @param runLabel    names the run in the message about an abandoned call
 */
public record FunctionEnvironment(FunctionLibrary library, JavaClassList javaClasses, ClassLoader jars,
                                  Map<String, String> settings, Duration timeout, String libraryHash,
                                  FunctionApproval approval, String runLabel) {

    /** Used when the settings name no timeout. */
    public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(60);

    public FunctionEnvironment {
        Objects.requireNonNull(library, "library");
        Objects.requireNonNull(javaClasses, "javaClasses");
        Objects.requireNonNull(timeout, "timeout");
        Objects.requireNonNull(approval, "approval");
        settings = settings == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(settings));
    }

    /** An environment that approves nothing and has no JARs and no settings: only pure evaluation uses it. */
    public static FunctionEnvironment pureOnly(FunctionLibrary library) {
        return new FunctionEnvironment(library, JavaClassList.of(JavaClassList.DEFAULT_PATTERNS), null, Map.of(),
                DEFAULT_TIMEOUT, "", FunctionApproval.NONE, "");
    }

    /** Whether the library, as hashed, is approved on this machine. */
    public boolean approved() {
        return approval.approved(libraryHash);
    }

    /** Names the settings but never their values, which may be resolved secrets. */
    @Override
    public String toString() {
        return "FunctionEnvironment[functions=" + library.functionNames() + ", javaClasses=" + javaClasses.patterns()
                + ", jars=" + (jars != null) + ", settings=" + settings.keySet() + ", timeout=" + timeout
                + ", libraryHash=" + libraryHash + ", runLabel=" + runLabel + "]";
    }
}
