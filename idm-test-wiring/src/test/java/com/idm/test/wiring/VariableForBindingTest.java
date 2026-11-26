package com.idm.test.wiring;

import com.idm.test.connector.database.config.DatabaseProperties;
import com.idm.test.connector.ldap.config.LdapDirectoriesProperties;
import com.idm.test.connector.rest.config.RestProperties;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.security.oauth2.client.autoconfigure.OAuth2ClientProperties;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pins the Spring behaviour {@link RealEnvironmentGuards#variableFor} relies on. The variable it
 * names for a hyphenated key, set while the profile YAML still holds a placeholder, overrides
 * that key in the real properties class and adds no second entry. A Spring upgrade that changes
 * how environment variables map to properties fails here, not in a user's lab.
 */
@DisplayName("variableFor names a variable Spring binds to the hyphenated key itself")
class VariableForBindingTest {

    @Test
    @DisplayName("A hyphenated REST target")
    void testRestTarget() {
        RestProperties rest = bind("idm.test.rest.my-app.base-url", "idm.test", RestProperties.class);
        assertThat(rest.getRest()).containsOnlyKeys("my-app");
        assertThat(rest.getRest().get("my-app").getBaseUrl()).isEqualTo("real");
    }

    @Test
    @DisplayName("A hyphenated REST target's use-oauth flag")
    void testRestTargetUseOauth() {
        RestProperties rest = bind("idm.test.rest.my-app.use-oauth", "idm.test", RestProperties.class,
                "false", "true");
        assertThat(rest.getRest()).containsOnlyKeys("my-app");
        assertThat(rest.getRest().get("my-app").isUseOauth()).isTrue();
    }

    @Test
    @DisplayName("A hyphenated database")
    void testDatabase() {
        DatabaseProperties databases = bind("idm.test.databases.oracle-hr.jdbc-url", "idm.test",
                DatabaseProperties.class);
        assertThat(databases.getDatabases()).containsOnlyKeys("oracle-hr");
        assertThat(databases.getDatabases().get("oracle-hr").getJdbcUrl()).isEqualTo("real");
    }

    @Test
    @DisplayName("A hyphenated named directory")
    void testDirectory() {
        LdapDirectoriesProperties directories = bind("idm.test.directories.my-ad.url", "idm.test",
                LdapDirectoriesProperties.class);
        assertThat(directories.getDirectories()).containsOnlyKeys("my-ad");
        assertThat(directories.getDirectories().get("my-ad").getUrl()).isEqualTo("real");
    }

    @Test
    @DisplayName("A hyphenated OAuth2 registration")
    void testOAuthRegistration() {
        OAuth2ClientProperties oauth = bind("spring.security.oauth2.client.registration.my-app.client-id",
                "spring.security.oauth2.client", OAuth2ClientProperties.class);
        assertThat(oauth.getRegistration()).containsOnlyKeys("my-app");
        assertThat(oauth.getRegistration().get("my-app").getClientId()).isEqualTo("real");
    }

    /** Binds {@code type} with {@code property} as "placeholder" in YAML and its hinted variable as "real". */
    private static <T> T bind(String property, String prefix, Class<T> type) {
        return bind(property, prefix, type, "placeholder", "real");
    }

    /** Binds {@code type} with {@code property} as {@code inYaml} and its hinted variable as {@code inEnvironment}. */
    private static <T> T bind(String property, String prefix, Class<T> type, String inYaml, String inEnvironment) {
        StandardEnvironment environment = new StandardEnvironment();
        MutablePropertySources sources = environment.getPropertySources();
        sources.remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        sources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        sources.addFirst(new SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                Map.of(RealEnvironmentGuards.variableFor(property), inEnvironment)));
        sources.addLast(new MapPropertySource("yaml", Map.of(property, inYaml)));
        ConfigurationPropertySources.attach(environment);
        return Binder.get(environment).bind(prefix, type).get();
    }
}
