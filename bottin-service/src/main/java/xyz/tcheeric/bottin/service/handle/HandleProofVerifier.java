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
 * Checks the signed records that bind a handle to a key (Custody Phase 3, item 16, K2,
 * imani-wallet#815).
 *
 * <p>Wire format, all kind 30078, each with its own {@code d} so relays keep every event (an
 * addressable event replaces an earlier one with the same pubkey, kind and {@code d}):
 * <ul>
 *   <li><b>claim</b>: {@code d = imani:handle:<name>@<domain>}, content {@code {"nip05", "since"}},
 *       signed by the key the handle points at.</li>
 *   <li><b>handover</b>: {@code d = imani:handle-handover:<handle>:<to>}, content {@code {"to", "at"}},
 *       signed by the current key.</li>
 *   <li><b>release</b>: {@code d = imani:handle-release:<handle>:<current key>}, content
 *       {@code {"release": true}}, signed by the current key. Deletes and retires the handle.</li>
 * </ul>
 *
 * <p>There is no recovery key in v1 (design decision on imani-wallet#815): a key derived from the
 * signing key is not independent of it. A claim or handover that names one is refused, so no
 * client can come to rely on it. A lost key is handled by the operator taking the handle offline.
 *
 * <p>Every check answers a reason, or null when the proof holds. Pure: no I/O, clock passed in.
 */
public class HandleProofVerifier {

    public static final int KIND = 30078;
    public static final String CLAIM_PREFIX = "imani:handle:";
    public static final String HANDOVER_PREFIX = "imani:handle-handover:";
    public static final String RELEASE_PREFIX = "imani:handle-release:";
    /** Longest handover chain accepted in one write. */
    public static final int MAX_CHAIN = 16;

    private static final Pattern HEX64 = Pattern.compile("^[0-9a-f]{64}$");
    private static final X9ECParameters SECP256K1 = CustomNamedCurves.getByName("secp256k1");

    private final Duration maxSkew;

    public HandleProofVerifier(Duration maxSkew) {
        this.maxSkew = maxSkew;
    }

    /** The outcome of a check: the parsed events that held, or the reason they did not. */
    public record Verdict(String reason, List<SignedEvent> events) {
        public boolean ok() {
            return reason == null;
        }

        static Verdict refuse(String reason) {
            return new Verdict(reason, List.of());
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
        if (content.has("recovery")) {
            return Verdict.refuse("claim_recovery_unsupported");
        }
        return new Verdict(null, List.of(event));
    }

    /**
     * A chain of handovers from {@code fromKey} to {@code toKey}, each signed by the key that held
     * the handle at that point.
     */
    public Verdict checkHandovers(List<JsonNode> chain, String handle, String fromKey, String toKey, Instant now) {
        if (chain == null || chain.isEmpty()) {
            return Verdict.refuse("handover_missing");
        }
        if (chain.size() > MAX_CHAIN) {
            return Verdict.refuse("handover_too_long");
        }
        List<SignedEvent> events = new ArrayList<>();
        String current = fromKey;
        Set<String> seen = new HashSet<>();
        seen.add(fromKey);
        for (JsonNode node : chain) {
            SignedEvent event;
            try {
                event = SignedEvent.parse(node);
            } catch (IllegalArgumentException e) {
                return Verdict.refuse("handover_malformed");
            }
            JsonNode content = event.contentJson();
            if (content == null) {
                return Verdict.refuse("handover_malformed");
            }
            if (content.has("recovery") || content.has("cancel")) {
                return Verdict.refuse("handover_recovery_unsupported");
            }
            String to = text(content, "to");
            if (to == null || !isPoint(to)) {
                return Verdict.refuse("handover_bad_to");
            }
            String reason = commonChecks(event, HANDOVER_PREFIX + handle + ":" + to, now, false);
            if (reason != null) {
                return Verdict.refuse("handover_" + reason);
            }
            if (!event.pubkey().equals(current)) {
                return Verdict.refuse("handover_wrong_key");
            }
            if (!seen.add(to)) {
                // A chain that returns to an earlier key would let an old head be replayed.
                return Verdict.refuse("handover_loop");
            }
            events.add(event);
            current = to;
        }
        if (!current.equals(toKey)) {
            return Verdict.refuse("handover_wrong_head");
        }
        return new Verdict(null, List.copyOf(events));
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
        String reason = commonChecks(event, RELEASE_PREFIX + handle + ":" + currentKey, now, true);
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
        return new Verdict(null, List.of(event));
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
