package com.idm.test.engine.steps;

import com.idm.test.connector.rest.client.RestAuthenticator;
import com.idm.test.connector.rest.config.RestProperties;
import com.idm.test.core.model.ErrorType;
import com.idm.test.engine.spi.Message;
import com.idm.test.engine.spi.StepOutcome;

import java.util.Map;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;

/**
 * Adds a target's {@code Authorization} header to a request, shared by rest.request,
 * rest.verify and http.request so the three cannot drift apart.
 * <p>
 * The step's own header wins: if the author wrote {@code Authorization} in any letter case, the
 * target's settings are not consulted at all, so no token is fetched for a request that will not
 * use it and a scenario can send bad credentials on purpose. The added header is never a step
 * parameter, so it never reaches a message or a capture; it reaches the results and the report only as
 * masked evidence ({@code ***}).
 */
final class RestAuthorization {

    private static final String AUTHORIZATION = "Authorization";

    private RestAuthorization() {
    }

    /**
     * The result of {@link #apply}: the failure that stops the request, or the header value it added
     * (null when the step wrote its own or the target is unauthenticated).
     */
    record Applied(StepOutcome failure, String header) {
    }

    /**
     * Call only after {@link RestTargets#resolveBaseUrl} succeeded, so the target exists.
     *
     * @return a failure naming the step, final when waiting cannot change it (misconfigured or
     * rejected credentials); otherwise the header added to {@code headers}
     */
    static Applied apply(String stepName, String target, RestProperties properties,
                         RestAuthenticator authenticator, Map<String, String> headers) {
        if (headers.keySet().stream().anyMatch(AUTHORIZATION::equalsIgnoreCase)) {
            return new Applied(null, null);
        }
        RestAuthenticator.Authorization authorization = authenticator.authorize(target, properties.getRest().get(target));
        if (authorization.isFailure()) {
            return new Applied(failure(stepName, authorization), null);
        }
        if (authorization.header() != null) {
            headers.put(AUTHORIZATION, authorization.header());
        }
        return new Applied(null, authorization.header());
    }

    private static StepOutcome failure(String stepName, RestAuthenticator.Authorization authorization) {
        Message message = Message.of("step.rest.auth.failed", stepName, ConnectorProblems.of(authorization.problem()));
        ErrorType type = authorization.errorType() == null ? ErrorType.UNKNOWN_ERROR : authorization.errorType();
        return type == ErrorType.CONFIGURATION_ERROR || type == ErrorType.AUTHENTICATION_ERROR
                ? StepOutcome.finalFailure(message)
                : StepOutcome.failure(message, type);
    }

    /**
     * What {@link #send} did: the exchange the step acts on, the status that made it log in again
     * (null when it didn't), or the failure that stops the step.
     */
    record Attempt<S>(S sent, Integer reloginStatus, StepOutcome failure) {
    }

    /**
     * Sends with {@code send}, then asks the authenticator what the response means for a login
     * target's token (ITF-78): when it expired, logs in again, puts the new header in
     * {@code headers} and sends once more; when the target refused a token that never worked, fails
     * finally. Only the last exchange is returned, so evidence shows that one.
     *
     * @param applied  what {@link #apply} added for the first send
     * @param send     sends the request with the current {@code headers}
     * @param statusOf the HTTP status of a send, or -1 when there was no response
     */
    static <S> Attempt<S> send(String stepName, String target, RestProperties properties,
                               RestAuthenticator authenticator, Map<String, String> headers, Applied applied,
                               Supplier<S> send, ToIntFunction<S> statusOf) {
        S sent = send.get();
        int status = statusOf.applyAsInt(sent);
        if (applied.header() == null || status < 0) {
            return new Attempt<>(sent, null, null);
        }
        RestProperties.RestApiConfig config = properties.getRest().get(target);
        switch (authenticator.afterResponse(target, config, applied.header(), status)) {
            case KEEP -> {
                return new Attempt<>(sent, null, null);
            }
            case REFUSED -> {
                return new Attempt<>(sent, null, failure(stepName, authenticator.authorize(target, config)));
            }
            default -> {
                headers.keySet().removeIf(AUTHORIZATION::equalsIgnoreCase);
                Applied again = apply(stepName, target, properties, authenticator, headers);
                if (again.failure() != null) {
                    return new Attempt<>(sent, null, again.failure());
                }
                S repeated = send.get();
                int repeatedStatus = statusOf.applyAsInt(repeated);
                if (again.header() != null && repeatedStatus >= 0 && authenticator.afterResponse(
                        target, config, again.header(), repeatedStatus) == RestAuthenticator.AfterResponse.REFUSED) {
                    return new Attempt<>(repeated, status, failure(stepName, authenticator.authorize(target, config)));
                }
                return new Attempt<>(repeated, status, null);
            }
        }
    }

    /** {@code outcome} with its message saying the step logged in again after {@code status}. */
    static StepOutcome noteRelogin(StepOutcome outcome, Integer status) {
        if (status == null) {
            return outcome;
        }
        Object inner = outcome.detail() != null ? outcome.detail() : outcome.message();
        return outcome.withDetail(Message.of("step.rest.auth.loggedInAgain", inner, status));
    }
}
