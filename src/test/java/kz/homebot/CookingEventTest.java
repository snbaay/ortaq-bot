package kz.homebot;

import kz.homebot.bot.HomeTelegramBot;
import kz.homebot.service.CookingEventService;
import kz.homebot.service.CookingScheduleService;
import kz.homebot.service.DigestJob;
import kz.homebot.service.MemberRegistrationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDate;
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
