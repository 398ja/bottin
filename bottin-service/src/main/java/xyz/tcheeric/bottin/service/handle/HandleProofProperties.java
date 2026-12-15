package xyz.tcheeric.bottin.service.handle;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * {@code bottin.records.*}: whether record writes need a proof signed by the key (item 16, K2).
 */
@Component
@Data
@ConfigurationProperties(prefix = "bottin.records")
public class HandleProofProperties {

    /** off (default), log or enforce. */
    private HandleSignatureMode signatureMode = HandleSignatureMode.OFF;

    /** How far a claim's or release's created_at may be from now. */
    private Duration claimMaxSkew = Duration.ofMinutes(10);
}
