package xyz.tcheeric.bottin.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;
import xyz.tcheeric.bottin.core.exception.Nip05RecordExistsException;
import xyz.tcheeric.bottin.core.exception.Nip05RecordNotFoundException;
import xyz.tcheeric.bottin.persistence.entity.DomainEntity;
import xyz.tcheeric.bottin.persistence.entity.Nip05RecordEntity;
import xyz.tcheeric.bottin.persistence.repository.DomainRepository;
import xyz.tcheeric.bottin.persistence.repository.Nip05RecordRepository;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Custody Phase 3, item 16 (K2), regression through the record service's public pre-item-16 API,
 * wired by Spring with {@code bottin.records.signature-mode} set as an operator would set it.
 *
 * <p>Written against only what origin/main already has, so it runs there too: on main the
 * {@code api} role could create, repoint and delete any handle with no signature, and these
 * assertions fail.
 */
class Nip05RecordSignatureModeRegressionTest {

    private static final String KEY = "79be667ef9dcbbac55a06295ce870b07029bfcdb2dce28d959f2815b16f81798";
    private static final String OTHER = "c6047f9441ed7d6d3045406e95c07cd85c778e4b8cef3ca7abac09b95c709ee5";

    @Configuration
    @EnableConfigurationProperties
    @ComponentScan(basePackages = "xyz.tcheeric.bottin.service", useDefaultFilters = false,
            includeFilters = {
                    @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE,
                            classes = {Nip05RecordService.class, Nip05RecordProperties.class}),
                    @ComponentScan.Filter(type = FilterType.REGEX, pattern = "xyz\\.tcheeric\\.bottin\\.service\\.handle\\..*Properties")
            })
    static class Wiring {
    }

    private final Nip05RecordRepository records = mock(Nip05RecordRepository.class);
    private final DomainRepository domains = mock(DomainRepository.class);
    private final DomainEntity domain = DomainEntity.builder().id(1L).name("example.com").verified(true).build();
    private final Nip05RecordEntity stored = Nip05RecordEntity.builder().id(7L).domain(domain).username("alice")
            .pubkey(KEY).enabled(true).build();

    private ApplicationContextRunner runner(String... properties) {
        when(domains.findByName("example.com")).thenReturn(Optional.of(domain));
        when(records.findById(7L)).thenReturn(Optional.of(stored));
        when(records.save(any())).thenAnswer(inv -> inv.getArgument(0));
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withUserConfiguration(Wiring.class)
                .withPropertyValues(properties)
                .withBean(ObjectMapper.class, ObjectMapper::new)
                .withBean(Nip05RecordRepository.class, () -> records)
                .withBean(DomainRepository.class, () -> domains)
                .withBean(SettingsService.class, () -> {
                    SettingsService settings = mock(SettingsService.class);
                    when(settings.find()).thenReturn(xyz.tcheeric.bottin.core.model.SettingsData.builder().build());
                    return settings;
                });
        // Repositories item 16 adds, mocked when present so this class also runs on origin/main.
        for (String name : List.of("Nip05RecordHistoryRepository", "RetiredHandleRepository")) {
            try {
                Class<Object> type = cast(Class.forName("xyz.tcheeric.bottin.persistence.repository." + name));
                runner = runner.withBean(type, () -> mock(type));
            } catch (ClassNotFoundException absentOnMain) {
                // origin/main: nothing to mock
            }
        }
        return runner;
    }

    @SuppressWarnings("unchecked")
    private static Class<Object> cast(Class<?> type) {
        return (Class<Object>) type;
    }

    @Test
    void enforceRefusesUnsignedCreateAsTaken() {
        runner("bottin.records.signature-mode=enforce").run(ctx -> {
            Nip05RecordService service = ctx.getBean(Nip05RecordService.class);
            assertThatThrownBy(() -> service.create("bob", "example.com", KEY, List.of()))
                    .isInstanceOf(Nip05RecordExistsException.class);
            verify(records, never()).save(any());
        });
    }

    @Test
    void enforceRefusesRepointWithoutHandoverAsMissing() {
        runner("bottin.records.signature-mode=enforce").run(ctx -> {
            Nip05RecordService service = ctx.getBean(Nip05RecordService.class);
            assertThatThrownBy(() -> service.update(7L, OTHER, null, null))
                    .isInstanceOf(Nip05RecordNotFoundException.class);
            assertThat(stored.getPubkey()).isEqualTo(KEY);
        });
    }

    @Test
    void enforceRefusesUnsignedDeleteAsMissing() {
        runner("bottin.records.signature-mode=enforce").run(ctx -> {
            Nip05RecordService service = ctx.getBean(Nip05RecordService.class);
            assertThatThrownBy(() -> service.delete(7L)).isInstanceOf(Nip05RecordNotFoundException.class);
            verify(records, never()).delete(any());
        });
    }

    @Test
    void enforceStillLetsTheOperatorTakeAHandleOffline() {
        runner("bottin.records.signature-mode=enforce").run(ctx -> {
            ctx.getBean(Nip05RecordService.class).toggleEnabled(7L);
            assertThat(stored.isEnabled()).isFalse();
        });
    }

    @Test
    void defaultModeIsOffSoUnsignedWritesStillWork() {
        runner().run(ctx -> {
            Nip05RecordService service = ctx.getBean(Nip05RecordService.class);
            service.update(7L, OTHER, null, null);
            assertThat(stored.getPubkey()).isEqualTo(OTHER);
        });
    }

    // imani-wallet#815: the operator spelling BOTTIN_RECORDS_SIGNATURE_MODE=enforce_new binds, and a
    // new unsigned handle is refused with no write.
    @Test
    void enforceNewAsOperatorsSpellItRefusesAnUnsignedNewHandle() {
        runner("bottin.records.signature-mode=enforce_new").run(ctx -> {
            Nip05RecordService service = ctx.getBean(Nip05RecordService.class);
            assertThatThrownBy(() -> service.create("bob", "example.com", KEY, List.of()))
                    .isInstanceOf(Nip05RecordExistsException.class);
            verify(records, never()).save(any());
        });
    }
}
