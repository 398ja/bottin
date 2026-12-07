package xyz.tcheeric.bottin.api.dto;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Builder;
import lombok.Value;
import lombok.extern.jackson.Jacksonized;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

/**
 * Request DTO for updating an existing NIP-05 record.
 * All fields are optional - only provided fields will be updated.
 */
@Value
@Builder
@Jacksonized
public class UpdateNip05RecordRequest {

    @Pattern(regexp = "^[0-9a-fA-F]{64}$", message = "Public key must be a 64-character hex string")
    String pubkey;

    List<@Pattern(regexp = "^wss?://.*", message = "Each relay must be a valid WebSocket URL") String> relays;

    Boolean enabled;

    /**
     * Optional claim by the record's key (after any handover in this request). Attaches a claim
     * to a grandfathered handle (item 16).
     */
    @JsonProperty("handle_claim")
    @JsonAlias("handleClaim")
    JsonNode handleClaim;

    /**
     * Handover chain from the stored key to {@code pubkey}, oldest first. Required to change the
     * key when {@code bottin.records.signature-mode=enforce} (item 16).
     */
    @JsonProperty("handover")
    List<JsonNode> handover;
}
