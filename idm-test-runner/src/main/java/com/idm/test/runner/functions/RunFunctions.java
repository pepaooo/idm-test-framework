package com.idm.test.runner.functions;

import com.idm.test.engine.ValidationException;
import com.idm.test.engine.functions.FunctionEnvironment;
import com.idm.test.engine.functions.FunctionLibrary;
import com.idm.test.engine.functions.FunctionSource;
import com.idm.test.engine.functions.JavaClassList;
import com.idm.test.engine.result.SecretValues;
import com.idm.test.engine.spi.Message;
import com.idm.test.runner.UsageException;
import com.idm.test.runner.Workspace;
import com.idm.test.wiring.FunctionSources;
import org.springframework.core.env.Environment;

import java.util.List;

/**
 * A run's function library and what its trusted calls run with: the workspace's library, its JARs, the
 * profile's settings (each resolved reference added to the run's secret values) and the approval of this machine
 * for the library's hash. Closing it closes the JARs once no abandoned call uses them.
 */
public final class RunFunctions implements AutoCloseable {

    private final FunctionEnvironment environment;
    private final FunctionJars jars;

    private RunFunctions(FunctionEnvironment environment, FunctionJars jars) {
        this.environment = environment;
        this.jars = jars;
    }

    /**
     * The library of {@code sources}.
     *
     * @throws UsageException naming the file of a library that does not load
     */
    public static FunctionLibrary library(List<FunctionSource> sources) {
        try {
            return FunctionLibrary.load(sources);
        } catch (ValidationException e) {
            throw new UsageException(e.detail() != null ? e.detail() : Message.of("engine.text", e.getMessage()));
        }
    }

    /**
     * Loads the library of {@code workspace}, opens its JARs, binds the settings of {@code settings} (adding each
     * resolved reference to {@code secretValues}) and asks {@code approvals} about the library's hash.
     *
     * @param runLabel names the run in the message about an abandoned call
     * @throws UsageException for a library file that does not load, a file in {@code functions/lib/} that is not
     *                        a JAR, or a bad allow-list entry
     */
    public static RunFunctions open(Workspace workspace, String profile, Environment settings,
                                    SecretValues secretValues, String runLabel, FunctionApprovals approvals) {
        List<FunctionSource> sources = FunctionSources.fromDirectory(workspace.functions());
        FunctionLibrary library = library(sources);
        FunctionJars jars = FunctionJars.open(workspace.functionJars());
        try {
            FunctionSettings bound = FunctionSettings.from(settings);
            bound.secretValues().forEach(secretValues::add);
            // the JARs' hash is taken from the snapshot the loader reads: what runs is what was approved
            String hash = LibraryHash.of(sources, jars.jars(), bound);
            return new RunFunctions(new FunctionEnvironment(library, JavaClassList.of(bound.javaClasses()),
                    jars.loader(), bound.settingsResolved(), bound.timeout(), hash,
                    approvals.forWorkspace(workspace.root(), profile), runLabel), jars);
        } catch (RuntimeException | Error e) {
            jars.close();
            throw e;
        }
    }

    public FunctionEnvironment environment() {
        return environment;
    }

    public FunctionLibrary library() {
        return environment.library();
    }

    @Override
    public void close() {
        jars.close();
    }
}
