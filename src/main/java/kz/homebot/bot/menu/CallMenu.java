package kz.homebot.bot.menu;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import kz.homebot.bot.TelegramOutput;
import kz.homebot.bot.callback.CallbackRouter;
import kz.homebot.bot.interaction.InteractionSession;
import kz.homebot.bot.interaction.SessionStore;
import kz.homebot.domain.Member;
import kz.homebot.service.CallService;
import kz.homebot.service.CallService.CallType;
import kz.homebot.service.MessageService;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Locale;

@Component
public class CallMenu implements CallbackRouter.Handler, MainMenuHandler.Destination {
    private static final String KIND = "quickCall";
    private final SessionStore sessions;
    private final MenuViews views;
    private final MainMenuHandler main;
    private final CallService calls;
    private final CallAnnouncements announcements;
    private final MessageService messages;
    private final ObjectMapper json;

    public CallMenu(SessionStore sessions, MenuViews views, MainMenuHandler main, CallService calls,
                    CallAnnouncements announcements, MessageService messages, ObjectMapper json) {
        this.sessions = sessions;
        this.views = views;
        this.main = main;
        this.calls = calls;
        this.announcements = announcements;
        this.messages = messages;
        this.json = json;
    }

    @Override public String kind() { return "q"; }
    @Override public boolean supports(String action) { return java.util.List.of("meal", "tea", "store").contains(action); }

    @Override
    public void open(String action, CallbackRouter.Call call) {
        open(call, new Draft(CallType.valueOf(action.toUpperCase(Locale.ROOT)), null));
    }

    public void openMeal(CallbackRouter.Call call, long cookingEvent) {
        open(call, new Draft(CallType.MEAL, cookingEvent));
    }

    private void open(CallbackRouter.Call call, Draft draft) {
        var session = sessions.withOwned(call.member(), call.message().getChatId(), KIND, "preview", write(draft), row ->
                sessions.advance(row, row.version() == 0 ? "preview" : "resume", row.payload(), false));
        show(session, call.member(), call.output());
    }

    @Override
    public void handle(CallbackRouter.Call call) {
        if (call.data().endsWith(":confirm")) {
            confirm(call);
            return;
        }
        var next = sessions.withButton(call, KIND, (row, action) -> switch (action) {
            case "cancel", "back" -> sessions.advance(row, "closed", row.payload(), true);
            case "home" -> sessions.advance(row, "home", row.payload(), true);
            case "resume" -> "resume".equals(row.state()) ? sessions.advance(row, "preview", row.payload(), false) : null;
            default -> null;
        });
        if (next.isEmpty()) {
            call.answer().send(messages.getMessage("v2.stale"));
            return;
        }
        call.answer().send(null);
        var row = next.get();
        switch (row.state()) {
            case "closed" -> main.submenu(call, "calls", messages.getMessage("v2.empty"));
            case "home" -> views.main(call.member(), row.chatId(), messages.getMessage("menu.title"), call.output());
            default -> show(row, call.member(), call.output());
        }
    }

    private void confirm(CallbackRouter.Call call) {
        var result = sessions.withHouseholdConfirmation(call, KIND, (row, action) -> {
            if ("confirmed".equals(row.state())) {
                return new Submission(null, "call.sent");
            }
            if (!"preview".equals(row.state())) {
                return null;
            }
            var draft = read(row);
            return calls.create(call.member(), draft.type(), null, null, null, draft.cookingEvent(), row.id())
                    .map(event -> {
                        sessions.finish(row, Long.toString(event.id()));
                        return new Submission(event, "call.sent");
                    }).orElseGet(() -> new Submission(null, "call.limited"));
        });
        if (result.isEmpty()) {
            call.answer().send(messages.getMessage("v2.stale"));
            return;
        }
        var submitted = result.get();
        call.answer().send(messages.getMessage(submitted.feedback()));
        var event = submitted.event();
        if (event != null && event.messageId() == null && !announcements.send(event, call.output())) {
            call.output().send(event.chat(), messages.getMessage("call.pending"), null);
        }
    }

    private void show(InteractionSession row, Member member, TelegramOutput output) {
        Draft draft = read(row);
        var buttons = new ArrayList<MenuViews.Button>();
        String title;
        if ("resume".equals(row.state())) {
            title = messages.getMessage("call.savedDraft");
            buttons.add(new MenuViews.Button("menu.resume", "resume"));
        } else {
            String message = messages.getMessage("call." + draft.type().name().toLowerCase(Locale.ROOT), member.getDisplayName());
            title = message + "\n" + messages.getMessage("call.preview");
            buttons.add(new MenuViews.Button("call.send", "confirm"));
            buttons.add(new MenuViews.Button("menu.back", "back"));
        }
        buttons.add(new MenuViews.Button("menu.cancel", "cancel"));
        buttons.add(new MenuViews.Button("menu.home", "home"));
        views.send(row, kind(), title, buttons, output);
    }

    private Draft read(InteractionSession row) {
        try {
            return json.readValue(row.payload(), Draft.class);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Invalid call draft", failure);
        }
    }

    private String write(Draft draft) {
        try {
            return json.writeValueAsString(draft);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Could not save call draft", failure);
        }
    }

    private record Draft(CallType type, Long cookingEvent) {}
    private record Submission(CallService.Event event, String feedback) {}
}
