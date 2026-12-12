package xyz.tcheeric.bottin.core.model;

/**
 * One relay of the deployment's NIP-65 relay set, managed in the support
 * console (imani-support-agent#29).
 */
public record DefaultRelay(String url, RelayMarker marker) {
}
