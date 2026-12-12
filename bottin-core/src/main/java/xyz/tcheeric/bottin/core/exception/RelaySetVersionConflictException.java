package xyz.tcheeric.bottin.core.exception;

/**
 * Thrown when a relay set is saved against a version that is no longer the
 * current one: two staff members edited the set at once, and the second save
 * would silently undo the first.
 */
public class RelaySetVersionConflictException extends BottinException {

    public RelaySetVersionConflictException(long expected, long current) {
        super("RELAY_SET_VERSION_CONFLICT", false,
                "Relay set version conflict: saved against version " + expected + " but the current version is " + current,
                "Reload the relay set and apply the change again.");
    }
}
