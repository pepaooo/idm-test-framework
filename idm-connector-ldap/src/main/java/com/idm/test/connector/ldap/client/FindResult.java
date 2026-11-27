package com.idm.test.connector.ldap.client;

import java.util.List;

/**
 * What {@link EdirectoryConnector#find} matched: no entry, one, or (at most) the first two of
 * several. DNs are relative to the directory's base, as the steps write them.
 */
public record FindResult(List<String> dns) {

    public FindResult {
        dns = List.copyOf(dns);
    }

    public boolean none() {
        return dns.isEmpty();
    }

    public boolean one() {
        return dns.size() == 1;
    }

    /** The single match's DN. */
    public String dn() {
        if (!one()) {
            throw new IllegalStateException("find matched " + dns.size() + " entries, not one");
        }
        return dns.get(0);
    }
}
