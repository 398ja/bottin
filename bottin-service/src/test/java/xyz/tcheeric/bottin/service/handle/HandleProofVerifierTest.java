package xyz.tcheeric.bottin.service.handle;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Item 16 (imani-wallet#815): handover chains and releases as Bottin checks them. No recovery key in
 * v1, and every event has its own d tag.
 */
class HandleProofVerifierTest {

    private static final String HANDLE = "alice@example.com";
    private static final Instant NOW = Instant.parse("2026-12-07T12:00:00Z");
    private static final long T = NOW.getEpochSecond();

    private final HandleProofVerifier verifier = new HandleProofVerifier(Duration.ofMinutes(10));
    private final TestKeys alice = TestKeys.random();
    private final TestKeys next = TestKeys.random();
    private final TestKeys mallory = TestKeys.random();

    @Test
    void ordinaryChainOfTwoHandoversReachesTheHead() {
        TestKeys third = TestKeys.random();
        var verdict = verifier.checkHandovers(
                List.of(alice.handover(HANDLE, next.pubkey, T - 100), next.handover(HANDLE, third.pubkey, T - 50)),
                HANDLE, alice.pubkey, third.pubkey, NOW);

        assertThat(verdict.reason()).isNull();
        assertThat(verdict.events()).hasSize(2);
    }

    @Test
    void forgedMiddleLinkIsRefused() {
        TestKeys third = TestKeys.random();
        var verdict = verifier.checkHandovers(
                List.of(alice.handover(HANDLE, next.pubkey, T - 100), mallory.handover(HANDLE, third.pubkey, T - 50)),
                HANDLE, alice.pubkey, third.pubkey, NOW);

        assertThat(verdict.reason()).isEqualTo("handover_wrong_key");
    }

    @Test
    void handoverSignedByTheNewKeyIsRefused() {
        var verdict = verifier.checkHandovers(List.of(mallory.handover(HANDLE, mallory.pubkey, T)),
                HANDLE, alice.pubkey, mallory.pubkey, NOW);

        assertThat(verdict.reason()).isEqualTo("handover_wrong_key");
    }

    @Test
    void chainEndingElsewhereIsRefused() {
        var verdict = verifier.checkHandovers(List.of(alice.handover(HANDLE, next.pubkey, T)),
                HANDLE, alice.pubkey, mallory.pubkey, NOW);

        assertThat(verdict.reason()).isEqualTo("handover_wrong_head");
    }

    @Test
    void handoverForAnotherHandleIsRefused() {
        var verdict = verifier.checkHandovers(List.of(alice.handover("bob@example.com", next.pubkey, T)),
                HANDLE, alice.pubkey, next.pubkey, NOW);

        assertThat(verdict.reason()).isEqualTo("handover_wrong_handle");
    }

    @Test
    void handoverWithTheSharedDraftDTagIsRefused() {
        var verdict = verifier.checkHandovers(List.of(alice.legacySharedDHandover(HANDLE, next.pubkey, T)),
                HANDLE, alice.pubkey, next.pubkey, NOW);

        assertThat(verdict.reason()).isEqualTo("handover_wrong_handle");
    }

    @Test
    void handoverWhoseDNamesAnotherTargetIsRefused() {
        // Signed d says "to next" but content says "to mallory": the d and the target must agree.
        JsonNode event = alice.sign(HandleProofVerifier.KIND, HandleProofVerifier.HANDOVER_PREFIX + HANDLE + ":"
                + next.pubkey, "{\"to\":\"" + mallory.pubkey + "\",\"at\":" + T + "}", T);

        var verdict = verifier.checkHandovers(List.of(event), HANDLE, alice.pubkey, mallory.pubkey, NOW);

        assertThat(verdict.reason()).isEqualTo("handover_wrong_handle");
    }

    @Test
    void offCurveTargetIsRefused() {
        String offCurve = "eefdea4cdb677750a420fee807eacf21eb9898ae79b9768766e4faa04a2d4a34"; // BIP-340 vector 5
        var verdict = verifier.checkHandovers(List.of(alice.handover(HANDLE, offCurve, T)),
                HANDLE, alice.pubkey, offCurve, NOW);

        assertThat(verdict.reason()).isEqualTo("handover_bad_to");
    }

    @Test
    void tamperedHandoverSignatureIsRefused() {
        ObjectNode event = (ObjectNode) alice.handover(HANDLE, next.pubkey, T);
        String sig = event.get("sig").asText();
        event.put("sig", (sig.charAt(0) == '0' ? "1" : "0") + sig.substring(1));

        var verdict = verifier.checkHandovers(List.of(event), HANDLE, alice.pubkey, next.pubkey, NOW);

        assertThat(verdict.reason()).isEqualTo("handover_bad_signature");
    }

    @Test
    void handoverNamingARecoveryKeyIsRefused() {
        JsonNode event = alice.sign(HandleProofVerifier.KIND, HandleProofVerifier.HANDOVER_PREFIX + HANDLE + ":"
                + next.pubkey, "{\"to\":\"" + next.pubkey + "\",\"at\":" + T + ",\"recovery\":\""
                + mallory.pubkey + "\"}", T);

        var verdict = verifier.checkHandovers(List.of(event), HANDLE, alice.pubkey, next.pubkey, NOW);

        assertThat(verdict.reason()).isEqualTo("handover_recovery_unsupported");
    }

    @Test
    void chainReturningToAnEarlierKeyIsRefused() {
        // Rolling back to a rotated-away key would let whoever kept it take the handle again.
        var verdict = verifier.checkHandovers(
                List.of(alice.handover(HANDLE, next.pubkey, T - 100), next.handover(HANDLE, alice.pubkey, T - 50)),
                HANDLE, alice.pubkey, alice.pubkey, NOW);

        assertThat(verdict.reason()).isEqualTo("handover_loop");
    }

    @Test
    void overlongChainIsRefused() {
        List<JsonNode> chain = new ArrayList<>();
        TestKeys current = alice;
        for (int i = 0; i <= HandleProofVerifier.MAX_CHAIN; i++) {
            TestKeys to = TestKeys.random();
            chain.add(current.handover(HANDLE, to.pubkey, T));
            current = to;
        }

        var verdict = verifier.checkHandovers(chain, HANDLE, alice.pubkey, current.pubkey, NOW);

        assertThat(verdict.reason()).isEqualTo("handover_too_long");
    }

    @Test
    void emptyChainIsRefused() {
        assertThat(verifier.checkHandovers(List.of(), HANDLE, alice.pubkey, next.pubkey, NOW).reason())
                .isEqualTo("handover_missing");
    }

    @Test
    void claimNamingARecoveryKeyIsRefused() {
        var verdict = verifier.checkClaim(alice.claim(HANDLE, T, next.pubkey), HANDLE, alice.pubkey, NOW);

        assertThat(verdict.reason()).isEqualTo("claim_recovery_unsupported");
    }

    @Test
    void releaseByTheCurrentKeyHolds() {
        assertThat(verifier.checkRelease(alice.release(HANDLE, T), HANDLE, alice.pubkey, NOW).reason()).isNull();
    }

    @Test
    void releaseSignedByAnotherKeyIsRefused() {
        // mallory's release names mallory's key in d, so it fails the d check before the key check.
        assertThat(verifier.checkRelease(mallory.release(HANDLE, T), HANDLE, alice.pubkey, NOW).reason())
                .isEqualTo("release_wrong_handle");
    }

    @Test
    void staleReleaseIsRefused() {
        assertThat(verifier.checkRelease(alice.release(HANDLE, T - 11 * 60), HANDLE, alice.pubkey, NOW).reason())
                .isEqualTo("release_stale");
    }
}
