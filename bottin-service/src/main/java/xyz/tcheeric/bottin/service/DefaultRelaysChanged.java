package xyz.tcheeric.bottin.service;

import java.util.List;

/**
 * Published after the default relay set changes, so the NIP-05 relay hints
 * can follow it (imani-support-agent#29).
 */
public record DefaultRelaysChanged(List<String> relays, long version) {
}
