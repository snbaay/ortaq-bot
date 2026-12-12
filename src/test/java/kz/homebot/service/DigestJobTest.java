package kz.homebot.service;

import kz.homebot.bot.AktosStickers;
import kz.homebot.config.AllowedChats;
import kz.homebot.domain.Household;
import kz.homebot.domain.Member;
import kz.homebot.domain.PaymentDeadline;
import kz.homebot.repository.HouseholdRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import org.telegram.telegrambots.meta.generics.TelegramClient;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class DigestJobTest {
    @Mock HouseholdRepository households;
    @Mock CookingScheduleService schedules;
    @Mock DigestPolicy policy;
    @Mock MessageService messages;
    @Mock DeadlineService deadlines;
    @Mock PaymentCountdown countdown;
    @Mock TelegramClient client;
    @Mock NotificationService notifications;
    @Mock AllowedChats allowedChats;
    @Mock AktosStickers stickers;

    @Test void eveningReminderMentionsOnlyTheScheduledUsers() throws Exception {
        var now = LocalDateTime.of(2026, 12, 7, 18, 30);
        Household home = new Household(-303L, "Home");
        Member dana = new Member(home, 2L, "Dana");
        when(households.findAll()).thenReturn(List.of(home));
        when(allowedChats.allows(-303L)).thenReturn(true);
        when(notifications.evening(home, now)).thenReturn(Optional.of(new NotificationService.CookReminder("one", List.of(dana))));
        when(messages.getMessage("digest.evening")).thenReturn("🍲 Cooks");
        var response = new Message();
        response.setMessageId(22);
        when(client.execute(any(SendMessage.class))).thenReturn(response);

        new DigestJob(households, schedules, policy, messages, deadlines, countdown, client, notifications, allowedChats, stickers)
                .sendEveningReminders(now);

        var request = ArgumentCaptor.forClass(SendMessage.class);
        verify(client).execute(request.capture());
        var sent = request.getValue();
        assertThat(sent.getText()).isEqualTo("🍲 Cooks\nDana");
        assertThat(sent.getEntities()).singleElement().satisfies(entity -> {
            assertThat(entity.getUrl()).isEqualTo("tg://user?id=2");
            assertThat(sent.getText().substring(entity.getOffset(), entity.getOffset() + entity.getLength())).isEqualTo("Dana");
        });
        verify(notifications).finish("one", 22);
    }

    @Test void dayOffKeepsPaymentReminderWithoutCookingText() throws Exception {
        var now = LocalDateTime.of(2026, 12, 7, 9, 0);
        Household home = new Household(-301L, "Home");
        home.setId(301L);
        PaymentDeadline deadline = mock(PaymentDeadline.class);
        when(deadline.getId()).thenReturn(1L);
        when(deadline.getDayOfMonth()).thenReturn(5);
        when(deadline.getTitle()).thenReturn("Rent");
        when(households.findAll()).thenReturn(List.of(home));
        when(allowedChats.allows(-301L)).thenReturn(true);
        when(policy.isMorningTime(now)).thenReturn(true);
        when(schedules.effectiveCooks(home, now.toLocalDate())).thenReturn(List.of());
        when(deadlines.upcoming(home, now.toLocalDate())).thenReturn(List.of(deadline));
        when(countdown.daysLeft(now.toLocalDate(), 5)).thenReturn(1L);
        var due = new NotificationService.DueDeadline(1, "Rent", 1);
        var reminders = new NotificationService.MorningReminders("morning",
                List.of(new NotificationService.DeadlineDelivery("deadline", due)));
        when(notifications.morning(home, now, List.of(due))).thenReturn(reminders);
        var response = new Message();
        response.setMessageId(22);
        when(client.execute(any(SendMessage.class))).thenReturn(response);
        when(messages.getMessage("digest.morningNoCooking")).thenReturn("Good morning");
        when(messages.getMessage("deadline.tomorrow")).thenReturn("tomorrow");
        when(messages.getMessage("deadline.reminder", "Rent", "tomorrow")).thenReturn("Rent tomorrow");
        new DigestJob(households, schedules, policy, messages, deadlines, countdown, client, notifications, allowedChats, stickers)
                .sendDueDigests(now);
        ArgumentCaptor<SendMessage> sent = ArgumentCaptor.forClass(SendMessage.class);
        verify(client).execute(sent.capture());
        assertThat(sent.getValue().getText()).isEqualTo("Good morning\nRent tomorrow");
        verify(notifications).finishMorning(301L, now.toLocalDate(), reminders, 22);
    }

    @Test void cooksAreMentionedByUsernameWhenAvailable() throws Exception {
        var now = LocalDateTime.of(2026, 12, 7, 9, 0);
        Household home = new Household(-302L, "Home");
        home.setId(302L);
        Member ali = new Member(home, 1L, "Ali"); ali.setTelegramUsername("ali");
        Member berik = new Member(home, 2L, "Berik");
        when(households.findAll()).thenReturn(List.of(home));
        when(allowedChats.allows(-302L)).thenReturn(true);
        when(policy.isMorningTime(now)).thenReturn(true);
        when(schedules.effectiveCooks(home, now.toLocalDate())).thenReturn(List.of(ali, berik));
        when(deadlines.upcoming(home, now.toLocalDate())).thenReturn(List.of());
        when(notifications.morning(home, now, List.of())).thenReturn(new NotificationService.MorningReminders("morning", List.of()));
        when(messages.getMessage("digest.morning", "@ali, Berik")).thenReturn("@ali, Berik cook today");
        new DigestJob(households, schedules, policy, messages, deadlines, countdown, client, notifications, allowedChats, stickers)
                .sendDueDigests(now);
        ArgumentCaptor<SendMessage> sent = ArgumentCaptor.forClass(SendMessage.class);
        verify(client).execute(sent.capture());
        assertThat(sent.getValue().getText()).contains("@ali, Berik");
    }
}
