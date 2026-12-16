package com.idm.test.engine.spi;

/**
 * Whether the workspace's function library, as it is now, is approved on this machine for the selected
 * profile. Trusted function code runs only when it is.
 */
@FunctionalInterface
public interface FunctionApproval {

    /** Approves nothing: a runner without approvals runs no trusted function code. */
    FunctionApproval NONE = hash -> false;

    /**
     * @param libraryHash the hash of the library (its files, JARs and allow-list) as it is now
     * @return whether that exact library is approved here
     */
    boolean approved(String libraryHash);
}
