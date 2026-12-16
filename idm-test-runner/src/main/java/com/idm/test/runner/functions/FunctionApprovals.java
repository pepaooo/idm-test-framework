package com.idm.test.runner.functions;

import com.idm.test.engine.spi.FunctionApproval;
import com.idm.test.runner.commands.ApprovalStore;

import java.nio.file.Path;
import java.time.Clock;

/**
 * The function libraries approved on this machine, in {@code <user.home>/.idmtest/function-approvals.json}: for
 * one workspace (by its real path) and one profile, the hash of the library approved ({@link LibraryHash}). The
 * same rules as the command approvals ({@link ApprovalStore}): outside every workspace, a missing or corrupt
 * file approves nothing, writes are atomic.
 */
public final class FunctionApprovals {

    /** The one entry per workspace and profile. */
    static final String ENTRY = "library";

    private static final String NOTE = "Function libraries approved on this machine (idmtest functions approve). "
            + "Each holds the hash of the library it approved; a changed library needs a new approval.";

    private final ApprovalStore store;

    public FunctionApprovals(Path file, Clock clock) {
        this.store = new ApprovalStore(file, clock, NOTE);
    }

    /** {@code <user.home>/.idmtest/function-approvals.json}, with {@code user.home} as it is now. */
    public static FunctionApprovals inUserHome() {
        return new FunctionApprovals(Path.of(System.getProperty("user.home"), ".idmtest", "function-approvals.json"),
                Clock.systemUTC());
    }

    public Path file() {
        return store.file();
    }

    /** Whether a library hash is approved for {@code root} and {@code profile}, read at each question. */
    public FunctionApproval forWorkspace(Path root, String profile) {
        return hash -> hash != null && !hash.isEmpty() && store.approved(root, profile, ENTRY, hash);
    }

    /** Approves {@code hash} as the library of {@code root} for {@code profile}, replacing an earlier approval. */
    public void approve(Path root, String profile, String hash) {
        store.approve(root, profile, ENTRY, hash);
    }

    /** Removes the approval; returns whether there was one. */
    public boolean revoke(Path root, String profile) {
        return store.revoke(root, profile, ENTRY);
    }
}
