package xyz.tcheeric.bottin.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import xyz.tcheeric.bottin.persistence.entity.Nip05RecordEntity;
import xyz.tcheeric.bottin.persistence.repository.Nip05RecordRepository;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for {@link RecordRelayHintJob}, the one-off rewrite that makes
 * every NIP-05 relay hint follow the relay set (imani-support-agent#29).
 */
class RecordRelayHintJobTest {

    private final Nip05RecordRepository records = mock(Nip05RecordRepository.class);
    private final RecordRelayHintJob job = new RecordRelayHintJob(records, mock(SettingsService.class), new ObjectMapper());

    // A record with a blank or other-env relay (bottin#61) is rewritten to the set, and one already holding it is not written.
    @Test
    void rewritesOnlyRecordsThatDiffer() {
        Nip05RecordEntity stale = Nip05RecordEntity.builder().relaysJson("[\"\",\"wss://relay.staging.example\"]").build();
        Nip05RecordEntity current = Nip05RecordEntity.builder().relaysJson("[\"wss://r1\"]").build();
        when(records.findAll(any(Pageable.class))).thenReturn(new PageImpl<>(List.of(stale, current), PageRequest.of(0, 200), 2));

        int rewritten = job.rewrite(List.of("wss://r1"));

        assertThat(rewritten).isEqualTo(1);
        assertThat(stale.getRelaysJson()).isEqualTo("[\"wss://r1\"]");
        verify(records, times(1)).save(stale);
        verify(records, never()).save(current);
    }

    // An empty set never blanks every hint.
    @Test
    void emptySetRewritesNothing() {
        assertThat(job.rewrite(List.of())).isZero();
        verify(records, never()).findAll(any(Pageable.class));
    }

    // Every page is visited, not just the first.
    @Test
    void walksEveryPage() {
        Nip05RecordEntity a = Nip05RecordEntity.builder().relaysJson("[]").build();
        Nip05RecordEntity b = Nip05RecordEntity.builder().relaysJson("[]").build();
        when(records.findAll(any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(a), PageRequest.of(0, 1), 2))
                .thenReturn(new PageImpl<>(List.of(b), PageRequest.of(1, 1), 2));

        assertThat(job.rewrite(List.of("wss://r1"))).isEqualTo(2);
    }
}
