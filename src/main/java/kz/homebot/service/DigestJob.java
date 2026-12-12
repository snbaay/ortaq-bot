package kz.homebot.service;

import kz.homebot.bot.AktosStickers;
import kz.homebot.bot.TelegramOutput;
import kz.homebot.config.AllowedChats;
import kz.homebot.domain.Household;
import kz.homebot.domain.Member;
import kz.homebot.repository.HouseholdRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.telegram.telegrambots.client.okhttp.OkHttpTelegramClient;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.objects.MessageEntity;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.meta.generics.TelegramClient;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

@Component
public class DigestJob {
    private static final Logger log = LoggerFactory.getLogger(DigestJob.class);
    private static final ZoneId ALMATY = ZoneId.of("Asia/Almaty");
    private final HouseholdRepository households;
    private final CookingScheduleService schedules;
    private final DigestPolicy policy;
    private final MessageService messages;
    private final TelegramClient client;
    private final DeadlineService deadlines;
    private final PaymentCountdown countdown;
    private final NotificationService notifications;
    private final AllowedChats allowedChats;
    private final AktosStickers stickers;

    @Autowired
    public DigestJob(HouseholdRepository households, CookingScheduleService schedules,
                     DigestPolicy policy, MessageService messages, DeadlineService deadlines,
                     PaymentCountdown countdown, NotificationService notifications, AllowedChats allowedChats,
                     AktosStickers stickers,
                     @Value("${bot.token}") String botToken) {
        this(households, schedules, policy, messages, deadlines, countdown, new OkHttpTelegramClient(botToken),
                notifications, allowedChats, stickers);
    }

    public DigestJob(HouseholdRepository households, CookingScheduleService schedules,
                     DigestPolicy policy, MessageService messages, DeadlineService deadlines,
                     PaymentCountdown countdown, TelegramClient client, NotificationService notifications,
                     AllowedChats allowedChats, AktosStickers stickers) {
        this.households = households; this.schedules = schedules;
        this.policy = policy; this.messages = messages; this.deadlines = deadlines;
        this.countdown = countdown; this.client = client;
        this.notifications = notifications;
        this.allowedChats = allowedChats;
        this.stickers = stickers;
    }

    @Scheduled(cron = "0 * * * * *", zone = "Asia/Almaty")
    public void sendEveningReminders() {
        sendEveningReminders(LocalDateTime.now(ALMATY));
    }

    void sendEveningReminders(LocalDateTime now) {
        for (var household : households.findAll()) {
            long chat = household.getTelegramChatId();
            if (!allowedChats.allows(chat)) {
                continue;
            }
            try {
                notifications.evening(household, now).ifPresent(reminder -> deliverEvening(chat, reminder));
            } catch (RuntimeException failure) {
                log.warn("Evening reminder failed for chat {}: {}", chat, failure.getClass().getSimpleName());
            }
        }
    }

    private void deliverEvening(long chat, NotificationService.CookReminder reminder) {
        Integer messageId = null;
        try {
            var text = new StringBuilder(messages.getMessage("digest.evening")).append("\n");
            List<MessageEntity> mentions = new ArrayList<>();
            for (Member cook : reminder.cooks()) {
                if (!mentions.isEmpty()) {
                    text.append(", ");
                }
                String name = cook.getDisplayName().replace('@', '＠');
                mentions.add(MessageEntity.builder().type("text_link").offset(text.length()).length(name.length())
                        .url("tg://user?id=" + cook.getTelegramUserId()).build());
                text.append(name);
            }
            var sent = client.execute(SendMessage.builder().chatId(chat).text(text.toString()).entities(mentions).build());
            if (sent != null) {
                messageId = sent.getMessageId();
            }
        } catch (TelegramApiException failure) {
            log.warn("Evening reminder delivery failed for chat {}: {}", chat, failure.getClass().getSimpleName());
        } finally {
            notifications.finish(reminder.id(), messageId);
        }
    }

    @Scheduled(cron = "${bot.notifications.routine-cron:0 * * * * *}", zone = "Asia/Almaty")
    public void sendDueDigests() {
        sendDueDigests(LocalDateTime.now(ALMATY));
    }

    void sendDueDigests(LocalDateTime now) {
        for (var household : households.findAll()) {
            long chat = household.getTelegramChatId();
            if (!allowedChats.allows(chat)) continue;
            try {
                if (policy.isMorningTime(now)) {
                    deliverMorning(household, now);
                }
                notifications.night(household, now).ifPresent(id -> {
                    Integer messageId = null;
                    try {
                        messageId = sendText(chat, messages.getMessage("digest.night"));
                    } finally {
                        notifications.finish(id, messageId);
                    }
                    if (messageId != null) {
                        stickers.group(household.getId(), chat, AktosStickers.Event.NIGHT,
                                "night:" + now.toLocalDate(), new TelegramOutput(client));
                    }
                });
            } catch (RuntimeException failure) {
                log.warn("Routine reminder failed for chat {}: {}", chat, failure.getClass().getSimpleName());
            }
        }
    }

    private void deliverMorning(Household household, LocalDateTime now) {
        var date = now.toLocalDate();
        var due = deadlines.upcoming(household, date).stream()
                .map(deadline -> new NotificationService.DueDeadline(deadline.getId(), deadline.getTitle(),
                        countdown.daysLeft(date, deadline.getDayOfMonth())))
                .filter(deadline -> deadline.days() == 0 || deadline.days() == 1 || deadline.days() == 3)
                .toList();
        var reminders = notifications.morning(household, now, due);
        if (reminders.isEmpty()) return;
        Integer messageId = null;
        try {
            var lines = new ArrayList<String>();
            if (reminders.morningId() != null) {
                var cooks = schedules.effectiveCooks(household, date);
                lines.add(cooks.isEmpty() ? messages.getMessage("digest.morningNoCooking")
                        : messages.getMessage("digest.morning", cooks.stream()
                                .map(m -> m.getTelegramUsername() == null || m.getTelegramUsername().isBlank()
                                        ? m.getDisplayName() : "@" + m.getTelegramUsername())
                                .collect(Collectors.joining(", "))));
            }
            for (var delivery : reminders.deadlines()) {
                var deadline = delivery.deadline();
                String remaining = deadline.days() == 0 ? messages.getMessage("deadline.today")
                        : deadline.days() == 1 ? messages.getMessage("deadline.tomorrow")
                        : messages.getMessage("deadline.days", deadline.days());
                lines.add(messages.getMessage("deadline.reminder", deadline.title(), remaining));
            }
            messageId = sendText(household.getTelegramChatId(), String.join("\n", lines));
        } finally {
            notifications.finishMorning(household.getId(), date, reminders, messageId);
        }
    }

    private Integer sendText(long chat, String text) {
        try {
            var sent = client.execute(SendMessage.builder().chatId(chat).text(text).build());
            return sent == null ? null : sent.getMessageId();
        } catch (TelegramApiException failure) {
            log.warn("Routine reminder delivery failed for chat {}: {}", chat, failure.getClass().getSimpleName());
            return null;
        }
    }
}
