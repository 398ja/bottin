package xyz.tcheeric.bottin.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import xyz.tcheeric.bottin.persistence.entity.Nip05RecordEntity;
import xyz.tcheeric.bottin.persistence.repository.Nip05RecordRepository;

import java.util.List;

/**
 * Rewrites every NIP-05 record's relay hint to the default relay set, so that
 * {@code nostr.json} and the users' kind 10002 point at the same relays
 * (imani-support-agent#29).
 *
 * <p>It runs after a change to the set commits, and once at startup to catch a
 * change whose rewrite was interrupted. Both are idempotent: a record already
 * holding the set is not written. An empty set rewrites nothing, because
 * blanking every hint is never what an empty set means.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class RecordRelayHintJob {

    private static final int PAGE_SIZE = 200;

    private final Nip05RecordRepository records;
    private final SettingsService settingsService;
    private final ObjectMapper objectMapper;

    // REQUIRES_NEW: after commit the original transaction is finished, and a write joining it would be lost.
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onChange(DefaultRelaysChanged change) {
        rewrite(change.relays());
    }

    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void onStartup() {
        rewrite(settingsService.find().getDefaultRelays());
    }

    /**
     * @return how many records were rewritten
     */
    int rewrite(List<String> relays) {
        if (relays == null || relays.isEmpty()) {
            return 0;
        }
        String json;
        try {
            json = objectMapper.writeValueAsString(relays);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("record_relay_hint_rewrite failed to serialise the relay set", e);
        }
        int rewritten = 0;
        int page = 0;
        Page<Nip05RecordEntity> batch;
        do {
            batch = records.findAll(PageRequest.of(page++, PAGE_SIZE, Sort.by("id")));
            for (Nip05RecordEntity record : batch) {
                if (!json.equals(record.getRelaysJson())) {
                    record.setRelaysJson(json);
                    records.save(record);
                    rewritten++;
                }
            }
        } while (batch.hasNext());
        log.info("record_relay_hint_rewrite relays={} rewritten={}", relays.size(), rewritten);
        return rewritten;
    }
}
