package com.idm.test.wiring;

import com.idm.test.core.config.TestExecutorProperties;
import com.idm.test.core.engine.TestExecutor;
import com.idm.test.engine.expr.ExpressionEvaluator;
import com.idm.test.engine.functions.FunctionEnvironment;
import com.idm.test.engine.functions.FunctionLibrary;
import com.idm.test.engine.FixtureFactory;
import com.idm.test.engine.ScenarioEngine;
import com.idm.test.engine.expr.EncryptionKeys;
import com.idm.test.engine.result.SecretValues;
import com.idm.test.utils.data.PasswordRules;
import com.idm.test.engine.ScenarioValidator;
import com.idm.test.engine.spi.StepType;
import com.idm.test.utils.data.TestDataGenerator;

import java.util.Map;

/** Builds the validator and the engine the same way for every runner. */
public final class EngineFactory {

    private EngineFactory() {
    }

    public static ScenarioValidator validator(Map<String, StepType> registry) {
        return validator(registry, FunctionLibrary.empty());
    }

    /** A validator that knows the user's function names: they are valid in expressions and may not be rebound (ITF-98). */
    public static ScenarioValidator validator(Map<String, StepType> registry, FunctionLibrary library) {
        return new ScenarioValidator(registry, FixtureFactory.SUPPORTED_GENERATORS, library);
    }

    public static ScenarioEngine engine(Map<String, StepType> registry, TestDataGenerator generator,
                                        TestExecutor executor, TestExecutorProperties properties) {
        return engine(registry, generator, executor, properties, new SecretValues());
    }

    /** An engine that adds the secret values it meets to {@code secretValues}, for a runner's own mask (ITF-33). */
    public static ScenarioEngine engine(Map<String, StepType> registry, TestDataGenerator generator,
                                        TestExecutor executor, TestExecutorProperties properties,
                                        SecretValues secretValues) {
        return engine(registry, generator, executor, properties, secretValues, Map.of(), EncryptionKeys.empty());
    }

    /**
     * An engine whose fixtures can name {@code policies} and whose expressions can {@code encrypt}
     * with {@code keys}; what it encrypts and generates is added to {@code secretValues} (ITF-78).
     */
    public static ScenarioEngine engine(Map<String, StepType> registry, TestDataGenerator generator,
                                        TestExecutor executor, TestExecutorProperties properties,
                                        SecretValues secretValues, Map<String, PasswordRules> policies,
                                        EncryptionKeys keys) {
        return engine(registry, generator, executor, properties, secretValues, policies, keys,
                FunctionEnvironment.pureOnly(FunctionLibrary.empty()));
    }

    /**
     * An engine whose expressions can call the functions of {@code functions.library()}; a function that uses
     * Java runs as trusted code, only when {@code functions} says the library is approved (ITF-98).
     */
    public static ScenarioEngine engine(Map<String, StepType> registry, TestDataGenerator generator,
                                        TestExecutor executor, TestExecutorProperties properties,
                                        SecretValues secretValues, Map<String, PasswordRules> policies,
                                        EncryptionKeys keys, FunctionEnvironment functions) {
        return new ScenarioEngine(
                registry,
                new FixtureFactory(generator, policies),
                executor,
                properties.getDefaultTimeout(),
                properties.getDefaultPollInterval(),
                new ExpressionEvaluator(keys, secretValues, functions.library()),
                secretValues,
                functions);
    }
}
