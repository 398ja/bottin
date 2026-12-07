package xyz.tcheeric.bottin.service.handle;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * {@code bottin.handover.*}: a recovery handover takes effect only after this hold, during which
 * the current key can cancel it.
 */
@Component
@Data
@ConfigurationProperties(prefix = "bottin.handover")
public class HandoverProperties {

    private Duration recoveryHold = Duration.ofHours(72);
}
