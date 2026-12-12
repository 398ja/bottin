package xyz.tcheeric.bottin.it;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import xyz.tcheeric.bottin.core.model.DefaultRelay;
import xyz.tcheeric.bottin.core.model.RelayMarker;
import xyz.tcheeric.bottin.core.model.SettingsData;
import xyz.tcheeric.bottin.persistence.entity.DomainEntity;
import xyz.tcheeric.bottin.persistence.entity.Nip05RecordEntity;
import xyz.tcheeric.bottin.persistence.entity.SettingsEntity;
import xyz.tcheeric.bottin.persistence.repository.DomainRepository;
import xyz.tcheeric.bottin.persistence.repository.SettingsRepository;
import xyz.tcheeric.bottin.persistence.repository.Nip05RecordRepository;
import xyz.tcheeric.bottin.service.Nip05RecordService;
import xyz.tcheeric.bottin.service.SettingsService;
import xyz.tcheeric.bottin.service.WellKnownJsonGenerator;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The NIP-65 relay set against PostgreSQL (imani-support-agent#29): the V6
 * columns, the committed save, and the NIP-05 relay hints that follow it.
 * Deliberately not {@code @Transactional}, because the hint rewrite runs only
 * after a real commit.
 */
class RelaySetIT extends BaseIntegrationTest {

    private static final String ALICE = "79be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798";
    private static final String BOB = "89be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81799";

    @Autowired
    private SettingsService settingsService;
    @Autowired
    private Nip05RecordService recordService;
    @Autowired
    private Nip05RecordRepository records;
    @Autowired
    private DomainRepository domains;
    @Autowired
    private WellKnownJsonGenerator wellKnown;

    @Autowired
    private SettingsRepository settingsRepository;

    // The context and database are shared across ITs, which assert the seeded row, so the committed set is undone.
    @AfterEach
    void restoreSeededSettings() {
        SettingsEntity settings = settingsRepository.findById(SettingsEntity.SINGLETON_ID).orElseThrow();
        settings.setDefaultRelaysJson("[]");
        settings.setDefaultRelayMarkersJson("{}");
        settings.setDefaultRelaysVersion(0);
        settingsRepository.save(settings);
        records.deleteAll();
        domains.deleteAll();
    }

    @BeforeEach
    void setUp() {
        records.deleteAll();
        domains.deleteAll();
    }

    // Saving the set commits markers and version, and every existing record's hint (blank, other-env) is rewritten to it.
    @Test
    @SuppressWarnings("unchecked")
    void savedSetRewritesExistingHintsAndIsUsedForNewRecords() {
        DomainEntity domain = domains.save(DomainEntity.builder().name("example.com").verified(true).build());
        records.save(Nip05RecordEntity.builder().domain(domain).username("alice").pubkey(ALICE)
                .relaysJson("[\"\",\"wss://relay.staging.example\"]").enabled(true).build());
        long version = settingsService.find().getDefaultRelaysVersion();

        SettingsData saved = settingsService.updateDefaultRelaySet(List.of(
                new DefaultRelay("wss://r1.example", RelayMarker.BOTH),
                new DefaultRelay("wss://r2.example", RelayMarker.READ)), version);

        assertThat(saved.getDefaultRelaysVersion()).isEqualTo(version + 1);
        assertThat(settingsService.find().defaultRelaySet()).containsExactly(
                new DefaultRelay("wss://r1.example", RelayMarker.BOTH),
                new DefaultRelay("wss://r2.example", RelayMarker.READ));
        assertThat(records.findAll()).singleElement().extracting(Nip05RecordEntity::getRelaysJson)
                .isEqualTo("[\"wss://r1.example\",\"wss://r2.example\"]");

        recordService.create("bob", "example.com", BOB, List.of("wss://relay.other-env.example", ""));

        Map<String, Object> json = wellKnown.generateForDomain("example.com");
        Map<String, List<String>> relays = (Map<String, List<String>>) json.get("relays");
        assertThat(relays.values()).allSatisfy(r -> assertThat(r).containsExactly("wss://r1.example", "wss://r2.example"));
    }
}
