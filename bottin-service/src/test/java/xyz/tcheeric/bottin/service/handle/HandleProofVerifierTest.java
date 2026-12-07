package xyz.tcheeric.bottin.service.handle;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Item 16: handover chains, recovery holds and cancels, as Bottin checks them on a repoint.
 */
class HandleProofVerifierTest {

    private static final String HANDLE = "alice@example.com";
    private static final Instant NOW = Instant.parse("2026-12-07T12:00:00Z");
    private static final long T = NOW.getEpochSecond();
    private static final Duration HOLD = Duration.ofHours(72);

    private final HandleProofVerifier verifier = new HandleProofVerifier(Duration.ofMinutes(10), HOLD);
    private final TestKeys alice = TestKeys.random();
    private final TestKeys recovery = TestKeys.random();
    private final TestKeys next = TestKeys.random();

    @Test
    void ordinaryChainOfTwoHandoversReachesTheHead() {
        TestKeys third = TestKeys.random();
        var verdict = verifier.checkHandovers(
                List.of(alice.handover(HANDLE, next.pubkey, T - 100), next.handover(HANDLE, third.pubkey, T - 50)),
                HANDLE, alice.pubkey, null, third.pubkey, NOW);

        assertThat(verdict.reason()).isNull();
    }

    @Test
    void forgedMiddleLinkIsRefused() {
        TestKeys third = TestKeys.random();
        TestKeys mallory = TestKeys.random();
        var verdict = verifier.checkHandovers(
                List.of(alice.handover(HANDLE, next.pubkey, T - 100), mallory.handover(HANDLE, third.pubkey, T - 50)),
                HANDLE, alice.pubkey, null, third.pubkey, NOW);

        assertThat(verdict.reason()).isEqualTo("handover_wrong_key");
    }

    @Test
    void recoveryHandoverInsideHoldIsRefused() {
        JsonNode handover = recovery.handover(HANDLE, next.pubkey, T - HOLD.toSeconds() + 60);

        var verdict = verifier.checkHandovers(List.of(handover), HANDLE, alice.pubkey, recovery.pubkey,
                next.pubkey, NOW);

        assertThat(verdict.reason()).isEqualTo("recovery_in_hold");
    }

    @Test
    void recoveryHandoverAfterHoldIsAccepted() {
        JsonNode handover = recovery.handover(HANDLE, next.pubkey, T - HOLD.toSeconds() - 60);

        var verdict = verifier.checkHandovers(List.of(handover), HANDLE, alice.pubkey, recovery.pubkey,
                next.pubkey, NOW);

        assertThat(verdict.reason()).isNull();
    }

    @Test
    void cancelledRecoveryIsRefused() {
        JsonNode handover = recovery.handover(HANDLE, next.pubkey, T - HOLD.toSeconds() - 60);
        JsonNode cancel = alice.cancel(HANDLE, handover.get("id").asText(), T - HOLD.toSeconds());

        var verdict = verifier.checkHandovers(List.of(handover, cancel), HANDLE, alice.pubkey, recovery.pubkey,
                next.pubkey, NOW);

        assertThat(verdict.reason()).isEqualTo("recovery_cancelled");
    }

    @Test
    void recoveryKeyNotNamedInClaimIsRefused() {
        JsonNode handover = recovery.handover(HANDLE, next.pubkey, T - HOLD.toSeconds() - 60);

        var verdict = verifier.checkHandovers(List.of(handover), HANDLE, alice.pubkey, null, next.pubkey, NOW);

        assertThat(verdict.reason()).isEqualTo("handover_wrong_key");
    }

    @Test
    void offCurveToKeyIsRefused() {
        // BIP-340 test vector 5: "public key not on the curve".
        String offCurve = "eefdea4cdb677750a420fee807eacf21eb9898ae79b9768766e4faa04a2d4a34";
        assertThat(HandleProofVerifier.isPoint(offCurve)).isFalse();

        var verdict = verifier.checkHandovers(List.of(alice.handover(HANDLE, offCurve, T)), HANDLE, alice.pubkey,
                null, offCurve, NOW);

        assertThat(verdict.reason()).isEqualTo("handover_bad_to");
    }

    @Test
    void handoverForAnotherHandleIsRefused() {
        var verdict = verifier.checkHandovers(List.of(alice.handover("bob@example.com", next.pubkey, T)), HANDLE,
                alice.pubkey, null, next.pubkey, NOW);

        assertThat(verdict.reason()).isEqualTo("handover_wrong_handle");
    }
}
