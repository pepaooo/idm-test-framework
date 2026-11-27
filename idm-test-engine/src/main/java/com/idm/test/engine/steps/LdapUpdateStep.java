package com.idm.test.engine.steps;

import com.idm.test.connector.ldap.client.EdirectoryConnector;
import com.idm.test.connector.ldap.client.LdapDirectories;
import com.idm.test.core.model.ErrorType;
import com.idm.test.core.model.OperationResult;
import com.idm.test.engine.spi.LdapEvidence;
import com.idm.test.engine.spi.Message;
import com.idm.test.engine.spi.StepOutcome;
import com.idm.test.engine.spi.StepType;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Replaces attribute values on an existing LDAP entry. Registers nothing: to restore prior
 * values, capture them with {@code ldap.verify ... as:} and write an {@code ldap.update} in
 * the scenario's {@code cleanup:} block.
 */
public final class LdapUpdateStep implements StepType {

    private final LdapDirectories directories;

    public LdapUpdateStep(LdapDirectories directories) {
        this.directories = directories;
    }

    @Override
    public String name() {
        return "ldap.update";
    }

    @Override
    public Set<String> requiredParams() {
        // 'attributes' is required, not optional: an update with nothing to change is always
        // an authoring mistake, and silently succeeding would hide it.
        // ITF-33: 'dn' or 'find', exactly one, and something to change ('attributes', 'password'
        // or 'enabled') are checked in execute() before any I/O.
        return Set.of();
    }

    /** Neither or both of dn/find, or nothing to do, caught at validation (spec §7). */
    @Override
    public java.util.Optional<Message> literalProblem(Map<String, Object> params) {
        java.util.Optional<Message> problem = LdapEntry.presenceProblem("ldap.update", params);
        if (problem.isEmpty() && !params.containsKey("attributes") && !params.containsKey(AdAccountParams.PASSWORD)
                && !params.containsKey(AdAccountParams.ENABLED)) {
            return java.util.Optional.of(Message.of("step.ldap.update.nothingToChange", LdapEntry.written(params)));
        }
        return problem;
    }

    @Override
    public Set<String> acceptedParams() {
        return Set.of("dn", "find", "attributes", "directory", AdAccountParams.PASSWORD, AdAccountParams.ENABLED);
    }

    @Override
    @SuppressWarnings("unchecked")
    public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
        // captureRequested is ignored: the dn is already in hand, so there is no extra work
        // to skip when nobody asked to capture it.
        LdapTarget target = LdapTarget.of("ldap.update", params, directories);
        if (target.isFailure()) {
            return target.failure();
        }
        EdirectoryConnector connector = target.connector();
        LdapEntry.Request request = LdapEntry.request("ldap.update", params, target);
        if (request.isFailure()) {
            return request.failure();
        }
        Object where = request.where();
        Map<String, Object> given = (Map<String, Object>) params.get("attributes");
        Map<String, Object> attributes = given == null ? Map.of() : given;

        AdAccountParams account = AdAccountParams.read("ldap.update", params, attributes,
                connector.settings(), where, false);
        if (account.isFailure()) {
            return account.failure();
        }
        // An update with nothing to change is always an authoring mistake; silently succeeding
        // would hide it.
        if (attributes.isEmpty() && account.password() == null && account.enabled() == null) {
            return StepOutcome.finalFailure(Message.of("step.ldap.update.nothingToChange", where));
        }

        Message listProblem = LdapLists.problem("ldap.update", where, attributes, true);
        if (listProblem != null) {
            return StepOutcome.finalFailure(listProblem);
        }

        LdapEntry entry = request.locate(connector);
        if (entry.isFailure()) {
            return entry.failure();
        }
        String dn = entry.dn();
        where = entry.where();
        LdapEvidence evidence = entry.evidence(LdapEvidence.written(LdapTarget.requested(params), dn, "update",
                LdapCreateStep.withAccount(attributes, account, null)));

        List<Object> changed = new ArrayList<>(attributes.keySet());
        if (!attributes.isEmpty() || account.password() != null) {
            OperationResult<Void> result = connector.update(dn, attributes, account.password());
            if (!result.isSuccess()) {
                return StepOutcome.failure(Message.of("step.ldap.update.failed", where,
                        LdapProblems.failure(result, e -> EdirectoryConnector.updateProblem(attributes, e))),
                        result.getErrorType().orElse(ErrorType.UNKNOWN_ERROR))
                        .withEvidence(evidence);
            }
            if (account.password() != null) {
                changed.add(AdAccountParams.PASSWORD);
            }
        }
        if (account.enabled() != null) {
            OperationResult<Void> state = connector.setEnabled(dn, account.enabled());
            if (!state.isSuccess()) {
                return StepOutcome.failure(Message.of("step.ldap.update.failed", where,
                        LdapProblems.failure(state, e -> EdirectoryConnector.accountStateProblem(dn, e))),
                        state.getErrorType().orElse(ErrorType.UNKNOWN_ERROR))
                        .withEvidence(evidence);
            }
            changed.add(AdAccountParams.ENABLED);
        }

        return StepOutcome.success(Message.of("step.ldap.update.updated", where, changed), dn)
                .withEvidence(evidence);
    }
}
