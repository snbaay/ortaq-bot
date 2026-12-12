package kz.homebot.bot;

import kz.homebot.bot.callback.CallbackRouter;
import kz.homebot.bot.callback.ProcessedUpdates;
import kz.homebot.config.AllowedChats;
import kz.homebot.domain.Member;
import kz.homebot.service.MemberRegistrationService;
import kz.homebot.service.MessageService;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.chat.Chat;
import org.telegram.telegrambots.meta.api.objects.message.Message;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class CallbackRouterTest {
    @Test
    void acknowledgesEveryTapButProcessesOnlyUniqueAuthorizedUpdates() {
        var ds = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V2__processed_updates.sql")).execute(ds);
        var members = mock(MemberRegistrationService.class);
        when(members.findRegisteredMember(-100L, 7L)).thenReturn(Optional.of(new Member()));
        when(members.findRegisteredMember(-100L, 8L)).thenReturn(Optional.empty());
        var handler = mock(CallbackRouter.Handler.class);
        when(handler.kind()).thenReturn("m");
        var router = new CallbackRouter(new AllowedChats("-100"), members, new ProcessedUpdates(new JdbcTemplate(ds)),
                List.of(handler), mock(MessageService.class));
        var output = mock(TelegramOutput.class);

        router.route("test_bot", update(1, "a", -100, 7), output);
        router.route("test_bot", update(1, "b", -100, 7), output);
        router.route("test_bot", update(2, "a", -100, 7), output);
        router.route("test_bot", update(3, "c", -101, 7), output);
        router.route("test_bot", update(4, "d", -100, 8), output);

        verify(handler).handle(any());
        verify(output, times(5)).answer(any(), any());
        verify(members, never()).findRegisteredMember(-101L, 7L);
    }

    @Test
    void forwardsAndCallbacksWithoutAnOriginalMessageDoNotUseUpAValidUpdate() {
        var dataSource = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V2__processed_updates.sql")).execute(dataSource);
        var members = mock(MemberRegistrationService.class);
        when(members.findRegisteredMember(-100L, 7L)).thenReturn(Optional.of(new Member()));
        var handler = mock(CallbackRouter.Handler.class);
        when(handler.kind()).thenReturn("m");
        var messages = mock(MessageService.class);
        when(messages.getMessage("v2.denied")).thenReturn("Бұл әрекетке рұқсатың жоқ.");
        var router = new CallbackRouter(new AllowedChats("-100"), members,
                new ProcessedUpdates(new JdbcTemplate(dataSource)), List.of(handler), messages);
        var output = mock(TelegramOutput.class);

        var forwarded = update(5, "forwarded", -100, 7);
        ((Message) forwarded.getCallbackQuery().getMessage()).setForwardDate(1);
        var inaccessible = update(5, "inaccessible", -100, 7);
        ((Message) inaccessible.getCallbackQuery().getMessage()).setMessageId(null);
        router.route("test_bot", forwarded, output);
        router.route("test_bot", inaccessible, output);
        verifyNoInteractions(handler);
        verify(output).answer("forwarded", "Бұл әрекетке рұқсатың жоқ.");
        verify(output).answer("inaccessible", "Бұл әрекетке рұқсатың жоқ.");

        router.route("test_bot", update(5, "original", -100, 7), output);
        verify(handler).handle(any());
    }

    @Test
    void racingClaimsAndARecreatedRouterShareTheSameUpdateLedger() throws Exception {
        var dataSource = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("db/migration/V2__processed_updates.sql")).execute(dataSource);
        var firstStore = new ProcessedUpdates(new JdbcTemplate(dataSource));
        var secondStore = new ProcessedUpdates(new JdbcTemplate(dataSource));
        var start = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(() -> { start.await(); return firstStore.claim("test_bot", 51, "same"); });
            var second = workers.submit(() -> { start.await(); return secondStore.claim("test_bot", 52, "same"); });
            start.countDown();
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder(true, false);
        }
        var restarted = new ProcessedUpdates(new JdbcTemplate(dataSource));
        assertThat(restarted.claim("TEST_BOT", 53, "same")).isFalse();
        assertThat(restarted.claim("test_bot", 53, "new")).isTrue();
    }

    private Update update(int id, String callbackId, long chatId, long userId) {
        var bot = new User(10L, "Bot", true);
        bot.setUserName("test_bot");
        var message = new Message();
        message.setChat(Chat.builder().id(chatId).type("supergroup").build());
        message.setMessageId(10);
        message.setFrom(bot);
        var callback = new CallbackQuery();
        callback.setId(callbackId);
        callback.setMessage(message);
        callback.setFrom(new User(userId, "User", false));
        callback.setData("v2:m:abc");
        var update = new Update();
        update.setUpdateId(id);
        update.setCallbackQuery(callback);
        return update;
    }
}
