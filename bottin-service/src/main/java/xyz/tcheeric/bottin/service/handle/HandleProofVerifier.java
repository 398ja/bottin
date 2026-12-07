package xyz.tcheeric.bottin.service.handle;

import com.fasterxml.jackson.databind.JsonNode;
import org.bouncycastle.asn1.x9.X9ECParameters;
import org.bouncycastle.crypto.ec.CustomNamedCurves;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Checks the signed records that bind a handle to a key (Custody Phase 3, item 16, K2).
 *
 * <p>Wire format, all kind 30078:
 * <ul>
 *   <li><b>claim</b>: {@code d = imani:handle:<name>@<domain>}, content
 *       {@code {"nip05", "since", "recovery"?}}, signed by the key the handle points at.</li>
 *   <li><b>handover</b>: {@code d = imani:handle-handover:<handle>}, content
 *       {@code {"to", "at", "recovery"?}}, signed by the current key, or by the current key's
 *       recovery key (a recovery handover, which waits out {@code bottin.handover.recovery-hold}).
 *       {@code recovery} names the new key's recovery key.</li>
 *   <li><b>cancel</b>: same {@code d}, content {@code {"cancel": true, "handover": <event id>}},
 *       signed by the current key, voids a pending recovery handover.</li>
 *   <li><b>release</b>: {@code d = imani:handle-release:<handle>}, content {@code {"release": true}},
 *       signed by the current key. Deletes and retires the handle.</li>
 * </ul>
 *
 * <p>Every check answers a reason, or null when the proof holds. Pure: no I/O, clock passed in.
 */
public class HandleProofVerifier {

    public static final int KIND = 30078;
    public static final String CLAIM_PREFIX = "imani:handle:";
    public static final String HANDOVER_PREFIX = "imani:handle-handover:";
    public static final String RELEASE_PREFIX = "imani:handle-release:";

    private static final Pattern HEX64 = Pattern.compile("^[0-9a-f]{64}$");
    private static final X9ECParameters SECP256K1 = CustomNamedCurves.getByName("secp256k1");

    private final Duration maxSkew;
    private final Duration recoveryHold;

    public HandleProofVerifier(Duration maxSkew, Duration recoveryHold) {
        this.maxSkew = maxSkew;
        this.recoveryHold = recoveryHold;
    }

    /** The outcome of a check: the parsed events that held, or the reason they did not. */
    public record Verdict(String reason, List<SignedEvent> events, String recovery) {
        public boolean ok() {
            return reason == null;
        }

        static Verdict refuse(String reason) {
            return new Verdict(reason, List.of(), null);
        }
    }

    /** A claim by {@code pubkey} naming {@code handle}, dated within the skew. */
    public Verdict checkClaim(JsonNode claim, String handle, String pubkey, Instant now) {
        if (claim == null || claim.isNull()) {
            return Verdict.refuse("claim_missing");
        }
        SignedEvent event;
        try {
            event = SignedEvent.parse(claim);
        } catch (IllegalArgumentException e) {
            return Verdict.refuse("claim_malformed");
        }
        String reason = commonChecks(event, CLAIM_PREFIX + handle, now, true);
        if (reason != null) {
            return Verdict.refuse("claim_" + reason);
        }
        if (!event.pubkey().equals(pubkey)) {
            return Verdict.refuse("claim_wrong_key");
        }
        JsonNode content = event.contentJson();
        if (content == null || !handle.equals(text(content, "nip05"))) {
            return Verdict.refuse("claim_wrong_handle");
        }
        String recovery = text(content, "recovery");
        if (recovery != null && !isPoint(recovery)) {
            return Verdict.refuse("claim_bad_recovery");
        }
        return new Verdict(null, List.of(event), recovery);
    }

    /** The recovery key a stored claim names, or null. The claim was verified when stored. */
    public static String recoveryOf(SignedEvent claimOrHandover) {
        JsonNode content = claimOrHandover.contentJson();
        return content == null ? null : text(content, "recovery");
    }

    /**
     * A chain of handovers from {@code fromKey} (whose recovery key is {@code fromRecovery}) to
     * {@code toKey}. Cancels in the chain void the recovery handover they name.
     */
    public Verdict checkHandovers(List<JsonNode> chain, String handle, String fromKey, String fromRecovery,
                                  String toKey, Instant now) {
        if (chain == null || chain.isEmpty()) {
            return Verdict.refuse("handover_missing");
        }
        List<SignedEvent> events = new ArrayList<>();
        for (JsonNode node : chain) {
            SignedEvent event;
            try {
                event = SignedEvent.parse(node);
            } catch (IllegalArgumentException e) {
                return Verdict.refuse("handover_malformed");
            }
            String reason = commonChecks(event, HANDOVER_PREFIX + handle, now, false);
            if (reason != null) {
                return Verdict.refuse("handover_" + reason);
            }
            if (event.contentJson() == null) {
                return Verdict.refuse("handover_malformed");
            }
            events.add(event);
        }

        String current = fromKey;
        String recovery = fromRecovery;
        Set<String> cancelled = new HashSet<>();
        for (int i = 0; i < events.size(); i++) {
            SignedEvent event = events.get(i);
            JsonNode content = event.contentJson();
            if (content.path("cancel").asBoolean(false)) {
                if (!event.pubkey().equals(current)) {
                    return Verdict.refuse("cancel_wrong_key");
                }
                cancelled.add(text(content, "handover"));
                continue;
            }
            String to = text(content, "to");
            if (to == null || !isPoint(to)) {
                return Verdict.refuse("handover_bad_to");
            }
            String nextRecovery = text(content, "recovery");
            if (nextRecovery != null && !isPoint(nextRecovery)) {
                return Verdict.refuse("handover_bad_recovery");
            }
            if (event.pubkey().equals(current)) {
                // An ordinary handover by the key that holds the handle.
            } else if (recovery != null && event.pubkey().equals(recovery)) {
                if (Instant.ofEpochSecond(event.createdAt()).plus(recoveryHold).isAfter(now)) {
                    return Verdict.refuse("recovery_in_hold");
                }
                if (cancelled.contains(event.id()) || cancelledLater(events, i, current, event.id())) {
                    return Verdict.refuse("recovery_cancelled");
                }
            } else {
                return Verdict.refuse("handover_wrong_key");
            }
            current = to;
            recovery = nextRecovery;
        }
        if (!current.equals(toKey)) {
            return Verdict.refuse("handover_wrong_head");
        }
        return new Verdict(null, List.copyOf(events), recovery);
    }

    /** A release of {@code handle} signed by {@code currentKey}, dated within the skew. */
    public Verdict checkRelease(JsonNode release, String handle, String currentKey, Instant now) {
        if (release == null || release.isNull()) {
            return Verdict.refuse("release_missing");
        }
        SignedEvent event;
        try {
            event = SignedEvent.parse(release);
        } catch (IllegalArgumentException e) {
            return Verdict.refuse("release_malformed");
        }
        String reason = commonChecks(event, RELEASE_PREFIX + handle, now, true);
        if (reason != null) {
            return Verdict.refuse("release_" + reason);
        }
        if (!event.pubkey().equals(currentKey)) {
            return Verdict.refuse("release_wrong_key");
        }
        JsonNode content = event.contentJson();
        if (content == null || !content.path("release").asBoolean(false)) {
            return Verdict.refuse("release_malformed");
        }
        return new Verdict(null, List.of(event), null);
    }

    private boolean cancelledLater(List<SignedEvent> events, int from, String currentKey, String id) {
        for (int j = from + 1; j < events.size(); j++) {
            SignedEvent later = events.get(j);
            JsonNode content = later.contentJson();
            if (later.pubkey().equals(currentKey) && content.path("cancel").asBoolean(false)
                    && id.equals(text(content, "handover"))) {
                return true;
            }
        }
        return false;
    }

    private String commonChecks(SignedEvent event, String expectedD, Instant now, boolean fresh) {
        if (event.kind() != KIND) {
            return "wrong_kind";
        }
        if (!expectedD.equals(event.tag("d"))) {
            return "wrong_handle";
        }
        if (fresh) {
            long skew = Math.abs(now.getEpochSecond() - event.createdAt());
            if (skew > maxSkew.toSeconds()) {
                return "stale";
            }
        }
        if (!event.verify()) {
            return "bad_signature";
        }
        return null;
    }

    /** True when {@code hex} is the x-coordinate of a point on secp256k1 (BIP-340 lift_x). */
    public static boolean isPoint(String hex) {
        if (hex == null || !HEX64.matcher(hex).matches()) {
            return false;
        }
        try {
            byte[] encoded = new byte[33];
            encoded[0] = 0x02;
            System.arraycopy(HexFormat.of().parseHex(hex), 0, encoded, 1, 32);
            return SECP256K1.getCurve().decodePoint(encoded).isValid();
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isTextual() ? value.asText() : null;
    }
}
