package xyz.tcheeric.bottin.service.handle;

/**
 * {@code bottin.records.signature-mode}. OFF stores valid proofs but checks nothing. LOG applies
 * every write and logs and counts the ones ENFORCE would refuse. ENFORCE refuses them.
 */
public enum HandleSignatureMode {
    OFF,
    LOG,
    ENFORCE
}
