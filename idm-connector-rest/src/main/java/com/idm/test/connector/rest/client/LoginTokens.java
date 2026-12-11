package com.idm.test.connector.rest.client;

import com.idm.test.connector.rest.config.RestProperties;
import com.idm.test.core.model.ErrorType;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * The tokens of the targets that log in at an endpoint (ITF-78), one per target, kept for the
 * authenticator's life (one run).
 * <p>
 * A token is <em>proven</em> once a request with it got a status outside {@code relogin-on}. Only
 * a proven token that then gets a {@code relogin-on} status is taken as expired and renewed; a
 * {@code 401} on a token that never worked refuses the target for the rest of the run, so a wrong
 * account never reaches a lockout threshold. A refused login (4xx) refuses the target too.
 * <p>
 * Never puts the username, the password, a token or a response body in a message.
 */
final class LoginTokens {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String HEADER = "header:";
    private static final String BODY = "body:";

    /** One target's state; guarded by itself. */
    private static final class State {
        String header;
        boolean proven;
        RestAuthenticator.Authorization refusal;
    }

    private final Map<String, State> states = new ConcurrentHashMap<>();
    private final List<Consumer<String>> listeners = new CopyOnWriteArrayList<>();

    void onToken(Consumer<String> listener) {
        listeners.add(listener);
    }

    /** The header for {@code target}, logging in when there is none. */
    RestAuthenticator.Authorization authorize(String target, RestProperties.RestApiConfig config) {
        RestAuthenticator.Authorization invalid = configProblem(target, config);
        if (invalid != null) {
            return invalid;
        }
        State state = states.computeIfAbsent(target, name -> new State());
        synchronized (state) {
            if (state.refusal != null) {
                return state.refusal;
            }
            if (state.header != null) {
                return RestAuthenticator.Authorization.of(state.header, note(target, config));
            }
            Login login = login(target, config);
            if (login.failure() != null) {
                if (login.failure().errorType() == ErrorType.AUTHENTICATION_ERROR) {
                    state.refusal = login.failure();
                }
                return login.failure();
            }
            state.header = login.header();
            state.proven = false;
            String bare = bare(login.header());
            listeners.forEach(listener -> {
                listener.accept(login.token());
                listener.accept(login.header());
                listener.accept(bare);
            });
            return RestAuthenticator.Authorization.of(state.header, note(target, config));
        }
    }

    /** See {@link RestAuthenticator#afterResponse}. */
    RestAuthenticator.AfterResponse afterResponse(String target, RestProperties.RestApiConfig config,
                                                  String headerSent, int status) {
        if (config == null || config.activeLogin() == null || headerSent == null) {
            return RestAuthenticator.AfterResponse.KEEP;
        }
        State state = states.get(target);
        if (state == null) {
            return RestAuthenticator.AfterResponse.KEEP;
        }
        boolean expiredStatus = reloginOn(config).contains(status);
        synchronized (state) {
            if (!headerSent.equals(state.header)) {
                // Another request already dropped or renewed this token: repeat with the current one.
                return expiredStatus ? RestAuthenticator.AfterResponse.RELOGIN : RestAuthenticator.AfterResponse.KEEP;
            }
            if (!expiredStatus) {
                state.proven = true;
                return RestAuthenticator.AfterResponse.KEEP;
            }
            if (state.proven) {
                state.header = null;
                return RestAuthenticator.AfterResponse.RELOGIN;
            }
            if (status == 401) {
                state.header = null;
                state.refusal = RestAuthenticator.Authorization.failed(ErrorType.AUTHENTICATION_ERROR,
                        RestProblem.Kind.LOGIN_TOKEN_REFUSED, target);
                return RestAuthenticator.AfterResponse.REFUSED;
            }
            return RestAuthenticator.AfterResponse.KEEP;
        }
    }

    private static List<Integer> reloginOn(RestProperties.RestApiConfig config) {
        List<Integer> statuses = config.getLogin().getReloginOn();
        return statuses == null || statuses.isEmpty() ? List.of(401) : statuses;
    }

    private static String note(String target, RestProperties.RestApiConfig config) {
        return "REST target '" + target + "' logs in at " + config.getLogin().getPath();
    }

    /** A configuration error, or null when the login block can be used. */
    static RestAuthenticator.Authorization configProblem(String target, RestProperties.RestApiConfig config) {
        RestProperties.LoginConfig login = config.getLogin();
        // a password without a username is no basic authentication: it doesn't conflict (a lab form may leave one)
        if (config.isUseOauth() || present(config.getUsername())) {
            return RestAuthenticator.Authorization.failed(ErrorType.CONFIGURATION_ERROR, RestProblem.Kind.LOGIN_CONFLICT, target);
        }
        String missing = !present(login.getPath()) ? "path"
                : !present(login.getUsername()) ? "username"
                : !present(login.getPassword()) ? "password" : null;
        if (missing != null) {
            return RestAuthenticator.Authorization.failed(ErrorType.CONFIGURATION_ERROR,
                    RestProblem.Kind.LOGIN_INCOMPLETE, target, missing);
        }
        String from = login.getTokenFrom() == null ? "" : login.getTokenFrom().strip();
        boolean header = from.regionMatches(true, 0, HEADER, 0, HEADER.length()) && from.length() > HEADER.length();
        boolean body = from.regionMatches(true, 0, BODY, 0, BODY.length()) && from.length() > BODY.length();
        if (!header && !body) {
            return RestAuthenticator.Authorization.failed(ErrorType.CONFIGURATION_ERROR,
                    RestProblem.Kind.LOGIN_BAD_TOKEN_FROM, target, from);
        }
        return null;
    }

    private record Login(String token, String header, RestAuthenticator.Authorization failure) {
    }

    private static Login login(String target, RestProperties.RestApiConfig config) {
        RestProperties.LoginConfig settings = config.getLogin();
        String path = settings.getPath();
        Map<String, String> body = new LinkedHashMap<>();
        body.put(settings.getUsernameField() == null ? "username" : settings.getUsernameField(), settings.getUsername());
        body.put(settings.getPasswordField() == null ? "password" : settings.getPasswordField(), settings.getPassword());
        HttpResponse<String> response;
        try {
            Duration connect = Duration.ofMillis(positive(config.getConnectTimeout(), 10_000));
            Duration read = Duration.ofMillis(positive(config.getReadTimeout(), 30_000));
            HttpRequest request = HttpRequest.newBuilder(URI.create(config.getBaseUrl() + path))
                    .timeout(read)
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body), StandardCharsets.UTF_8))
                    .build();
            try (HttpClient client = HttpClient.newBuilder().connectTimeout(connect)
                    .followRedirects(HttpClient.Redirect.NEVER).build()) {
                response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            }
        } catch (HttpTimeoutException e) {
            return failed(ErrorType.TIMEOUT, target, path, e, settings);
        } catch (IOException e) {
            return failed(ErrorType.NETWORK_ERROR, target, path, e, settings);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return failed(ErrorType.NETWORK_ERROR, target, path, e, settings);
        } catch (IllegalArgumentException e) {
            return failed(ErrorType.CONFIGURATION_ERROR, target, path, e, settings);
        }

        int status = response.statusCode();
        if (status < 200 || status > 299) {
            ErrorType type = status >= 500 ? ErrorType.SERVER_ERROR : ErrorType.AUTHENTICATION_ERROR;
            return new Login(null, null, RestAuthenticator.Authorization.failed(type, RestProblem.Kind.LOGIN_REJECTED,
                    target, path, status));
        }
        String from = settings.getTokenFrom().strip();
        String token = from.regionMatches(true, 0, HEADER, 0, HEADER.length())
                ? response.headers().firstValue(from.substring(HEADER.length())).orElse(null)
                : bodyToken(response.body(), from.substring(BODY.length()));
        if (token == null || token.isBlank()) {
            return new Login(null, null, RestAuthenticator.Authorization.failed(ErrorType.AUTHENTICATION_ERROR,
                    RestProblem.Kind.LOGIN_NO_TOKEN, target, path, from));
        }
        token = token.strip();
        return new Login(token, header(token, settings.getTokenPrefix()), null);
    }

    /** The string at {@code path} (object keys separated by dots) in a JSON body, or null. */
    private static String bodyToken(String body, String path) {
        Object node;
        try {
            node = JSON.readValue(body, Object.class);
        } catch (RuntimeException e) {
            return null;
        }
        for (String key : path.split("\\.")) {
            if (!(node instanceof Map<?, ?> map)) {
                return null;
            }
            node = map.get(key);
        }
        return node instanceof String text ? text : null;
    }

    /** The credential after the scheme of a header value ({@code Bearer abc} gives {@code abc}). */
    private static String bare(String header) {
        int space = header.indexOf(' ');
        return space < 0 ? header : header.substring(space + 1).strip();
    }

    /** The header value: the token as-is when it already starts with the prefix, in any case. */
    static String header(String token, String prefix) {
        if (prefix == null || prefix.isBlank()) {
            return token;
        }
        String start = prefix.strip() + " ";
        return token.toLowerCase(Locale.ROOT).startsWith(start.toLowerCase(Locale.ROOT)) ? token : start + token;
    }

    private static Login failed(ErrorType type, String target, String path, Exception e,
                                RestProperties.LoginConfig settings) {
        String cause = TokenFailureText.safe(e.getMessage(), settings.getPassword());
        return new Login(null, null, RestAuthenticator.Authorization.failed(type, RestProblem.Kind.LOGIN_FAILED,
                target, path, e.getClass().getSimpleName(), cause.isEmpty() ? "-" : cause));
    }

    private static long positive(Integer value, long fallback) {
        return value == null || value <= 0 ? fallback : value;
    }

    private static boolean present(String value) {
        return value != null && !value.isBlank();
    }
}
