package kz.homebot;

import kz.homebot.bot.HomeTelegramBot;
import kz.homebot.service.CallService;
import kz.homebot.service.CallService.CallType;
import kz.homebot.service.CallService.Reply;
import kz.homebot.service.DigestJob;
import kz.homebot.service.MemberRegistrationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;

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
}
