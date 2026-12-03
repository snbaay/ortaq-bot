package kz.homebot.bot.menu;

import kz.homebot.bot.TelegramOutput;
import kz.homebot.bot.callback.CallbackRouter;
import kz.homebot.bot.interaction.InteractionReplyRouter;
import kz.homebot.bot.interaction.InteractionSession;
import kz.homebot.bot.interaction.SessionStore;
import kz.homebot.domain.Member;
import kz.homebot.service.HouseholdSettingsService;
import kz.homebot.service.MessageService;
import org.springframework.stereotype.Component;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.ForceReplyKeyboard;

import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

@Component
public class EveningReminderMenu implements CallbackRouter.Handler, InteractionReplyRouter.Handler, MainMenuHandler.Destination {
    private static final String KIND = "eveningSettings";
    private final SessionStore sessions;
    private final MenuViews views;
    private final MainMenuHandler main;
    private final HouseholdSettingsService settings;
    private final MessageService messages;

    public EveningReminderMenu(SessionStore sessions, MenuViews views, MainMenuHandler main,
                               HouseholdSettingsService settings, MessageService messages) {
        this.sessions = sessions;
        this.views = views;
        this.main = main;
        this.settings = settings;
        this.messages = messages;
    }

    @Override public String kind() { return "e"; }
    @Override public String replyKind() { return KIND; }
    @Override public boolean supports(String action) { return "evening".equals(action); }

    @Override
    public void open(String action, CallbackRouter.Call call) {
        var session = sessions.navigate(call.member(), call.message().getChatId(), KIND, "show", "{}");
        show(session, call.member(), call.output());
    }

    @Override
    public void handle(CallbackRouter.Call call) {
        var result = sessions.withButton(call, KIND, (row, action) -> navigate(row, action, call.member()));
        if (result.isEmpty()) {
            call.answer().send(messages.getMessage("v2.stale"));
            return;
        }
        call.answer().send(null);
        var next = result.get();
        switch (next.state()) {
            case "closed" -> main.submenu(call, "settings", messages.getMessage("v2.empty"));
            case "home" -> views.main(call.member(), next.chatId(), messages.getMessage("menu.title"), call.output());
            default -> show(next, call.member(), call.output());
        }
    }

    private InteractionSession navigate(InteractionSession row, String action, Member actor) {
        if ("home".equals(action) || "cancel".equals(action) || "back".equals(action) && "show".equals(row.state())) {
            return sessions.advance(row, "home".equals(action) ? "home" : "closed", "{}", true);
        }
        if ("back".equals(action) && "time".equals(row.state())) {
            return sessions.advance(row, "show", "{}", false);
        }
        if (!settings.forHousehold(row.householdId()).managedBy(actor)) {
            return null;
        }
        if ("time".equals(action) && "show".equals(row.state()) || "retry".equals(action) && "time".equals(row.state())) {
            return sessions.advance(row, "time", "{}", false);
        }
        if ("show".equals(row.state()) && List.of("on", "off").contains(action)
                && settings.updateEvening(actor, "on".equals(action), null)) {
            return sessions.advance(row, "show", "{}", false);
        }
        return null;
    }

    @Override
    public void reply(InteractionSession expected, Member member, Message message, TelegramOutput output) {
        LocalTime time = parseTime(message.getText());
        var result = sessions.withReply(expected, row -> {
            if (!"time".equals(row.state())) {
                return null;
            }
            if (time == null) {
                return row;
            }
            return settings.updateEvening(member, null, time) ? sessions.advance(row, "show", "{}", false) : null;
        });
        if (result.isEmpty()) {
            output.send(expected.chatId(), messages.getMessage("v2.promptExpired"), null);
        } else if (result.get().version() == expected.version()) {
            output.send(expected.chatId(), messages.getMessage("settings.eveningPrompt"), null);
        } else {
            show(result.get(), member, output);
        }
    }

    private void show(InteractionSession session, Member actor, TelegramOutput output) {
        var policy = settings.forHousehold(session.householdId());
        var options = new ArrayList<MenuViews.Button>();
        if (policy.managedBy(actor)) {
            if ("time".equals(session.state())) {
                options.add(new MenuViews.Button("v2.retry", "retry"));
            } else {
                options.add(new MenuViews.Button(policy.eveningEnabled() ? "settings.turnOff" : "settings.turnOn",
                        policy.eveningEnabled() ? "off" : "on"));
                options.add(new MenuViews.Button("settings.editTime", "time"));
            }
        }
        options.add(new MenuViews.Button("menu.back", "back"));
        options.add(new MenuViews.Button("menu.cancel", "cancel"));
        options.add(new MenuViews.Button("menu.home", "home"));
        String active = messages.getMessage(policy.eveningEnabled() ? "settings.on" : "settings.off");
        views.send(session, kind(), messages.getMessage("settings.eveningSummary", active, policy.eveningTime()), options, output);
        if ("time".equals(session.state()) && policy.managedBy(actor)) {
            var sent = output.send(session.chatId(), messages.getMessage("settings.eveningPrompt"),
                    ForceReplyKeyboard.builder().forceReply(true).build());
            if (sent != null && sent.getMessageId() != null) {
                sessions.bindPrompt(session, sent.getMessageId());
            }
        }
    }

    private static LocalTime parseTime(String input) {
        String text = input == null ? "" : input.strip();
        if (!text.matches("(?:1[7-9]|20):[0-5][0-9]|21:00")) {
            return null;
        }
        return LocalTime.parse(text);
    }
}
