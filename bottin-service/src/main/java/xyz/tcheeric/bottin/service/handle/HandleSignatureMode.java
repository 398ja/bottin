package xyz.tcheeric.bottin.service.handle;

/**
 * {@code bottin.records.signature-mode} (item 16, imani-wallet#815).
 *
 * <ul>
 *   <li>OFF: stores valid proofs, checks nothing.</li>
 *   <li>LOG: applies every write, logs and counts the ones ENFORCE would refuse.</li>
 *   <li>ENFORCE_NEW: the migration mode. A new handle needs a valid claim, and a handle that holds
 *       a claim (new or backfilled) needs a handover to repoint and a release to delete. A
 *       grandfathered handle with no claim yet is treated as LOG.</li>
 *   <li>ENFORCE: every write needs its proof. Set after the cutoff for unclaimed handles
 *       (2027-02-14).</li>
 * </ul>
 */
public enum HandleSignatureMode {
    OFF,
    LOG,
    ENFORCE_NEW,
    ENFORCE;

    /** Whether a write whose proof did not hold is refused. */
    public boolean refuses(boolean newHandle, boolean claimed) {
        return this == ENFORCE || (this == ENFORCE_NEW && (newHandle || claimed));
    }
}
