package com.idm.test.engine.steps;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import com.idm.test.connector.rest.client.IdmRestConnector;
import com.idm.test.connector.rest.client.RestAuthenticator;
import com.idm.test.connector.rest.config.RestClientConfiguration;
import com.idm.test.connector.rest.config.RestProperties;
import com.idm.test.core.model.ErrorType;
import com.idm.test.engine.spi.FailureKind;
import com.idm.test.engine.spi.StepOutcome;
import com.idm.test.engine.spi.StepType;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.assertThat;

/** The REST and HTTP steps log in again when a token that worked stops working (ITF-78). */
@DisplayName("REST/HTTP steps: login targets")
class RestLoginStepsTest {

    private static final WireMockServer WIREMOCK = new WireMockServer(WireMockConfiguration.options().dynamicPort());

    static {
        WIREMOCK.start();
    }

    private static final String LOGIN = "/auth-server/login";
    private static final IdmRestConnector CONNECTOR = new IdmRestConnector(
            RestClient.builder().requestFactory(RestClientConfiguration.requestFactory()).build());

    private static RestProperties properties(List<Integer> reloginOn) {
        RestProperties properties = new RestProperties();
        RestProperties.RestApiConfig config = new RestProperties.RestApiConfig();
        config.setBaseUrl(WIREMOCK.baseUrl());
        RestProperties.LoginConfig login = new RestProperties.LoginConfig();
        login.setPath(LOGIN);
        login.setUsername("svc");
        login.setPassword("Login-Pass-9");
        login.setReloginOn(reloginOn);
        config.setLogin(login);
        properties.getRest().put("usermgmt", config);
        return properties;
    }

    @AfterAll
    static void stopWireMock() {
        WIREMOCK.stop();
    }

    @BeforeEach
    void reset() {
        WIREMOCK.resetAll();
    }

    /** Login gives t1, then t2. */
    private static void loginGivesT1ThenT2() {
        WIREMOCK.stubFor(post(urlEqualTo(LOGIN)).inScenario("login").whenScenarioStateIs(Scenario.STARTED)
                .willReturn(aResponse().withStatus(200).withHeader("Authorization", "Bearer t1"))
                .willSetStateTo("second"));
        WIREMOCK.stubFor(post(urlEqualTo(LOGIN)).inScenario("login").whenScenarioStateIs("second")
                .willReturn(aResponse().withStatus(200).withHeader("Authorization", "Bearer t2")));
    }

    /** GET /thing with t1 answers 200 once, then {@code expired}; with t2 always 200. */
    private static void thingExpiresT1With(int expired) {
        WIREMOCK.stubFor(get(urlEqualTo("/thing")).inScenario("thing").whenScenarioStateIs(Scenario.STARTED)
                .withHeader("Authorization", equalTo("Bearer t1"))
                .willReturn(okJson("{}")).willSetStateTo("expired"));
        WIREMOCK.stubFor(get(urlEqualTo("/thing")).inScenario("thing").whenScenarioStateIs("expired")
                .withHeader("Authorization", equalTo("Bearer t1"))
                .willReturn(aResponse().withStatus(expired)));
        WIREMOCK.stubFor(get(urlEqualTo("/thing")).withHeader("Authorization", equalTo("Bearer t2"))
                .willReturn(okJson("{}")));
    }

    private static Map<String, Object> params(StepType step) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("target", "usermgmt");
        params.put("method", "GET");
        params.put("path", "/thing");
        if (step.name().equals("rest.verify")) {
            params.put("expect", Map.of("status", 200));
        }
        if (step.name().equals("http.verify")) {
            // The engine hands http.verify its check unevaluated; the real evaluator stands in for it.
            params.put("check", new com.idm.test.engine.spi.DeferredExpression() {
                public String source() {
                    return "js:{ response.status === 200 }";
                }

                public Object evaluate(Map<String, Object> bindings) {
                    return new com.idm.test.engine.expr.ExpressionEvaluator().evaluate("response.status === 200", bindings);
                }
            });
        }
        return params;
    }

    private static int logins() {
        return WIREMOCK.findAll(postRequestedFor(urlEqualTo(LOGIN))).size();
    }

    private static List<StepType> steps(RestProperties properties, RestAuthenticator authenticator) {
        return List.of(new RestRequestStep(CONNECTOR, properties, authenticator),
                new RestVerifyStep(CONNECTOR, properties, authenticator),
                new HttpRequestStep(CONNECTOR, properties, authenticator),
                new HttpVerifyStep(CONNECTOR, properties, authenticator));
    }

    @Test
    @DisplayName("A token that worked and then gets 403 is renewed, the request repeated, and the step says so")
    void testExpiredTokenWith403() {
        RestProperties properties = properties(List.of(401, 403));
        for (int i = 0; i < 4; i++) {
            WIREMOCK.resetAll();
            loginGivesT1ThenT2();
            thingExpiresT1With(403);
            RestAuthenticator authenticator = RestAuthenticator.withoutOAuth();
            StepType step = steps(properties, authenticator).get(i);
            assertThat(step.execute(params(step), true).success()).as(step.name()).isTrue();

            StepOutcome outcome = step.execute(params(step), true);

            assertThat(outcome.success()).as(step.name() + ": " + outcome.message()).isTrue();
            assertThat(outcome.message()).as(step.name()).contains("logged in again after a 403");
            assertThat(logins()).as(step.name()).isEqualTo(2);
            assertThat(String.valueOf(outcome.evidence())).as(step.name())
                    .doesNotContain("t1").doesNotContain("t2").contains("***");
        }
    }

    @Test
    @DisplayName("A 403 on a token that never worked is an ordinary status: no second login, however often it is polled")
    void testUnprovenForbiddenIsAStatus() {
        RestProperties properties = properties(List.of(401, 403));
        loginGivesT1ThenT2();
        WIREMOCK.stubFor(get(urlEqualTo("/thing")).willReturn(aResponse().withStatus(403)));
        RestVerifyStep verify = new RestVerifyStep(CONNECTOR, properties, RestAuthenticator.withoutOAuth());

        for (int poll = 0; poll < 3; poll++) {
            StepOutcome outcome = verify.execute(params(verify), true);
            assertThat(outcome.success()).isFalse();
            assertThat(outcome.isFinal()).isFalse();
        }

        assertThat(logins()).isEqualTo(1);
    }

    @Test
    @DisplayName("A 401 straight after login is final, and the target is refused for the rest of the run")
    void testUnproven401IsFinalAndRefusesTarget() {
        RestProperties properties = properties(List.of(401));
        loginGivesT1ThenT2();
        WIREMOCK.stubFor(get(urlEqualTo("/thing")).willReturn(aResponse().withStatus(401)));
        RestAuthenticator authenticator = RestAuthenticator.withoutOAuth();
        RestVerifyStep verify = new RestVerifyStep(CONNECTOR, properties, authenticator);
        HttpRequestStep request = new HttpRequestStep(CONNECTOR, properties, authenticator);

        StepOutcome refused = verify.execute(params(verify), true);
        StepOutcome later = request.execute(params(request), true);

        assertThat(refused.success()).isFalse();
        assertThat(refused.isFinal()).isTrue();
        assertThat(refused.message()).contains("accepted the login but refused its token");
        assertThat(later.success()).isFalse();
        assertThat(later.isFinal()).isTrue();
        assertThat(logins()).isEqualTo(1);
        assertThat(WIREMOCK.findAll(getRequestedFor(urlEqualTo("/thing")))).hasSize(1);
    }

    @Test
    @DisplayName("A step that writes its own Authorization header never logs in; a 401 is just its status")
    void testStepOwnAuthorizationSkipsLogin() {
        RestProperties properties = properties(List.of(401));
        loginGivesT1ThenT2();
        WIREMOCK.stubFor(get(urlEqualTo("/thing")).willReturn(aResponse().withStatus(401)));
        HttpRequestStep request = new HttpRequestStep(CONNECTOR, properties, RestAuthenticator.withoutOAuth());
        Map<String, Object> params = params(request);
        params.put("headers", Map.of("Authorization", "Bearer mine"));

        StepOutcome outcome = request.execute(params, true);

        assertThat(outcome.success()).isTrue();
        assertThat(outcome.message()).contains("401");
        assertThat(logins()).isZero();
    }

    @Test
    @DisplayName("Neither token appears in a step's message or capture")
    void testTokenNeverInResult() {
        RestProperties properties = properties(List.of(401, 403));
        loginGivesT1ThenT2();
        thingExpiresT1With(403);
        RestRequestStep request = new RestRequestStep(CONNECTOR, properties, RestAuthenticator.withoutOAuth());

        StepOutcome first = request.execute(params(request), true);
        StepOutcome second = request.execute(params(request), true);

        for (StepOutcome outcome : List.of(first, second)) {
            assertThat(outcome.message() + outcome.value() + outcome.evidence())
                    .doesNotContain("Bearer t1").doesNotContain("Bearer t2").doesNotContain("Login-Pass-9");
        }
        assertThat(second.kind()).isNull();
        assertThat(ErrorType.AUTHENTICATION_ERROR).isNotNull();
        assertThat(FailureKind.values()).isNotEmpty();
    }
}
