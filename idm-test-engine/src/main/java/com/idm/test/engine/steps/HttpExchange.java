package com.idm.test.engine.steps;

import com.idm.test.connector.rest.client.IdmRestConnector;
import com.idm.test.connector.rest.client.RestAuthenticator;
import com.idm.test.connector.rest.client.Timeouts;
import com.idm.test.connector.rest.config.RestProperties;
import com.idm.test.connector.rest.model.TextResponse;
import com.idm.test.core.model.OperationResult;
import com.idm.test.engine.spi.HttpEvidence;
import com.idm.test.engine.spi.Message;
import com.idm.test.engine.spi.StepOutcome;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Builds and sends the raw-text request shared by http.request and http.verify, so both apply
 * the same method list, header and body rules, target resolution and authentication. Problems
 * with the step's own parameters or configuration are final failures: waiting cannot fix them.
 */
final class HttpExchange {

    static final Set<String> METHODS = IdmRestConnector.SUPPORTED_METHODS;

    /** A request ready to send, or the failure that stops it. */
    record Prepared(String method, String url, String body, Map<String, String> headers,
                    Timeouts timeouts, StepOutcome failure, String target, RestAuthorization.Applied applied) {

        static Prepared failed(StepOutcome failure) {
            return new Prepared(null, null, null, null, null, failure, null, null);
        }

        boolean isFailure() {
            return failure != null;
        }
    }

    private HttpExchange() {
    }

    static Prepared prepare(String stepName, Map<String, Object> params, RestProperties properties,
                            RestAuthenticator authenticator) {
        String method = String.valueOf(params.get("method")).toUpperCase(Locale.ROOT);
        if (!METHODS.contains(method)) {
            return Prepared.failed(StepOutcome.finalFailure(Message.of("step.http.methodUnknown",
                    stepName, params.get("method"), new TreeSet<>(METHODS))));
        }

        Object rawHeaders = params.get("headers");
        if (rawHeaders != null && !(rawHeaders instanceof Map)) {
            return Prepared.failed(StepOutcome.finalFailure(Message.of("step.http.headersNotMap", stepName)));
        }

        Object rawBody = params.get("body");
        if (rawBody != null && !(rawBody instanceof String)) {
            return Prepared.failed(StepOutcome.finalFailure(Message.of("step.http.bodyNotString", stepName)));
        }

        String target = String.valueOf(params.get("target"));
        RestTargets.Resolution resolution = RestTargets.resolveBaseUrl(stepName, target, properties);
        if (resolution.isFailure()) {
            return Prepared.failed(StepOutcome.finalFailure(resolution.error()));
        }
        String url = resolution.baseUrl() + String.valueOf(params.get("path"));

        Map<String, String> headers = new LinkedHashMap<>();
        if (rawHeaders instanceof Map<?, ?> map) {
            map.forEach((key, value) -> headers.put(String.valueOf(key), String.valueOf(value)));
        }

        RestAuthorization.Applied applied = RestAuthorization.apply(stepName, target, properties, authenticator, headers);
        if (applied.failure() != null) {
            return Prepared.failed(applied.failure());
        }
        return new Prepared(method, url, (String) rawBody, headers, resolution.timeouts(), null, target, applied);
    }

    /** A request that went out: the connector's result and the evidence of the exchange. */
    record Sent(OperationResult<TextResponse> result, HttpEvidence evidence) {
    }

    static Sent send(IdmRestConnector connector, Prepared request) {
        long started = System.currentTimeMillis();
        OperationResult<TextResponse> result =
                connector.exchangeText(request.method(), request.url(), request.body(), request.headers(), request.timeouts());
        long millis = System.currentTimeMillis() - started;
        TextResponse response = result.isSuccess() ? result.getData().orElse(null) : null;
        HttpEvidence evidence = new HttpEvidence(request.method(), request.url(),
                HttpEvidence.headersOf(request.headers()), request.body(),
                response == null ? null : response.status(),
                response == null ? null : response.headers(),
                response == null ? null : response.body(),
                millis, response == null ? result.getMessage() : null);
        return new Sent(result, evidence);
    }

    /**
     * {@link #send}, logging in again and sending once more when a login target's token expired
     * (ITF-78); see {@link RestAuthorization#send}.
     */
    static RestAuthorization.Attempt<Sent> sendWithLogin(String stepName, IdmRestConnector connector,
                                                         RestProperties properties, RestAuthenticator authenticator,
                                                         Prepared request) {
        return RestAuthorization.send(stepName, request.target(), properties, authenticator, request.headers(),
                request.applied(), () -> send(connector, request), HttpExchange::status);
    }

    /** The HTTP status of a send, or -1 when there was no response. */
    static int status(Sent sent) {
        return sent.result().isSuccess() && sent.result().getData().isPresent()
                ? sent.result().getData().get().status() : -1;
    }

    /** The {status, headers, body} view both steps expose. */
    static Map<String, Object> capture(TextResponse response) {
        Map<String, Object> capture = new LinkedHashMap<>();
        capture.put("status", response.status());
        capture.put("headers", response.headers());
        capture.put("body", response.body());
        return capture;
    }
}
