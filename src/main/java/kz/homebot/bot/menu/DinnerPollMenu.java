package kz.homebot.bot.menu;

import kz.homebot.bot.callback.CallbackRouter;
import kz.homebot.bot.interaction.SessionStore;
import kz.homebot.service.DinnerPollService;
import kz.homebot.service.DinnerPollService.Choice;
import kz.homebot.service.HouseholdSettingsService;
import kz.homebot.service.MessageService;
import org.springframework.stereotype.Component;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

@Component
public class DinnerPollMenu implements MainMenuHandler.Destination, CallbackRouter.Handler {
    private static final String KIND = "dinner";
    private final SessionStore sessions;
    private final MenuViews views;
    private final MainMenuHandler menus;
    private final DinnerPollService polls;
    private final HouseholdSettingsService settings;
    private final MessageService messages;

    public DinnerPollMenu(SessionStore sessions, MenuViews views, MainMenuHandler menus, DinnerPollService polls,
                          HouseholdSettingsService settings, MessageService messages) {
        this.sessions = sessions;
        this.views = views;
        this.menus = menus;
        this.polls = polls;
        this.settings = settings;
        this.messages = messages;
    }

    @Override public String kind() { return "d"; }
    @Override public boolean supports(String action) { return KIND.equals(action); }

    @Override
    public void open(String action, CallbackRouter.Call call) {
        var row = sessions.navigate(call.member(), call.message().getChatId(), KIND, "start", "{}");
        var time = settings.forHousehold(row.householdId()).dinnerTime();
        views.send(row, kind(), messages.getMessage("dinner.menu", time), List.of(
                new MenuViews.Button("dinner.create", "create"), new MenuViews.Button("menu.back", "back"),
                new MenuViews.Button("menu.home", "home")), call.output());
    }

    @Override
    public void handle(CallbackRouter.Call call) {
        String[] fields = call.data().split(":");
        if (fields.length == 2 && fields[0].matches("[0-9a-f]{32}")
                && fields[1].matches("YES|NO|UNSURE")) {
            vote(call, fields[0], Choice.valueOf(fields[1]));
            return;
        }
        var result = sessions.withButton(call, KIND, (row, action) -> switch (action) {
            case "create", "back", "home" -> sessions.advance(row, action, row.payload(), true);
            default -> null;
        });
        if (result.isEmpty()) {
            call.answer().send(messages.getMessage("v2.stale"));
            return;
        }
        var row = result.orElseThrow();
        switch (row.state()) {
            case "back" -> {
                call.answer().send(null);
                menus.submenu(call, "other", messages.getMessage("v2.empty"));
            }
            case "home" -> {
                call.answer().send(null);
                views.main(call.member(), row.chatId(), messages.getMessage("menu.title"), call.output());
            }
            default -> create(call, row.chatId());
        }
    }

    private void create(CallbackRouter.Call call, long chat) {
        var start = polls.start(call.member(), chat, Instant.now());
        String key = switch (start.status()) {
            case EXISTS -> "dinner.exists";
            case ENDED -> "dinner.ended";
            case FAILED -> "dinner.failed";
            case DENIED -> "v2.denied";
            case CREATED -> null;
        };
        call.answer().send(key == null ? null : messages.getMessage(key));
        if (key == null) {
            var sent = call.output().send(chat, summary(Map.of()), keyboard(start.token()));
            Integer messageId = sent == null ? null : sent.getMessageId();
            polls.announced(start.token(), messageId);
            if (messageId == null) {
                views.withMainButton(call.member(), chat, messages.getMessage("dinner.failed"), call.output());
            }
        }
    }

    private void vote(CallbackRouter.Call call, String token, Choice choice) {
        var message = call.message();
        var tally = polls.vote(call.member(), message.getChatId(), message.getMessageId(), token, choice, Instant.now());
        if (tally.isEmpty()) {
            call.answer().send(messages.getMessage("v2.stale"));
            return;
        }
        var result = tally.orElseThrow();
        call.answer().send(messages.getMessage(result.ended() ? "dinner.ended" : "dinner.recorded"));
        call.output().edit(message.getChatId(), message.getMessageId(), summary(result.counts())
                + (result.ended() ? "\n" + messages.getMessage("dinner.ended") : ""),
                result.ended() ? MenuViews.keyboard(List.of()) : keyboard(token));
    }

    private InlineKeyboardMarkup keyboard(String token) {
        return MenuViews.keyboard(Arrays.stream(Choice.values())
                .map(choice -> MenuViews.row(messages.getMessage("dinner." + choice.name()),
                        "v2:" + kind() + ":" + token + ":" + choice.name())).toList());
    }

    private String summary(Map<Choice, Integer> counts) {
        return messages.getMessage("dinner.question") + "\n" + messages.getMessage("dinner.summary",
                counts.getOrDefault(Choice.YES, 0), counts.getOrDefault(Choice.NO, 0), counts.getOrDefault(Choice.UNSURE, 0));
    }
}
