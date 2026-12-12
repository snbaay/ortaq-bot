package kz.homebot.bot.menu;

import kz.homebot.bot.AktosStickers;
import kz.homebot.bot.TelegramOutput;
import kz.homebot.bot.callback.CallbackRouter;
import kz.homebot.config.AllowedChats;
import kz.homebot.service.CallService;
import kz.homebot.service.CallService.CallType;
import kz.homebot.service.CallService.Event;
import kz.homebot.service.CallService.Reply;
import kz.homebot.service.CallService.Status;
import kz.homebot.service.CookingEventService;
import kz.homebot.service.MessageService;
import kz.homebot.service.NotificationService;
import kz.homebot.service.PrivateAlertService;
import org.springframework.stereotype.Component;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.buttons.InlineKeyboardRow;

import java.util.ArrayList;
import java.time.LocalTime;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;

@Component
public class CallAnnouncements implements CallbackRouter.Handler {
    private final CallService calls;
    private final AllowedChats allowedChats;
    private final MessageService messages;
    private final StoreNeedsMenu storeNeeds;
    private final PrivateAlertService privateAlerts;
    private final NotificationService notifications;
    private final AktosStickers stickers;

    public CallAnnouncements(CallService calls, AllowedChats allowedChats, MessageService messages,
                             StoreNeedsMenu storeNeeds, PrivateAlertService privateAlerts, NotificationService notifications,
                             AktosStickers stickers) {
        this.calls = calls;
        this.allowedChats = allowedChats;
        this.messages = messages;
        this.storeNeeds = storeNeeds;
        this.privateAlerts = privateAlerts;
        this.notifications = notifications;
        this.stickers = stickers;
    }

    @Override public String kind() { return "s"; }

    @Override
    public void handle(CallbackRouter.Call call) {
        String[] data = call.data().split(":", -1);
        if (data.length != 2 || !data[0].matches("[0-9a-f]{32}")) {
            call.answer().send(messages.getMessage("v2.stale"));
            return;
        }
        long chat = call.message().getChatId();
        int messageId = call.message().getMessageId();
        if ("need".equals(data[1]) || "list".equals(data[1])) {
            storeNeeds.fromAnnouncement(call, data[0], messageId, "need".equals(data[1]));
            return;
        }
        if ("discuss".equals(data[1])) {
            boolean open = calls.withOpenCall(call.member(), chat, data[0], messageId, CallType.GUESTS,
                    event -> event).isPresent();
            call.answer().send(open ? null : messages.getMessage("call.ended"));
            if (open) {
                call.output().send(chat, messages.getMessage("call.discussPrompt"), null);
            }
            return;
        }
        Optional<Event> updated;
        if ("close".equals(data[1])) {
            updated = calls.close(call.member(), chat, data[0], messageId);
        } else {
            Reply choice;
            try {
                choice = Reply.valueOf(data[1].toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException invalid) {
                call.answer().send(messages.getMessage("v2.stale"));
                return;
            }
            updated = calls.respond(call.member(), chat, data[0], messageId, choice);
        }
        if (updated.isEmpty()) {
            call.answer().send(messages.getMessage("v2.denied"));
            return;
        }
        var event = updated.get();
        call.answer().send(messages.getMessage(event.status() == Status.OPEN ? "call.voted" : "call.ended"));
        call.output().edit(chat, messageId, text(event), keyboard(event));
    }

    public boolean send(Event event, TelegramOutput output) {
        if (!allowedChats.allows(event.chat()) || !calls.claimAnnouncement(event.id())) {
            return false;
        }
        var sent = output.send(event.chat(), text(event), keyboard(event));
        if (sent == null || sent.getMessageId() == null) {
            return false;
        }
        calls.announced(event.id(), sent.getMessageId());
        for (var target : privateAlerts.targets(event, LocalTime.now(CookingEventService.ZONE))) {
            notifications.privateUrgent(event, target).ifPresent(delivery -> {
                var dm = output.send(target.chat(), messages.getMessage("call.urgent", safeName(event.initiator())), null);
                notifications.finish(delivery, dm == null ? null : dm.getMessageId());
            });
        }
        stickers.announcement(event.householdId(), event.chat(), event.id(), event.type(), output);
        return true;
    }

    public void retry(TelegramOutput output) {
        calls.dueAnnouncements().forEach(event -> send(event, output));
    }

    private String text(Event event) {
        String key = "call." + event.type().name().toLowerCase(Locale.ROOT);
        String header = event.type() == CallType.URGENT ? urgentText(event.initiator(), calls.recipients(event), false)
                : messages.getMessage(key, event.initiator(), event.choice(), event.note());
        if (event.note() != null) {
            header += "\n" + messages.getMessage("call.note", event.note());
        }
        var counts = calls.responses(event);
        String summary = event.type().replies().stream().filter(counts::containsKey)
                .map(choice -> messages.getMessage("call.count", replyLabel(event.type(), choice), counts.get(choice)))
                .collect(Collectors.joining(" · "));
        return header + (summary.isEmpty() ? "" : "\n" + summary)
                + (event.status() == Status.OPEN ? "" : "\n" + messages.getMessage("call.ended"));
    }

    String urgentText(String sender, List<CallService.Recipient> recipients, boolean preview) {
        String names = recipients.stream().map(target -> target.hasUsername()
                ? (preview ? "＠" : "@") + target.username() : safeName(target.name())).collect(Collectors.joining(", "));
        String header = messages.getMessage("call.urgent", safeName(sender)) + "\n" + names;
        if (!recipients.isEmpty() && recipients.stream().noneMatch(CallService.Recipient::hasUsername)) {
            header += "\n" + messages.getMessage("call.urgent.noMentions");
        }
        return header;
    }

    private static String safeName(String name) {
        return name.replace('@', '＠');
    }

    private InlineKeyboardMarkup keyboard(Event event) {
        var buttons = new ArrayList<InlineKeyboardRow>();
        if (event.status() == Status.OPEN) {
            if (event.type() == CallType.STORE) {
                buttons.add(button(event, messages.getMessage("call.store.need"), "need"));
                buttons.add(button(event, messages.getMessage("call.store.list"), "list"));
            }
            for (Reply reply : event.type().replies()) {
                buttons.add(button(event, replyLabel(event.type(), reply), reply.name().toLowerCase(Locale.ROOT)));
            }
            if (event.type() == CallType.GUESTS) {
                buttons.add(button(event, messages.getMessage("call.discuss"), "discuss"));
            }
            buttons.add(button(event, messages.getMessage("call.close"), "close"));
        }
        return MenuViews.keyboard(buttons);
    }

    private InlineKeyboardRow button(Event event, String caption, String action) {
        return MenuViews.row(caption, "v2:s:" + event.token() + ":" + action);
    }

    private String replyLabel(CallType type, Reply reply) {
        String suffix = reply.name().toLowerCase(Locale.ROOT);
        return messages.getMessage(type == CallType.PLAY ? "call.play." + suffix : "call.reply." + suffix);
    }
}
