package kz.homebot.bot.menu;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import kz.homebot.bot.TelegramOutput;
import kz.homebot.bot.callback.CallbackRouter;
import kz.homebot.bot.interaction.InteractionReplyRouter;
import kz.homebot.bot.interaction.InteractionSession;
import kz.homebot.bot.interaction.SessionStore;
import kz.homebot.domain.Member;
import kz.homebot.service.CallService;
import kz.homebot.service.CallService.CallType;
import kz.homebot.service.CookingEventService;
import kz.homebot.service.MessageService;
import org.springframework.stereotype.Component;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.ForceReplyKeyboard;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

@Component
public class CallMenu implements CallbackRouter.Handler, InteractionReplyRouter.Handler, MainMenuHandler.Destination {
    private static final String KIND = "quickCall";
    private static final int RECIPIENT_PAGE_SIZE = 8;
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
    @Override public String replyKind() { return KIND; }
    @Override public boolean supports(String action) {
        return List.of("meal", "tea", "store", "play", "guests", "urgent").contains(action);
    }

    @Override
    public void open(String action, CallbackRouter.Call call) {
        open(call, new Draft(CallType.valueOf(action.toUpperCase(Locale.ROOT)), null, null, null, null));
    }

    public void openMeal(CallbackRouter.Call call, long cookingEvent) {
        open(call, new Draft(CallType.MEAL, cookingEvent, null, null, null));
    }

    private void open(CallbackRouter.Call call, Draft draft) {
        String initial = firstStep(draft.type());
        var session = sessions.withOwned(call.member(), call.message().getChatId(), KIND, initial, write(draft), row -> {
            String step = row.version() == 0 ? initial
                    : row.state().startsWith("resume:") ? row.state() : "resume:" + row.state();
            return sessions.advance(row, step, row.payload(), false);
        });
        show(session, call.member(), call.output());
    }

    @Override
    public void handle(CallbackRouter.Call call) {
        if (call.data().endsWith(":confirm")) {
            confirm(call);
            return;
        }
        var next = sessions.withButton(call, KIND, (row, action) -> navigate(row, action, call.member()));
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

    private InteractionSession navigate(InteractionSession row, String action, Member member) {
        Draft draft = read(row);
        if ("cancel".equals(action) || "home".equals(action)) {
            return sessions.advance(row, "home".equals(action) ? "home" : "closed", row.payload(), true);
        }
        if ("resume".equals(action) && row.state().startsWith("resume:")) {
            return sessions.advance(row, row.state().substring(7), row.payload(), false);
        }
        if ("back".equals(action)) {
            String first = firstStep(draft.type());
            String earlier = "guestNote".equals(row.state()) ? "preview"
                    : row.state().equals(first) || "preview".equals(first) ? "closed" : first;
            return sessions.advance(row, earlier, row.payload(), "closed".equals(earlier));
        }
        if ("retry".equals(action) && isInput(row.state())) {
            return sessions.advance(row, row.state(), row.payload(), false);
        }
        if ("urgent".equals(row.state())) {
            var candidates = calls.candidates(member);
            if ("all".equals(action) && !candidates.isEmpty()) {
                var recipients = candidates.stream().map(CallService.Recipient::id).toList();
                return move(row, "urgent", draft.urgentSelection(recipients, draft.page(), draft.privateRequested()));
            }
            if ("next".equals(action) && !draft.recipients().isEmpty()) {
                return sessions.advance(row, "preview", row.payload(), false);
            }
            if (action.matches("page:[0-9]{1,6}")) {
                int page = Integer.parseInt(action.substring(5));
                if (page * RECIPIENT_PAGE_SIZE < candidates.size()) {
                    return move(row, "urgent", draft.urgentSelection(draft.recipients(), page, draft.privateRequested()));
                }
            }
            if (action.matches("pick:[0-9a-z]{1,13}")) {
                long id = Long.parseLong(action.substring(5), 36);
                if (candidates.stream().anyMatch(candidate -> candidate.id() == id)) {
                    var selected = new ArrayList<>(draft.recipients());
                    if (!selected.remove(Long.valueOf(id))) {
                        selected.add(id);
                    }
                    return move(row, "urgent", draft.urgentSelection(selected, draft.page(), draft.privateRequested()));
                }
            }
            return null;
        }
        if ("preview".equals(row.state()) && draft.type() == CallType.URGENT && "private".equals(action)) {
            return move(row, "preview", draft.urgentSelection(draft.recipients(), draft.page(), !draft.privateRequested()));
        }
        if ("play".equals(row.state())) {
            if (List.of("fifa", "movie", "walk").contains(action)) {
                return move(row, "preview", draft.withChoice(messages.getMessage("call.activity." + action), null));
            }
            if ("customPlay".equals(action)) {
                return sessions.advance(row, action, row.payload(), false);
            }
        }
        if ("guests".equals(row.state())) {
            if (List.of("now", "hour", "evening").contains(action)) {
                Instant arrival = switch (action) {
                    case "now" -> Instant.now();
                    case "hour" -> Instant.now().plusSeconds(3_600);
                    default -> nextTime(LocalTime.of(19, 0));
                };
                return move(row, "preview", draft.withChoice(messages.getMessage("call.arrival." + action), arrival));
            }
            if ("customArrival".equals(action)) {
                return sessions.advance(row, action, row.payload(), false);
            }
        }
        if ("preview".equals(row.state()) && draft.type() == CallType.GUESTS && "guestNote".equals(action)) {
            return sessions.advance(row, action, row.payload(), false);
        }
        return null;
    }

    @Override
    public void reply(InteractionSession expected, Member member, Message message, TelegramOutput output) {
        var next = sessions.withReply(expected, row -> {
            if (!isInput(row.state())) {
                return null;
            }
            Draft draft = read(row);
            String input = message.getText() == null ? "" : message.getText().strip();
            if (input.isEmpty() || input.chars().anyMatch(Character::isISOControl)) {
                return row;
            }
            return switch (row.state()) {
                case "customPlay" -> input.length() > 60 ? row : move(row, "preview", draft.withChoice(input, null));
                case "customArrival" -> !input.matches("(?:[01][0-9]|2[0-3]):[0-5][0-9]") ? row
                        : move(row, "preview", draft.withChoice(input, nextTime(LocalTime.parse(input))));
                case "guestNote" -> input.length() > 200 ? row
                        : move(row, "preview", new Draft(draft.type(), draft.cookingEvent(), draft.choice(), input, draft.arrival()));
                default -> null;
            };
        });
        if (next.isEmpty()) {
            output.send(expected.chatId(), messages.getMessage("v2.promptExpired"), null);
        } else if (next.get().version() == expected.version()) {
            output.send(expected.chatId(), messages.getMessage("call.input." + expected.state()), null);
        } else {
            show(next.get(), member, output);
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
            var created = draft.type() == CallType.URGENT
                    ? calls.createUrgent(call.member(), draft.recipients(), draft.privateRequested(), row.id())
                    : calls.create(call.member(), draft.type(), draft.choice(), draft.note(), draft.arrival(),
                            draft.cookingEvent(), row.id());
            return created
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
        if (row.state().startsWith("resume:")) {
            title = messages.getMessage("call.savedDraft");
            buttons.add(new MenuViews.Button("menu.resume", "resume"));
        } else if ("play".equals(row.state())) {
            title = messages.getMessage("call.pickActivity");
            for (String activity : List.of("fifa", "movie", "walk")) {
                buttons.add(new MenuViews.Button("call.activity." + activity, activity));
            }
            buttons.add(new MenuViews.Button("call.custom", "customPlay"));
        } else if ("guests".equals(row.state())) {
            title = messages.getMessage("call.pickArrival");
            for (String option : List.of("now", "hour", "evening")) {
                buttons.add(new MenuViews.Button("call.arrival." + option, option));
            }
            buttons.add(new MenuViews.Button("call.custom", "customArrival"));
        } else if (isInput(row.state())) {
            title = messages.getMessage(draft.type() == CallType.PLAY ? "menu.play" : "menu.guests");
            buttons.add(new MenuViews.Button("v2.retry", "retry"));
        } else if ("urgent".equals(row.state())) {
            title = messages.getMessage("call.urgent.pick");
            var candidates = calls.candidates(member);
            if (candidates.isEmpty()) {
                title += "\n" + messages.getMessage("v2.empty");
            } else {
                int start = draft.page() * RECIPIENT_PAGE_SIZE;
                int end = Math.min(start + RECIPIENT_PAGE_SIZE, candidates.size());
                for (int i = start; i < end; i++) {
                    var candidate = candidates.get(i);
                    buttons.add(new MenuViews.Button(draft.recipients().contains(candidate.id()) ? "cooking.selected" : "menu.value",
                            "pick:" + Long.toString(candidate.id(), 36), candidate.name()));
                }
                buttons.add(new MenuViews.Button("call.urgent.all", "all"));
                if (draft.page() > 0) {
                    buttons.add(new MenuViews.Button("catalog.previous", "page:" + (draft.page() - 1)));
                }
                if (end < candidates.size()) {
                    buttons.add(new MenuViews.Button("catalog.next", "page:" + (draft.page() + 1)));
                }
                if (!draft.recipients().isEmpty()) {
                    buttons.add(new MenuViews.Button("call.urgent.next", "next"));
                }
            }
        } else {
            String message = messages.getMessage("call." + draft.type().name().toLowerCase(Locale.ROOT),
                    member.getDisplayName(), draft.choice());
            if (draft.note() != null) {
                message += "\n" + messages.getMessage("call.note", draft.note());
            }
            if (draft.type() == CallType.URGENT) {
                message = announcements.urgentText(member.getDisplayName(), calls.selected(member, draft.recipients()), true);
                buttons.add(new MenuViews.Button("call.urgent.private", "private",
                        messages.getMessage(draft.privateRequested() ? "settings.on" : "settings.off")));
            }
            title = message + "\n" + messages.getMessage("call.preview");
            buttons.add(new MenuViews.Button("call.send", "confirm"));
            if (draft.type() == CallType.GUESTS) {
                buttons.add(new MenuViews.Button("call.addNote", "guestNote"));
            }
        }
        if (!row.state().startsWith("resume:")) {
            buttons.add(new MenuViews.Button("menu.back", "back"));
        }
        buttons.add(new MenuViews.Button("menu.cancel", "cancel"));
        buttons.add(new MenuViews.Button("menu.home", "home"));
        views.send(row, kind(), title, buttons, output);
        if (isInput(row.state())) {
            var sent = output.send(row.chatId(), messages.getMessage("call.input." + row.state()),
                    ForceReplyKeyboard.builder().forceReply(true).build());
            if (sent != null && sent.getMessageId() != null) {
                sessions.bindPrompt(row, sent.getMessageId());
            }
        }
    }

    private static String firstStep(CallType type) {
        return switch (type) {
            case PLAY -> "play";
            case GUESTS -> "guests";
            case URGENT -> "urgent";
            default -> "preview";
        };
    }

    private static boolean isInput(String step) {
        return List.of("customPlay", "customArrival", "guestNote").contains(step);
    }

    private static Instant nextTime(LocalTime time) {
        var now = ZonedDateTime.now(CookingEventService.ZONE);
        var proposed = now.toLocalDate().atTime(time).atZone(CookingEventService.ZONE);
        return (proposed.isBefore(now) ? proposed.plusDays(1) : proposed).toInstant();
    }

    private InteractionSession move(InteractionSession row, String step, Draft draft) {
        return sessions.advance(row, step, write(draft), false);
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

    private record Draft(CallType type, Long cookingEvent, String choice, String note, Instant arrival,
                         List<Long> recipients, int page, boolean privateRequested) {
        private Draft {
            recipients = recipients == null ? List.of() : List.copyOf(recipients);
        }

        Draft(CallType type, Long cookingEvent, String choice, String note, Instant arrival) {
            this(type, cookingEvent, choice, note, arrival, List.of(), 0, false);
        }

        Draft withChoice(String choice, Instant arrival) {
            return new Draft(type, cookingEvent, choice, note, arrival);
        }

        Draft urgentSelection(List<Long> recipients, int page, boolean privateRequested) {
            return new Draft(type, cookingEvent, choice, note, arrival, recipients, page, privateRequested);
        }
    }
    private record Submission(CallService.Event event, String feedback) {}
}
