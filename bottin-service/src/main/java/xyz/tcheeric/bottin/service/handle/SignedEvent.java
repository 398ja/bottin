package xyz.tcheeric.bottin.service.handle;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import nostr.crypto.schnorr.Schnorr;

import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Pattern;

/**
 * A NIP-01 event as a caller presented it, with the checks every handle proof needs.
 *
 * <p>{@link #verify()} follows nap-java's {@code Nip98Validator.verifySignature}: the id is
 * recomputed from the canonical serialization and compared before the BIP-340 signature is
 * checked, so a valid signature over some other event cannot be re-dressed as this one. nap-java
 * keeps that method package-private, so the same steps run here over the same primitive
 * ({@code nostr.crypto.schnorr.Schnorr} from nostr-java-core).
 */
public record SignedEvent(String id, String pubkey, long createdAt, int kind,
                          List<List<String>> tags, String content, String sig) {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final HexFormat HEX = HexFormat.of();
    private static final Pattern HEX64 = Pattern.compile("^[0-9a-f]{64}$");
    private static final Pattern HEX128 = Pattern.compile("^[0-9a-f]{128}$");

    /**
     * Reads an event object. Anything that is not a well-formed event is refused here, before any
     * signature work.
     *
     * @throws IllegalArgumentException when the JSON is not a NIP-01 event
     */
    public static SignedEvent parse(JsonNode node) {
        if (node == null || !node.isObject()) {
            throw new IllegalArgumentException("not an event object");
        }
        String id = text(node, "id");
        String pubkey = text(node, "pubkey");
        String sig = text(node, "sig");
        String content = text(node, "content");
        JsonNode createdAt = node.get("created_at");
        JsonNode kind = node.get("kind");
        JsonNode tags = node.get("tags");
        if (id == null || !HEX64.matcher(id).matches()
                || pubkey == null || !HEX64.matcher(pubkey).matches()
                || sig == null || !HEX128.matcher(sig).matches()
                || content == null
                || createdAt == null || !createdAt.canConvertToLong()
                || kind == null || !kind.canConvertToInt()
                || tags == null || !tags.isArray()) {
            throw new IllegalArgumentException("malformed event");
        }
        List<List<String>> parsedTags = new ArrayList<>();
        for (JsonNode tag : tags) {
            if (!tag.isArray()) {
                throw new IllegalArgumentException("malformed tag");
            }
            List<String> values = new ArrayList<>();
            for (JsonNode value : tag) {
                if (!value.isTextual()) {
                    throw new IllegalArgumentException("malformed tag value");
                }
                values.add(value.asText());
            }
            parsedTags.add(List.copyOf(values));
        }
        return new SignedEvent(id, pubkey, createdAt.asLong(), kind.asInt(), List.copyOf(parsedTags),
                content, sig);
    }

    /** Recomputes the id, then checks the Schnorr signature over it. Never throws. */
    public boolean verify() {
        try {
            byte[] message = HEX.parseHex(id);
            if (!MessageDigest.isEqual(message, computeId())) {
                return false;
            }
            return Schnorr.verify(message, HEX.parseHex(pubkey), HEX.parseHex(sig));
        } catch (Exception e) {
            return false;
        }
    }

    /** The first value of the first tag with this name, or null. */
    public String tag(String name) {
        for (List<String> tag : tags) {
            if (tag.size() >= 2 && name.equals(tag.get(0))) {
                return tag.get(1);
            }
        }
        return null;
    }

    /** The content parsed as a JSON object, or null when it is not one. */
    public JsonNode contentJson() {
        try {
            JsonNode node = MAPPER.readTree(content);
            return node != null && node.isObject() ? node : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** Compact NIP-01 JSON, the form Bottin stores and serves. */
    public String toJson() {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("id", id);
        node.put("pubkey", pubkey);
        node.put("created_at", createdAt);
        node.put("kind", kind);
        ArrayNode tagArray = node.putArray("tags");
        tags.forEach(tag -> {
            ArrayNode element = tagArray.addArray();
            tag.forEach(element::add);
        });
        node.put("content", content);
        node.put("sig", sig);
        return node.toString();
    }

    /** {@code sha256(utf8([0, pubkey, created_at, kind, tags, content]))}. */
    byte[] computeId() throws Exception {
        ArrayNode serialized = MAPPER.createArrayNode();
        serialized.add(0);
        serialized.add(pubkey);
        serialized.add(createdAt);
        serialized.add(kind);
        ArrayNode tagArray = serialized.addArray();
        tags.forEach(tag -> {
            ArrayNode element = tagArray.addArray();
            tag.forEach(element::add);
        });
        serialized.add(content);
        return MessageDigest.getInstance("SHA-256").digest(MAPPER.writeValueAsBytes(serialized));
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isTextual() ? value.asText() : null;
    }
}
