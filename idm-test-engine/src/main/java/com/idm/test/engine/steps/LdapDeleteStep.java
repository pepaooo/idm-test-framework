package com.idm.test.engine.steps;

import com.idm.test.connector.ldap.client.EdirectoryConnector;
import com.idm.test.connector.ldap.client.LdapDirectories;
import com.idm.test.core.model.ErrorType;
import com.idm.test.core.model.OperationResult;
import com.idm.test.engine.spi.LdapEvidence;
import com.idm.test.engine.spi.Message;
import com.idm.test.engine.spi.StepOutcome;
import com.idm.test.engine.spi.StepType;

import java.util.Map;
import java.util.Set;

/**
 * Deletes an LDAP entry. Registers nothing, like every step; recreating a deleted entry is the
 * author's job, with an explicit {@code ldap.create}.
 */
public final class LdapDeleteStep implements StepType {

    private final LdapDirectories directories;

    public LdapDeleteStep(LdapDirectories directories) {
        this.directories = directories;
    }

    @Override
    public String name() {
        return "ldap.delete";
    }

    @Override
    public Set<String> requiredParams() {
        // ITF-33: 'dn' or 'find', exactly one, is checked in execute() before any I/O (LdapEntry).
        return Set.of();
    }

    /** Neither or both of dn/find, or nothing to do, caught at validation (spec §7). */
    @Override
    public java.util.Optional<Message> literalProblem(Map<String, Object> params) {
        java.util.Optional<Message> problem = LdapEntry.presenceProblem("ldap.delete", params);
        return problem;
    }

    @Override
    public Set<String> acceptedParams() {
        return Set.of("dn", "find", "directory");
    }

    @Override
    public StepOutcome execute(Map<String, Object> params, boolean captureRequested) {
        // captureRequested is ignored: the dn is already in hand, so there is no extra work
        // to skip when nobody asked to capture it.
        LdapTarget target = LdapTarget.of("ldap.delete", params, directories);
        if (target.isFailure()) {
            return target.failure();
        }
        EdirectoryConnector connector = target.connector();
        LdapEntry.Request request = LdapEntry.request("ldap.delete", params, target);
        if (request.isFailure()) {
            return request.failure();
        }
        LdapEntry entry = request.locate(connector);
        if (entry.isFailure()) {
            return entry.failure();
        }
        String dn = entry.dn();
        Object where = entry.where();

        // Checked explicitly because LdapTemplate.unbind succeeds silently on a DN that was
        // never there, so the connector reports success for a deletion that deleted nothing.
        // A scenario that asks to delete an entry believes it exists; if it does not, the
        // scenario's model of the world is already wrong and saying "deleted" would hide that.
        OperationResult<Boolean> exists = connector.exists(dn);
        if (!exists.isSuccess()) {
            return StepOutcome.failure(Message.of("step.ldap.delete.checkFailed", where,
                    LdapProblems.failure(exists, EdirectoryConnector::existsProblem)),
                    exists.getErrorType().orElse(ErrorType.UNKNOWN_ERROR));
        }
        if (!Boolean.TRUE.equals(exists.getData().orElse(false))) {
            return StepOutcome.failure(Message.of("step.ldap.delete.notFound", where))
                    .withEvidence(entry.evidence(LdapEvidence.absent(LdapTarget.requested(params), dn, "delete")));
        }

        LdapEvidence deleted = entry.evidence(LdapEvidence.deleted(LdapTarget.requested(params), dn));
        OperationResult<Void> result = connector.delete(dn);

        if (!result.isSuccess()) {
            return StepOutcome.failure(Message.of("step.ldap.delete.failed", where,
                    LdapProblems.failure(result, EdirectoryConnector::deleteProblem)),
                    result.getErrorType().orElse(ErrorType.UNKNOWN_ERROR))
                    .withEvidence(deleted);
        }

        return StepOutcome.success(Message.of("step.ldap.delete.deleted", where), dn).withEvidence(deleted);
    }
}
