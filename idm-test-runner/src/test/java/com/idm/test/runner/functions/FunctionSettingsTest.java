package com.idm.test.runner.functions;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Function settings: values the run masks")
class FunctionSettingsTest {

    /** Settings bound as a run binds them: {@code authHeader} written as given, {@code secrets} resolving references. */
    private static FunctionSettings bound(String authHeader, Map<String, Object> secrets) {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("settings",
                Map.of("idm.test.functions.settings.authHeader", authHeader)));
        environment.getPropertySources().addLast(new MapPropertySource("secrets", secrets));
        return FunctionSettings.from(environment);
    }

    @Test
    @DisplayName("A reference inside a longer setting masks its own value, not only the whole text (ITF-104)")
    void testReferenceInsideLongerValueMasked() {
        FunctionSettings settings = bound("Bearer ${IDGEN_TOKEN}", Map.of("IDGEN_TOKEN", "tok-0123456789"));

        assertThat(settings.secretValues()).contains("Bearer tok-0123456789", "tok-0123456789");
    }

    @Test
    @DisplayName("A reference that does not resolve adds nothing to mask (ITF-104)")
    void testUnresolvedReferenceContributesNothing() {
        FunctionSettings settings = bound("Bearer ${MISSING_IDGEN_TOKEN}", Map.of());

        assertThat(settings.secretValues()).isEmpty();
    }

    @Test
    @DisplayName("Settings name their keys but never a referenced value (ITF-104)")
    void testToStringHidesReferenceValues() {
        FunctionSettings settings = bound("Bearer ${IDGEN_TOKEN}", Map.of("IDGEN_TOKEN", "tok-0123456789"));

        assertThat(settings.toString()).doesNotContain("tok-0123456789");
    }
}
