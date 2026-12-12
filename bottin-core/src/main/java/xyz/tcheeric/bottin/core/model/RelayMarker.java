package xyz.tcheeric.bottin.core.model;

/**
 * A NIP-65 relay marker. {@link #BOTH} is what NIP-65 writes as an {@code r}
 * tag with no marker at all.
 */
public enum RelayMarker {
    READ,
    WRITE,
    BOTH;

    public boolean writes() {
        return this != READ;
    }
}
