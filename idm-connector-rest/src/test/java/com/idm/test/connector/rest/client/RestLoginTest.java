package com.idm.test.connector.rest.client;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.idm.test.connector.rest.config.RestProperties;
import com.idm.test.core.model.ErrorType;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("RestAuthenticator: logging in at an endpoint and reusing its token (ITF-78)")
class RestLoginTest {

    private static final String LOGIN = "/auth-server/login";
    private static WireMockServer wiremock;

    @BeforeAll
    static void start() {
        wiremock = new WireMockServer(WireMockConfiguration.options().dynamicPort().globalTemplating(true));
        wiremock.start();
    }

    @AfterAll
    static void stop() {
        wiremock.stop();
    }

    @BeforeEach
    void reset() {
        wiremock.resetAll();
    }

    private static RestProperties.RestApiConfig login() {
        RestProperties.RestApiConfig config = new RestProperties.RestApiConfig();
        config.setBaseUrl(wiremock.baseUrl() + "/api");
        RestProperties.LoginConfig login = new RestProperties.LoginConfig();
        login.setPath(LOGIN);
        login.setUsername("svc");
        login.setPassword("p\"w\\é");
        config.setLogin(login);
        return config;
    }

    private static void loginAnswers(String headerToken) {
        wiremock.stubFor(post(urlEqualTo("/api" + LOGIN)).willReturn(aResponse().withStatus(200)
                .withHeader("Authorization", headerToken)));
    }

    private static int logins() {
        return wiremock.findAll(postRequestedFor(urlEqualTo("/api" + LOGIN))).size();
    }

    @Test
    @DisplayName("Logs in once, sends real JSON, and reuses the token from the Authorization header")
    void testLogsInOnceAndReusesHeaderToken() {
        loginAnswers("Bearer t1");
        RestAuthenticator authenticator = RestAuthenticator.withoutOAuth();

        RestAuthenticator.Authorization first = authenticator.authorize("usermgmt", login());
        RestAuthenticator.Authorization second = authenticator.authorize("usermgmt", login());

        assertThat(first.header()).isEqualTo("Bearer t1");
        assertThat(second.header()).isEqualTo("Bearer t1");
        assertThat(logins()).isEqualTo(1);
        wiremock.verify(postRequestedFor(urlEqualTo("/api" + LOGIN))
                .withHeader("Content-Type", containing("application/json"))
                .withRequestBody(equalToJson("{\"username\":\"svc\",\"password\":\"p\\\"w\\\\é\"}")));
    }

    @Test
    @DisplayName("Reads the token from a body path, and sends it bare with an empty prefix")
    void testTokenFromBodyPath() {
        wiremock.stubFor(post(urlEqualTo("/api" + LOGIN)).willReturn(okJson("{\"data\":{\"accessToken\":\"t2\"}}")));
        RestProperties.RestApiConfig config = login();
        config.getLogin().setTokenFrom("body:data.accessToken");
        config.getLogin().setUsernameField("user");
        config.getLogin().setPasswordField("secret");

        assertThat(RestAuthenticator.withoutOAuth().authorize("usermgmt", config).header()).isEqualTo("Bearer t2");
        wiremock.verify(postRequestedFor(urlEqualTo("/api" + LOGIN))
                .withRequestBody(equalToJson("{\"user\":\"svc\",\"secret\":\"p\\\"w\\\\é\"}")));

        config.getLogin().setTokenPrefix("");
        assertThat(RestAuthenticator.withoutOAuth().authorize("usermgmt", config).header()).isEqualTo("t2");
    }

    @Test
    @DisplayName("A token that already carries the prefix, in any case, is sent as-is, stripped")
    void testPrefixNotDoubled() {
        loginAnswers("bearer t3  ");

        assertThat(RestAuthenticator.withoutOAuth().authorize("usermgmt", login()).header()).isEqualTo("bearer t3");
    }

    @Test
    @DisplayName("A login answer without the token fails without quoting the body")
    void testMissingToken() {
        wiremock.stubFor(post(urlEqualTo("/api" + LOGIN)).willReturn(okJson("{\"note\":\"body-text-xyz\"}")));

        RestAuthenticator.Authorization noHeader = RestAuthenticator.withoutOAuth().authorize("usermgmt", login());

        assertThat(noHeader.problem().kind()).isEqualTo(RestProblem.Kind.LOGIN_NO_TOKEN);
        assertThat(noHeader.errorType()).isEqualTo(ErrorType.AUTHENTICATION_ERROR);
        assertThat(noHeader.problem().english()).contains("Authorization").doesNotContain("body-text-xyz");

        wiremock.stubFor(post(urlEqualTo("/api" + LOGIN)).willReturn(okJson("{\"token\": 42}")));
        RestProperties.RestApiConfig config = login();
        config.getLogin().setTokenFrom("body:token");
        assertThat(RestAuthenticator.withoutOAuth().authorize("usermgmt", config).problem().kind())
                .isEqualTo(RestProblem.Kind.LOGIN_NO_TOKEN);
    }

    @Test
    @DisplayName("A refused login is final and refuses the target for the run, without logging in again")
    void testLoginRejected() {
        wiremock.stubFor(post(urlEqualTo("/api" + LOGIN)).willReturn(aResponse().withStatus(401)));
        RestAuthenticator authenticator = RestAuthenticator.withoutOAuth();

        RestAuthenticator.Authorization first = authenticator.authorize("usermgmt", login());
        RestAuthenticator.Authorization second = authenticator.authorize("usermgmt", login());

        assertThat(first.problem().kind()).isEqualTo(RestProblem.Kind.LOGIN_REJECTED);
        assertThat(first.errorType()).isEqualTo(ErrorType.AUTHENTICATION_ERROR);
        assertThat(first.problem().english()).contains("usermgmt").contains(LOGIN).contains("401");
        assertThat(second.problem()).isEqualTo(first.problem());
        assertThat(second.errorType()).isEqualTo(ErrorType.AUTHENTICATION_ERROR);
        assertThat(logins()).isEqualTo(1);
    }

    @Test
    @DisplayName("A server error on login may be retried: the next attempt logs in again")
    void testLoginServerError() {
        wiremock.stubFor(post(urlEqualTo("/api" + LOGIN)).willReturn(aResponse().withStatus(503)));
        RestAuthenticator authenticator = RestAuthenticator.withoutOAuth();

        assertThat(authenticator.authorize("usermgmt", login()).errorType()).isEqualTo(ErrorType.SERVER_ERROR);
        authenticator.authorize("usermgmt", login());

        assertThat(logins()).isEqualTo(2);
    }

    @Test
    @DisplayName("An unreachable login endpoint is a network error")
    void testLoginUnreachable() {
        RestProperties.RestApiConfig config = login();
        config.setBaseUrl("http://localhost:1");

        RestAuthenticator.Authorization result = RestAuthenticator.withoutOAuth().authorize("usermgmt", config);

        assertThat(result.problem().kind()).isEqualTo(RestProblem.Kind.LOGIN_FAILED);
        assertThat(result.errorType()).isEqualTo(ErrorType.NETWORK_ERROR);
    }

    @Test
    @DisplayName("A password left from basic authentication, without a username, doesn't stop a login target")
    void testLeftoverBasicPasswordIgnored() {
        loginAnswers("Bearer t5");
        RestProperties.RestApiConfig config = login();
        config.setPassword("old-basic-pass");

        RestAuthenticator.Authorization authorization = RestAuthenticator.withoutOAuth().authorize("usermgmt", config);

        assertThat(authorization.isFailure()).as(String.valueOf(authorization.problem())).isFalse();
        assertThat(authorization.header()).isEqualTo("Bearer t5");
    }

    @Test
    @DisplayName("A login block left with only its password (the target switched to basic) is no login block (ITF-78 review)")
    void testPasswordOnlyLoginBlockIgnored() {
        RestProperties.RestApiConfig config = new RestProperties.RestApiConfig();
        config.setBaseUrl(wiremock.baseUrl() + "/api");
        config.setUsername("svc");
        config.setPassword("s3cret");
        RestProperties.LoginConfig leftover = new RestProperties.LoginConfig();
        leftover.setPassword("old-login-pass");
        config.setLogin(leftover);

        RestAuthenticator.Authorization authorization = RestAuthenticator.withoutOAuth().authorize("usermgmt", config);

        assertThat(authorization.isFailure()).as(String.valueOf(authorization.problem())).isFalse();
        assertThat(authorization.header()).startsWith("Basic ");
        wiremock.verify(0, postRequestedFor(urlEqualTo("/api" + LOGIN)));
    }

    @Test
    @DisplayName("Half-given or conflicting login settings fail before anything is sent")
    void testConfigErrors() {
        RestProperties.RestApiConfig oauth = login();
        oauth.setUseOauth(true);
        RestProperties.RestApiConfig basic = login();
        basic.setUsername("u");
        RestProperties.RestApiConfig noPath = login();
        noPath.getLogin().setPath(" ");
        RestProperties.RestApiConfig noPassword = login();
        noPassword.getLogin().setPassword(null);
        RestProperties.RestApiConfig cookie = login();
        cookie.getLogin().setTokenFrom("cookie:x");
        RestAuthenticator authenticator = RestAuthenticator.withoutOAuth();

        assertThat(authenticator.authorize("a", oauth).problem().kind()).isEqualTo(RestProblem.Kind.LOGIN_CONFLICT);
        assertThat(authenticator.authorize("b", basic).problem().kind()).isEqualTo(RestProblem.Kind.LOGIN_CONFLICT);
        RestAuthenticator.Authorization path = authenticator.authorize("c", noPath);
        assertThat(path.problem().kind()).isEqualTo(RestProblem.Kind.LOGIN_INCOMPLETE);
        assertThat(path.problem().english()).contains("idm.test.rest.c.login.path");
        assertThat(authenticator.authorize("d", noPassword).problem().english()).contains("idm.test.rest.d.login.password");
        assertThat(authenticator.authorize("e", cookie).problem().kind()).isEqualTo(RestProblem.Kind.LOGIN_BAD_TOKEN_FROM);
        assertThat(authenticator.authorize("e", cookie).errorType()).isEqualTo(ErrorType.CONFIGURATION_ERROR);
        assertThat(logins()).isZero();
    }

    @Test
    @DisplayName("Only a token that worked is renewed; a 401 on one that never worked refuses the target")
    void testAfterResponse() {
        loginAnswers("Bearer t1");
        RestProperties.RestApiConfig config = login();
        config.getLogin().setReloginOn(List.of(401, 403));
        RestAuthenticator authenticator = RestAuthenticator.withoutOAuth();
        String header = authenticator.authorize("usermgmt", config).header();

        assertThat(authenticator.afterResponse("usermgmt", config, header, 403)).isEqualTo(RestAuthenticator.AfterResponse.KEEP);
        assertThat(authenticator.afterResponse("usermgmt", config, header, 200)).isEqualTo(RestAuthenticator.AfterResponse.KEEP);
        assertThat(authenticator.afterResponse("usermgmt", config, header, 403)).isEqualTo(RestAuthenticator.AfterResponse.RELOGIN);
        String renewed = authenticator.authorize("usermgmt", config).header();
        assertThat(logins()).isEqualTo(2);

        assertThat(authenticator.afterResponse("usermgmt", config, renewed, 500)).isEqualTo(RestAuthenticator.AfterResponse.KEEP);
        assertThat(authenticator.afterResponse("usermgmt", config, null, 401)).isEqualTo(RestAuthenticator.AfterResponse.KEEP);

        RestAuthenticator fresh = RestAuthenticator.withoutOAuth();
        String unproven = fresh.authorize("usermgmt", config).header();
        assertThat(fresh.afterResponse("usermgmt", config, unproven, 401)).isEqualTo(RestAuthenticator.AfterResponse.REFUSED);
        RestAuthenticator.Authorization refused = fresh.authorize("usermgmt", config);
        assertThat(refused.problem().kind()).isEqualTo(RestProblem.Kind.LOGIN_TOKEN_REFUSED);
        assertThat(refused.errorType()).isEqualTo(ErrorType.AUTHENTICATION_ERROR);
        assertThat(logins()).isEqualTo(3);
    }

    @Test
    @DisplayName("A target without a login block is never asked to log in again")
    void testAfterResponseWithoutLogin() {
        RestProperties.RestApiConfig basic = new RestProperties.RestApiConfig();
        basic.setUsername("u");
        basic.setPassword("p");

        assertThat(RestAuthenticator.withoutOAuth().afterResponse("x", basic, "Basic abc", 401))
                .isEqualTo(RestAuthenticator.AfterResponse.KEEP);
    }

    @Test
    @DisplayName("Requests expiring together share one re-login")
    void testConcurrentExpiryLogsInOnce() throws Exception {
        // A real login issues a new token each time.
        loginAnswers("Bearer {{randomValue length=12 type='ALPHANUMERIC'}}");
        RestProperties.RestApiConfig config = login();
        config.getLogin().setReloginOn(List.of(401, 403));
        RestAuthenticator authenticator = RestAuthenticator.withoutOAuth();
        String header = authenticator.authorize("usermgmt", config).header();
        authenticator.afterResponse("usermgmt", config, header, 200);

        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch go = new CountDownLatch(1);
        List<String> headers = Collections.synchronizedList(new ArrayList<>());
        for (int i = 0; i < 8; i++) {
            pool.submit(() -> {
                go.await();
                if (authenticator.afterResponse("usermgmt", config, header, 403) == RestAuthenticator.AfterResponse.RELOGIN) {
                    headers.add(authenticator.authorize("usermgmt", config).header());
                }
                return null;
            });
        }
        go.countDown();
        pool.shutdown();
        assertThat(pool.awaitTermination(30, TimeUnit.SECONDS)).isTrue();

        assertThat(headers).hasSize(8).doesNotContain(header);
        assertThat(java.util.Set.copyOf(headers)).hasSize(1);
        assertThat(logins()).isEqualTo(2);
    }

    @Test
    @DisplayName("A listener hears each new token and the header made from it")
    void testOnTokenListener() {
        loginAnswers("t9");
        List<String> heard = new ArrayList<>();
        RestAuthenticator authenticator = RestAuthenticator.withoutOAuth();
        authenticator.onToken(heard::add);

        authenticator.authorize("usermgmt", login());

        assertThat(heard).contains("t9", "Bearer t9");
    }

    @Test
    @DisplayName("A token that arrives already prefixed is heard bare too, so an echo of it can be masked")
    void testOnTokenHearsBareTokenOfPrefixedAnswer() {
        loginAnswers("Bearer t9-bare");
        List<String> heard = new ArrayList<>();
        RestAuthenticator authenticator = RestAuthenticator.withoutOAuth();
        authenticator.onToken(heard::add);

        authenticator.authorize("usermgmt", login());

        assertThat(heard).contains("t9-bare", "Bearer t9-bare");
    }

    @Test
    @DisplayName("No failure message carries the username, the password or a token")
    void testNoSecretsInMessages() {
        RestProperties.RestApiConfig config = login();
        config.getLogin().setUsername("svc-user-77");
        for (int status : new int[]{400, 401, 403, 500}) {
            wiremock.resetAll();
            wiremock.stubFor(post(urlEqualTo("/api" + LOGIN)).willReturn(aResponse().withStatus(status)
                    .withHeader("Authorization", "Bearer leaked-token").withBody("svc-user-77 p\"w\\é")));
            String text = RestAuthenticator.withoutOAuth().authorize("usermgmt", config).problem().english();
            assertThat(text).doesNotContain("svc-user-77").doesNotContain("p\"w").doesNotContain("leaked-token");
        }
        assertThat(config.getLogin().toString()).doesNotContain("p\"w");
    }
}
