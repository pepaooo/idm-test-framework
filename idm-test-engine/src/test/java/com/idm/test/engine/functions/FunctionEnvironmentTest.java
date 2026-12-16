package com.idm.test.engine.functions;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("FunctionEnvironment")
class FunctionEnvironmentTest {

    @Test
    @DisplayName("toString names the settings but never shows their values")
    void toStringHidesSettingValues() {
        FunctionEnvironment environment = new FunctionEnvironment(FunctionLibrary.empty(),
                JavaClassList.of(JavaClassList.DEFAULT_PATTERNS), null, Map.of("idgenPassword", "s3cret-value"),
                FunctionEnvironment.DEFAULT_TIMEOUT, "test-library", hash -> true, "run-1");

        assertThat(environment.toString()).contains("idgenPassword").doesNotContain("s3cret-value");
    }
}
