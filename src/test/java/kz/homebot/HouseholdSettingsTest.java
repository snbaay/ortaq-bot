package kz.homebot;

import kz.homebot.bot.HomeTelegramBot;
import kz.homebot.service.DigestJob;
import kz.homebot.service.HouseholdSettingsService;
import kz.homebot.service.HouseholdSettingsService.Switch;
import kz.homebot.service.ManagerElectionService;
import kz.homebot.service.MemberRegistrationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalTime;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "spring.autoconfigure.exclude=org.telegram.telegrambots.longpolling.starter.TelegramBotStarterConfiguration",
        "spring.datasource.url=jdbc:h2:mem:clean_migration_startup;DB_CLOSE_DELAY=-1",
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate"
})
class HouseholdSettingsTest {
    @MockBean HomeTelegramBot bot;
    @MockBean DigestJob digestJob;
    @Autowired JdbcTemplate jdbc;
    @Autowired HouseholdSettingsService settings;
    @Autowired ManagerElectionService elections;
    @Autowired MemberRegistrationService registration;

    @Test
    void aLegacyHouseholdElectsAndTransfersItsManagerWithoutChangingMembership() {
        long chat = -246L;
        jdbc.update("INSERT INTO household(telegram_chat_id, title, created_at) VALUES (?, 'Legacy', CURRENT_TIMESTAMP)", chat);
        var first = registration.registerMember(chat, "Legacy", 81L, "Ali", null);
        var second = registration.registerMember(chat, "Legacy", 82L, "Dana", null);
        long id = first.getHousehold().getId();
        var defaults = settings.forHousehold(id);
        assertThat(defaults.managerId()).isNull();
        assertThat(defaults.quietFrom()).isEqualTo(LocalTime.of(22, 0));
        assertThat(defaults.quietTo()).isEqualTo(LocalTime.of(8, 0));
        assertThat(defaults.nightEnabled()).isFalse();

        var vote = elections.propose(first, second.getId()).orElseThrow();
        elections.announced(vote.id(), 20);
        assertThat(elections.vote(first, chat, vote.token(), 20).orElseThrow().passed()).isFalse();
        assertThat(elections.vote(second, chat, vote.token(), 20).orElseThrow().passed()).isTrue();
        assertThat(elections.vote(second, chat, vote.token(), 20).orElseThrow().passed()).isTrue();
        var assigned = settings.forHousehold(id);
        assertThat(assigned.managerId()).isEqualTo(second.getId());
        assertThat(elections.transfer(first, second.getId(), assigned.version())).isFalse();
        assertThat(elections.transfer(second, first.getId(), assigned.version())).isTrue();
        assertThat(settings.forHousehold(id).managerId()).isEqualTo(first.getId());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM household_manager_change WHERE household_id = ?", Integer.class,
                id)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM member WHERE household_id = ?", Integer.class, id)).isEqualTo(2);
    }

    @Test
    void optimisticSettingsEditsOnlyPermitOneChangePerVersion() throws Exception {
        var manager = registration.registerMember(-247L, "Home", 81L, "Ali", null);
        var guest = registration.registerMember(-247L, "Home", 82L, "Dana", null);
        int version = settings.forHousehold(manager.getHousehold().getId()).version();
        assertThat(settings.changeSwitch(guest, version, Switch.NIGHT, true)).isFalse();
        var go = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var morning = executor.submit(() -> {
                go.await();
                return settings.changeSwitch(manager, version, Switch.MORNING, false);
            });
            var night = executor.submit(() -> {
                go.await();
                return settings.changeSwitch(manager, version, Switch.NIGHT, true);
            });
            go.countDown();
            assertThat(java.util.List.of(morning.get(20, TimeUnit.SECONDS), night.get(20, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(true, false);
        }
        assertThat(settings.forHousehold(manager.getHousehold().getId()).version()).isEqualTo(version + 1);
    }
}
