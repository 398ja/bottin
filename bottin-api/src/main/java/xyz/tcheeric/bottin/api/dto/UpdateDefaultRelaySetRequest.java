package xyz.tcheeric.bottin.api.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import xyz.tcheeric.bottin.core.model.DefaultRelay;

import java.util.List;

/**
 * Replaces the NIP-65 relay set. {@code expectedVersion} is the version the
 * caller read, so two staff members saving at once cannot undo each other.
 */
@Schema(description = "A new NIP-65 relay set and the version it replaces")
public record UpdateDefaultRelaySetRequest(List<DefaultRelay> relays, Long expectedVersion) {
}
