package kz.homebot;

import kz.homebot.bot.HomeTelegramBot;
import kz.homebot.service.CallService;
import kz.homebot.service.CallService.CallType;
import kz.homebot.service.CallService.Reply;
import kz.homebot.service.DigestJob;
import kz.homebot.service.MemberRegistrationService;
import kz.homebot.service.HouseholdSettingsService;
import kz.homebot.service.PrivateAlertService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "spring.autoconfigure.exclude=org.telegram.telegrambots.longpolling.starter.TelegramBotStarterConfiguration",
        "spring.datasource.url=jdbc:h2:mem:clean_migration_startup;DB_CLOSE_DELAY=-1",
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate"
})
class SocialCallTest {
    @MockBean HomeTelegramBot bot;
    @MockBean DigestJob digestJob;
    @Autowired CallService calls;
    @Autowired MemberRegistrationService registration;
    @Autowired JdbcTemplate jdbc;
    @Autowired PrivateAlertService privateAlerts;
    @Autowired HouseholdSettingsService settings;

    @Test
    void sourceAndAnnouncementAreUniqueAndResponsesReplaceEarlierChoice() {
        long chat = -238L;
        var first = registration.registerMember(chat, "Home", 81L, "Ali", null);
        var second = registration.registerMember(chat, "Home", 82L, "Dana", null);
        var outsider = registration.registerMember(-239L, "Other", 82L, "Dana", null);
        var call = calls.create(first, CallType.TEA, null, null, null, "tea-one").orElseThrow();
        assertThat(calls.create(first, CallType.TEA, null, null, null, "tea-one")).contains(call);
        assertThat(calls.claimAnnouncement(call.id())).isTrue();
        assertThat(calls.claimAnnouncement(call.id())).isFalse();
        calls.announced(call.id(), 12);
        assertThat(calls.respond(outsider, -239L, call.token(), 12, Reply.YES)).isEmpty();
        assertThat(calls.respond(second, chat, call.token(), 13, Reply.YES)).isEmpty();
        assertThat(calls.respond(second, chat, call.token(), 12, Reply.SAVE)).isEmpty();
        assertThat(calls.respond(second, chat, call.token(), 12, Reply.YES)).isPresent();
        assertThat(calls.respond(second, chat, call.token(), 12, Reply.YES)).isPresent();
        var changed = calls.respond(second, chat, call.token(), 12, Reply.SOON).orElseThrow();
        assertThat(calls.responses(changed)).containsOnlyKeys(Reply.SOON).containsEntry(Reply.SOON, 1);

        assertThat(calls.close(second, chat, call.token(), 12)).isEmpty();
        assertThat(calls.close(first, chat, call.token(), 12).orElseThrow().status()).isEqualTo(CallService.Status.CLOSED);
        assertThat(calls.respond(second, chat, call.token(), 12, Reply.NO).orElseThrow().status())
                .isEqualTo(CallService.Status.CLOSED);
        assertThat(calls.responses(changed)).containsExactlyEntriesOf(java.util.Map.of(Reply.SOON, 1));

        var expired = calls.create(first, CallType.MEAL, null, null, null, "meal-one").orElseThrow();
        calls.announced(expired.id(), 13);
        jdbc.update("UPDATE social_event SET expires_at = created_at WHERE id = ?", expired.id());
        assertThat(calls.respond(second, chat, expired.token(), 13, Reply.YES).orElseThrow().status())
                .isEqualTo(CallService.Status.EXPIRED);
        assertThat(calls.responses(expired)).isEmpty();
    }

    @Test
    void urgentCallsRequireSelectedRecipientsAndPrivateOptInAndRespectRateLimits() {
        long chat = -248L;
        var manager = registration.registerMember(chat, "Home", 101L, "Dana", null);
        var target = registration.registerMember(chat, "Home", 102L, "Ali", null, "ali_home");
        var noBot = registration.registerMember(chat, "Home", 103L, "Anar", null);
        var excluded = registration.registerMember(chat, "Home", 104L, "Guest", null, "not_selected");
        var remote = registration.registerMember(-249L, "Other", 101L, "Dana", null);
        var otherTarget = registration.registerMember(-249L, "Other", 102L, "Ali", null);
        var selected = List.of(target.getId(), noBot.getId());

        assertThat(privateAlerts.changeEnabled(noBot, true)).isFalse();
        privateAlerts.recordStart(102L, 102L);
        privateAlerts.recordStart(104L, 104L);
        assertThat(privateAlerts.changeEnabled(target, true)).isTrue();
        assertThat(privateAlerts.changeEnabled(excluded, true)).isTrue();

        var call = calls.createUrgent(manager, selected, true, "urg-1").orElseThrow();
        assertThat(calls.createUrgent(manager, selected, true, "urg-1")).contains(call);
        assertThat(calls.createUrgent(manager, selected, false, "urg-2")).isEmpty();
        assertThat(calls.createUrgent(remote, List.of(otherTarget.getId()), false, "urg-3")).isEmpty();
        assertThat(calls.recipients(call)).extracting(CallService.Recipient::id).containsExactlyElementsOf(selected);
        calls.announced(call.id(), 14);
        assertThat(calls.respond(excluded, chat, call.token(), 14, Reply.ACK)).isEmpty();
        assertThat(calls.respond(target, chat, call.token(), 14, Reply.ACK)).isPresent();

        assertThat(privateAlerts.targets(call, LocalTime.of(23, 0))).isEmpty();
        long household = manager.getHousehold().getId();
        int version = settings.forHousehold(household).version();
        assertThat(settings.changeSwitch(manager, version, HouseholdSettingsService.Switch.URGENT, true)).isTrue();
        assertThat(privateAlerts.targets(call, LocalTime.of(23, 0))).containsExactly(
                new PrivateAlertService.Target(target.getId(), target.getTelegramUserId()));
        assertThat(privateAlerts.changeEnabled(target, false)).isTrue();
        assertThat(privateAlerts.targets(call, LocalTime.of(12, 0))).isEmpty();

        for (var initiator : List.of(target, noBot, excluded)) {
            assertThat(calls.createUrgent(initiator, List.of(manager.getId()), false, "urg-" + initiator.getId())).isPresent();
        }
        var fifth = registration.registerMember(chat, "Home", 105L, "Fifth", null);
        assertThat(calls.createUrgent(fifth, List.of(manager.getId()), false, "urg-daily-cap")).isEmpty();
    }
}
