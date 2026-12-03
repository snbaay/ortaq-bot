package kz.homebot;

import kz.homebot.bot.HomeTelegramBot;
import kz.homebot.service.CookingEventService;
import kz.homebot.service.CookingScheduleService;
import kz.homebot.service.DigestJob;
import kz.homebot.service.HouseholdSettingsService;
import kz.homebot.service.MemberRegistrationService;
import kz.homebot.service.NotificationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = {
        "spring.autoconfigure.exclude=org.telegram.telegrambots.longpolling.starter.TelegramBotStarterConfiguration",
        "spring.datasource.url=jdbc:h2:mem:clean_migration_startup;DB_CLOSE_DELAY=-1",
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate"
})
class CookingEventTest {
    @MockBean HomeTelegramBot bot;
    @MockBean DigestJob digestJob;
    @Autowired CookingEventService events;
    @Autowired CookingScheduleService schedules;
    @Autowired MemberRegistrationService registration;
    @Autowired JdbcTemplate jdbc;
    @Autowired NotificationService notifications;
    @Autowired HouseholdSettingsService settings;
    @Autowired PlatformTransactionManager transactions;

    @Test
    void eveningReminderUsesEffectiveCooksAndDurableOnceOnlyDelivery() {
        var date = LocalDate.of(2026, 12, 7);
        var now = date.atTime(18, 30);
        var ali = registration.registerMember(-234L, "Cooking", 101L, "Ali", null);
        var dana = registration.registerMember(-234L, "Cooking", 102L, "Dana", null);
        var household = ali.getHousehold();
        schedules.setSchedule(household, "mon Ali");
        schedules.handOver(household, date, ali, "Dana");
        assertThat(notifications.evening(household, now.minusMinutes(1))).isEmpty();
        var reminder = notifications.evening(household, now).orElseThrow();
        assertThat(reminder.cooks()).extracting(member -> member.getDisplayName()).containsExactly("Dana");
        assertThat(notifications.evening(household, now.plusSeconds(1))).isEmpty();
        notifications.finish(reminder.id(), 55);
        var restarted = new NotificationService(jdbc, settings, schedules);
        var afterRestart = new TransactionTemplate(transactions).execute(tx -> restarted.evening(household, now.plusSeconds(15)));
        assertThat(afterRestart).isEmpty();
        assertThat(jdbc.queryForObject("SELECT state FROM notification_delivery WHERE id = ?", String.class,
                reminder.id())).isEqualTo("SENT");
        assertThat(notifications.evening(household, now.plusMinutes(1))).isEmpty();

        var readyDate = date.plusWeeks(1);
        events.confirm(dana, readyDate, List.of(ali.getId()), null);
        assertThat(notifications.evening(household, readyDate.atTime(18, 30))).isEmpty();

        var quietDate = readyDate.plusWeeks(1);
        assertThat(jdbc.update("UPDATE household_settings SET quiet_from = ?, quiet_to = ? WHERE household_id = ?",
                LocalTime.of(18, 0), LocalTime.of(20, 0), household.getId())).isEqualTo(1);
        var storedQuietFrom = jdbc.queryForObject("SELECT quiet_from FROM household_settings WHERE household_id = ?",
                (row, number) -> row.getObject(1, LocalTime.class), household.getId());
        assertThat(storedQuietFrom).isEqualTo(LocalTime.of(18, 0));
        assertThat(settings.forHousehold(household.getId()).quietFrom()).isEqualTo(LocalTime.of(18, 0));
        assertThat(notifications.evening(household, quietDate.atTime(18, 30))).isEmpty();
        assertThat(jdbc.queryForObject("""
                SELECT state FROM notification_delivery WHERE household_id = ? AND event_key = ?
                """, String.class, household.getId(), quietDate.toString())).isEqualTo("SKIPPED");
        assertThat(settings.updateEvening(dana, false, LocalTime.of(17, 15))).isFalse();
        assertThat(settings.updateEvening(ali, false, LocalTime.of(17, 15))).isTrue();
        assertThat(settings.forHousehold(household.getId()).eveningTime()).isEqualTo(LocalTime.of(17, 15));
        assertThat(notifications.evening(household, quietDate.plusWeeks(1).atTime(17, 15))).isEmpty();
    }

    @Test
    void onlyConfirmerOrManagerMayCorrectAndReplayingConfirmationKeepsOneAuditRow() {
        var manager = registration.registerMember(-229L, "Home", 101L, "Manager", null);
        var cook = registration.registerMember(-229L, "Home", 102L, "Dana", null);
        var confirmer = registration.registerMember(-229L, "Home", 103L, "Ali", null);
        var other = registration.registerMember(-229L, "Home", 104L, "Other", null);
        var date = LocalDate.of(2026, 12, 7);
        schedules.setSchedule(manager.getHousehold(), "mon Dana");
        var event = events.confirm(confirmer, date, List.of(cook.getId()), null);

        assertThat(events.correct(other, event.id(), event.version(), List.of(other.getId()), "Reason", "other")).isEmpty();
        var corrected = events.correct(manager, event.id(), event.version(), List.of(confirmer.getId()),
                "Көмектескен адам", "manager-edit").orElseThrow();
        assertThat(events.correct(manager, event.id(), event.version(), List.of(confirmer.getId()),
                "Көмектескен адам", "manager-edit")).contains(corrected);
        assertThat(events.correct(confirmer, event.id(), event.version(), List.of(cook.getId()),
                "Ескі өзгеріс", "stale-edit")).isEmpty();
        assertThat(corrected.corrections()).singleElement().satisfies(audit -> {
            assertThat(audit.editorId()).isEqualTo(manager.getId());
            assertThat(audit.before()).containsExactly(new CookingEventService.Cook(cook.getId(), "Dana"));
            assertThat(audit.after()).containsExactly(new CookingEventService.Cook(confirmer.getId(), "Ali"));
        });
        assertThat(corrected.scheduled()).isEqualTo(event.scheduled());
        assertThat(events.history(other, 0, 2)).containsExactly(corrected);

        assertThatThrownBy(() -> events.confirmOccasion(other, date, 2, List.of(other.getId()), null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(events.confirmOccasion(manager, date, 2, List.of(other.getId()), null).event().occasion()).isEqualTo(2);
        assertThat(events.history(other, 0, 2)).extracting(CookingEventService.Event::occasion).containsExactly(2, 1);
    }

    @Test
    void concurrentReadyKeepsOneSwappedScheduleAndTwoActualCooksWithSeparateConfirmer() throws Exception {
        var date = LocalDate.of(2026, 12, 7);
        var ali = registration.registerMember(-224L, "Cooking", 101L, "Ali", null);
        var dana = registration.registerMember(-224L, "Cooking", 102L, "Dana", null);
        var helper = registration.registerMember(-224L, "Cooking", 103L, "Helper", null);
        var confirmer = registration.registerMember(-224L, "Cooking", 104L, "Confirmer", null);
        var outsider = registration.registerMember(-225L, "Other", 105L, "Other", null);
        schedules.setSchedule(ali.getHousehold(), "mon Ali");
        schedules.handOver(ali.getHousehold(), date, ali, "Dana");
        assertThatThrownBy(() -> events.confirm(confirmer, date.minusDays(1), List.of(outsider.getId()), null))
                .isInstanceOf(IllegalArgumentException.class);

        var go = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<CookingEventService.Event> ready = () -> {
                go.await();
                return events.confirm(confirmer, date, List.of(dana.getId(), helper.getId()), "Бауырсақ");
            };
            var first = executor.submit(ready);
            var second = executor.submit(ready);
            go.countDown();
            var event = first.get(20, TimeUnit.SECONDS);
            assertThat(second.get(20, TimeUnit.SECONDS)).isEqualTo(event);
            assertThat(event.confirmerId()).isEqualTo(confirmer.getId());
            assertThat(event.scheduled()).extracting(CookingEventService.Cook::name).containsExactly("Dana");
            assertThat(event.actual()).extracting(CookingEventService.Cook::name).containsExactly("Dana", "Helper");
            assertThat(event.note()).isEqualTo("Бауырсақ");
            assertThat(events.find(outsider, event.id())).isEmpty();
            assertThat(jdbc.queryForObject("SELECT count(*) FROM cooking_event WHERE household_id = ?",
                    Integer.class, ali.getHousehold().getId())).isEqualTo(1);

            schedules.clear(ali.getHousehold());
            var corrected = events.correct(confirmer, event.id(), event.version(), List.of(helper.getId()),
                    "Дана көмектеспеді", "correction-one").orElseThrow();
            assertThat(corrected.scheduled()).isEqualTo(event.scheduled());
            assertThat(corrected.actual()).extracting(CookingEventService.Cook::name).containsExactly("Helper");
            assertThat(corrected.corrections()).singleElement().satisfies(audit -> {
                assertThat(audit.editorId()).isEqualTo(confirmer.getId());
                assertThat(audit.reason()).isEqualTo("Дана көмектеспеді");
                assertThat(audit.before()).isEqualTo(event.actual());
                assertThat(audit.after()).isEqualTo(corrected.actual());
            });
        }
    }
}
