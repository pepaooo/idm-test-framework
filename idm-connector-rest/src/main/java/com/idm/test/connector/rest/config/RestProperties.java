package com.idm.test.connector.rest.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.HashMap;
import java.util.Map;

/**
 * Configuration properties for REST API endpoints.
 * Supports multiple REST APIs with individual settings.
 * <p>
 * Example configuration in application.yml:
 * <pre>
 * idm:
 *   test:
 *     rest:
 *       idm:
 *         base-url: https://idm.company.com:8543/IDMProv
 *         username: admin
 *         password: secret
 *         connect-timeout: 10000
 *         read-timeout: 30000
 *       sap:
 *         base-url: https://sap.company.com/api/v1
 *         connect-timeout: 15000
 *         read-timeout: 45000
 * </pre>
 */
@ConfigurationProperties(prefix = "idm.test")
public class RestProperties {

    private Map<String, RestApiConfig> rest = new HashMap<>();

    public Map<String, RestApiConfig> getRest() {
        return rest;
    }

    public void setRest(Map<String, RestApiConfig> rest) {
        this.rest = rest;
    }

    /**
     * Gets configuration for a specific REST API by name.
     *
     * @param apiName the name of the API (e.g., "idm", "sap", "workday")
     * @return the API configuration, or null if not found
     */
    public RestApiConfig getApiConfig(String apiName) {
        return rest.get(apiName);
    }

    /**
     * Configuration for a single REST API endpoint.
     */
    public static class RestApiConfig {
        private String label;

        public String getLabel() { return label; }

        public void setLabel(String label) { this.label = label; }

        private String baseUrl;
        private String username;
        private String password;
        private Integer connectTimeout = 10000; // 10 seconds
        private Integer readTimeout = 30000;    // 30 seconds
        // "Oauth", not "OAuth": Spring's dashed name for the field must be the YAML key use-oauth, or the
        // IDM_TEST_REST_<KEY>_USE_OAUTH variable a dashed target is hinted with binds nothing (ITF-28).
        private boolean useOauth = false;
        private String oauthClientName;  // Reference to spring.security.oauth2.client.registration
        private LoginConfig login;       // ITF-78: log in at an endpoint and reuse its token

        /** The login block, or null when the target doesn't log in (ITF-78). */
        public LoginConfig getLogin() {
            return login;
        }

        public void setLogin(LoginConfig login) {
            this.login = login;
        }

        /**
         * The login block when it makes this a login target: a path or a username is set. A block
         * holding only a password (left behind when the target switched to another kind) is none.
         */
        public LoginConfig activeLogin() {
            if (login == null) {
                return null;
            }
            boolean path = login.getPath() != null && !login.getPath().isBlank();
            boolean user = login.getUsername() != null && !login.getUsername().isBlank();
            return path || user ? login : null;
        }

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
        }

        public Integer getConnectTimeout() {
            return connectTimeout;
        }

        public void setConnectTimeout(Integer connectTimeout) {
            this.connectTimeout = connectTimeout;
        }

        public Integer getReadTimeout() {
            return readTimeout;
        }

        public void setReadTimeout(Integer readTimeout) {
            this.readTimeout = readTimeout;
        }

        public boolean isUseOauth() {
            return useOauth;
        }

        public void setUseOauth(boolean useOauth) {
            this.useOauth = useOauth;
        }

        public String getOauthClientName() {
            return oauthClientName;
        }

        public void setOauthClientName(String oauthClientName) {
            this.oauthClientName = oauthClientName;
        }
    }

    /**
     * How a target logs in (ITF-78): {@code POST <base-url><path>} with a JSON body of the username
     * and password, the token read from a response header or a JSON body path, and the statuses that
     * mean the token expired. {@link #toString} never shows the password.
     */
    public static class LoginConfig {
        private String path;
        private String username;
        private String password;
        private String usernameField = "username";
        private String passwordField = "password";
        private String tokenFrom = "header:Authorization";
        private String tokenPrefix = "Bearer";
        private java.util.List<Integer> reloginOn = new java.util.ArrayList<>(java.util.List.of(401));

        public String getPath() { return path; }
        public void setPath(String path) { this.path = path; }
        public String getUsername() { return username; }
        public void setUsername(String username) { this.username = username; }
        public String getPassword() { return password; }
        public void setPassword(String password) { this.password = password; }
        public String getUsernameField() { return usernameField; }
        public void setUsernameField(String usernameField) { this.usernameField = usernameField; }
        public String getPasswordField() { return passwordField; }
        public void setPasswordField(String passwordField) { this.passwordField = passwordField; }
        public String getTokenFrom() { return tokenFrom; }
        public void setTokenFrom(String tokenFrom) { this.tokenFrom = tokenFrom; }
        public String getTokenPrefix() { return tokenPrefix; }
        public void setTokenPrefix(String tokenPrefix) { this.tokenPrefix = tokenPrefix; }
        public java.util.List<Integer> getReloginOn() { return reloginOn; }
        public void setReloginOn(java.util.List<Integer> reloginOn) { this.reloginOn = reloginOn; }

        @Override
        public String toString() {
            return "LoginConfig[path=" + path + ", username=" + username + ", password=" + (password == null ? null : "***")
                    + ", tokenFrom=" + tokenFrom + ", tokenPrefix=" + tokenPrefix + ", reloginOn=" + reloginOn + "]";
        }
    }
}
