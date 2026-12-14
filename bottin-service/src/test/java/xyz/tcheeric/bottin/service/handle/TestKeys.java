package xyz.tcheeric.bottin.service.handle;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import nostr.crypto.schnorr.Schnorr;

import java.util.HexFormat;
import java.util.List;

/**
 * Signs kind-30078 handle proofs with real BIP-340 keys, for tests.
 */
public final class TestKeys {

    private static final HexFormat HEX = HexFormat.of();
    private static final ObjectMapper MAPPER = new ObjectMapper();

    public final byte[] secret;
    public final String pubkey;

    private TestKeys(byte[] secret) throws Exception {
        this.secret = secret;
        this.pubkey = HEX.formatHex(Schnorr.genPubKey(secret));
    }

    public static TestKeys random() {
        try {
            return new TestKeys(Schnorr.generatePrivateKey());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public JsonNode sign(int kind, String d, String content, long createdAt) {
        try {
            SignedEvent unsigned = new SignedEvent(HEX.formatHex(new byte[32]), pubkey, createdAt, kind,
                    List.of(List.of("d", d)), content, HEX.formatHex(new byte[64]));
            byte[] id = unsigned.computeId();
            byte[] sig = Schnorr.sign(id, secret, new byte[32]);
            SignedEvent signed = new SignedEvent(HEX.formatHex(id), pubkey, createdAt, kind, unsigned.tags(),
                    content, HEX.formatHex(sig));
            return MAPPER.readTree(signed.toJson());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public JsonNode claim(String handle, long createdAt, String recovery) {
        String content = recovery == null
                ? "{\"nip05\":\"" + handle + "\",\"since\":" + createdAt + "}"
                : "{\"nip05\":\"" + handle + "\",\"since\":" + createdAt + ",\"recovery\":\"" + recovery + "\"}";
        return sign(HandleProofVerifier.KIND, HandleProofVerifier.CLAIM_PREFIX + handle, content, createdAt);
    }

    public JsonNode handover(String handle, String to, long createdAt) {
        return sign(HandleProofVerifier.KIND, HandleProofVerifier.HANDOVER_PREFIX + handle + ":" + to,
                "{\"to\":\"" + to + "\",\"at\":" + createdAt + "}", createdAt);
    }

    /** A handover in the deferred draft's shape: one shared d per handle (replaceable on relays). */
    public JsonNode legacySharedDHandover(String handle, String to, long createdAt) {
        return sign(HandleProofVerifier.KIND, HandleProofVerifier.HANDOVER_PREFIX + handle,
                "{\"to\":\"" + to + "\",\"at\":" + createdAt + "}", createdAt);
    }

    public JsonNode release(String handle, long createdAt) {
        return sign(HandleProofVerifier.KIND, HandleProofVerifier.RELEASE_PREFIX + handle + ":" + pubkey,
                "{\"release\":true}", createdAt);
    }
}
