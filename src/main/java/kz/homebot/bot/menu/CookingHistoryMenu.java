package kz.homebot.bot.menu;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import kz.homebot.bot.TelegramOutput;
import kz.homebot.bot.callback.CallbackRouter;
import kz.homebot.bot.interaction.InteractionReplyRouter;
import kz.homebot.bot.interaction.InteractionSession;
import kz.homebot.bot.interaction.SessionStore;
import kz.homebot.domain.Member;
import kz.homebot.service.CookingEventService;
import kz.homebot.service.CookingEventService.Cook;
import kz.homebot.service.CookingEventService.Event;
import kz.homebot.service.MessageService;
import org.springframework.stereotype.Component;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.ForceReplyKeyboard;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

@Component
public class CookingHistoryMenu implements CallbackRouter.Handler, InteractionReplyRouter.Handler, MainMenuHandler.Destination {
    private static final String KIND = "cookHistory";
    private static final int PAGE_SIZE = 6;
    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm")
            .withZone(CookingEventService.ZONE);

    private final SessionStore sessions;
    private final MenuViews views;
    private final MainMenuHandler main;
    private final CookingMenu cooking;
    private final CookingEventService events;
    private final MessageService messages;
    private final ObjectMapper json;

    public CookingHistoryMenu(SessionStore sessions, MenuViews views, MainMenuHandler main, CookingMenu cooking,
                              CookingEventService events, MessageService messages, ObjectMapper json) {
        this.sessions = sessions;
        this.views = views;
        this.main = main;
        this.cooking = cooking;
        this.events = events;
        this.messages = messages;
        this.json = json;
    }

    @Override public String kind() { return "h"; }
    @Override public String replyKind() { return KIND; }
    @Override public boolean supports(String action) { return "cookHistory".equals(action); }

    @Override
    public void open(String action, CallbackRouter.Call call) {
        var initial = new Draft(0, 0, 0, List.of(), 0, 0, null);
        var row = sessions.withOwned(call.member(), call.message().getChatId(), KIND, "list", write(initial), current -> {
            if (List.of("select", "reason", "review", "resume").contains(current.state())) {
                return sessions.advance(current, "resume", current.payload(), false);
            }
            return sessions.advance(current, "list", write(initial), false);
        });
        show(row, call.member(), call.output());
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
            case "closed" -> main.submenu(call, "cook", messages.getMessage("v2.empty"));
            case "extra" -> cooking.openExtraReady(call.member(), row.chatId(), call.output());
            case "home" -> views.main(call.member(), row.chatId(), messages.getMessage("menu.title"), call.output());
            default -> show(row, call.member(), call.output());
        }
    }

    private InteractionSession navigate(InteractionSession row, String action, Member member) {
        var draft = read(row);
        if ("home".equals(action)) {
            return sessions.advance(row, "home", row.payload(), true);
        }
        if ("cancel".equals(action) || "back".equals(action) && "list".equals(row.state())) {
            return sessions.advance(row, "closed", row.payload(), true);
        }
        if ("back".equals(action)) {
            return sessions.advance(row, switch (row.state()) {
                case "detail" -> "list";
                case "select", "resume" -> "detail";
                case "reason", "review" -> "select";
                default -> "list";
            }, row.payload(), false);
        }
        if ("list".equals(row.state())) {
            if ("extra".equals(action) && events.nextOccasion(member, LocalDate.now(CookingEventService.ZONE)) > 0) {
                return sessions.advance(row, "extra", row.payload(), true);
            }
            if (action.matches("history:[0-9]{1,6}")) {
                int page = Integer.parseInt(action.substring(8));
                if (page == 0 || !events.history(member, page * PAGE_SIZE, 1).isEmpty()) {
                    return move(row, "list", new Draft(page, 0, 0, List.of(), 0, 0, null));
                }
            }
            if (action.matches("event:[0-9a-z]{1,13}")) {
                long id = Long.parseLong(action.substring(6), 36);
                return events.find(member, id).map(event -> move(row, "detail",
                        new Draft(draft.historyPage(), id, event.version(), List.of(), 0, 0, null))).orElse(null);
            }
            return null;
        }
        var event = events.find(member, draft.event()).orElse(null);
        if (event == null) {
            return null;
        }
        if ("detail".equals(row.state()) && action.matches("audit:[0-9]{1,6}")) {
            int auditPage = Integer.parseInt(action.substring(6));
            return auditPage < event.corrections().size() ? move(row, "detail",
                    new Draft(draft.historyPage(), event.id(), event.version(), List.of(), 0, auditPage, null)) : null;
        }
        if (!events.canCorrect(member, event)) {
            return null;
        }
        if ("detail".equals(row.state()) && "correct".equals(action)) {
            return move(row, "select", new Draft(draft.historyPage(), event.id(), event.version(),
                    event.actual().stream().map(Cook::id).toList(), 0, 0, null));
        }
        if ("resume".equals(row.state()) && "resume".equals(action)) {
            return sessions.advance(row, "select", row.payload(), false);
        }
        if ("reason".equals(row.state()) && "retry".equals(action)) {
            return sessions.advance(row, "reason", row.payload(), false);
        }
        if (!"select".equals(row.state())) {
            return null;
        }
        if ("reason".equals(action) && !draft.cooks().isEmpty()) {
            return sessions.advance(row, "reason", row.payload(), false);
        }
        var candidates = events.candidates(member);
        if (action.matches("page:[0-9]{1,6}")) {
            int page = Integer.parseInt(action.substring(5));
            return page * 8 < candidates.size() ? move(row, "select", draft.selection(draft.cooks(), page)) : null;
        }
        if (action.matches("pick:[0-9a-z]{1,13}")) {
            long id = Long.parseLong(action.substring(5), 36);
            if (candidates.stream().anyMatch(cook -> cook.id() == id)) {
                var cooks = new ArrayList<>(draft.cooks());
                if (!cooks.remove(Long.valueOf(id))) {
                    cooks.add(id);
                }
                return move(row, "select", draft.selection(cooks, draft.peoplePage()));
            }
        }
        return null;
    }

    private void confirm(CallbackRouter.Call call) {
        var result = sessions.withHouseholdConfirmation(call, KIND, (row, action) -> {
            if ("confirmed".equals(row.state())) {
                return events.find(call.member(), Long.parseLong(row.payload())).orElse(null);
            }
            if (!"review".equals(row.state())) {
                return null;
            }
            var draft = read(row);
            return events.correct(call.member(), draft.event(), draft.version(), draft.cooks(), draft.reason(), row.id())
                    .map(event -> {
                        sessions.finish(row, Long.toString(event.id()));
                        return event;
                    }).orElse(null);
        });
        if (result.isEmpty()) {
            call.answer().send(messages.getMessage("v2.stale"));
        } else {
            call.answer().send(messages.getMessage("cooking.corrected"));
            var event = result.get();
            call.output().send(call.message().getChatId(), detail(event, event.corrections().size() - 1), null);
        }
    }

    @Override
    public void reply(InteractionSession expected, Member member, Message message, TelegramOutput output) {
        String reason;
        try {
            reason = CookingEventService.shortText(message.getText(), true);
        } catch (IllegalArgumentException invalid) {
            output.send(expected.chatId(), messages.getMessage("cooking.badNote", CookingEventService.TEXT_LIMIT), null);
            return;
        }
        var next = sessions.withReply(expected, row -> {
            if (!"reason".equals(row.state())) {
                return null;
            }
            var draft = read(row);
            return move(row, "review", new Draft(draft.historyPage(), draft.event(), draft.version(), draft.cooks(),
                    draft.peoplePage(), draft.audit(), reason));
        });
        if (next.isPresent()) {
            show(next.get(), member, output);
        } else {
            output.send(expected.chatId(), messages.getMessage("v2.promptExpired"), null);
        }
    }

    private void show(InteractionSession row, Member member, TelegramOutput output) {
        var draft = read(row);
        var buttons = new ArrayList<MenuViews.Button>();
        String text = messages.getMessage("menu.cookHistory");
        if ("list".equals(row.state())) {
            var page = events.history(member, draft.historyPage() * PAGE_SIZE, PAGE_SIZE + 1);
            if (page.isEmpty()) {
                text += "\n" + messages.getMessage("v2.empty");
            }
            for (Event event : page.stream().limit(PAGE_SIZE).toList()) {
                buttons.add(new MenuViews.Button("cooking.historyRow", "event:" + Long.toString(event.id(), 36),
                        TIMESTAMP.format(event.confirmedAt()), event.occasion()));
            }
            pages(buttons, "history:", draft.historyPage(), page.size() > PAGE_SIZE);
            if (events.nextOccasion(member, LocalDate.now(CookingEventService.ZONE)) > 0) {
                buttons.add(new MenuViews.Button("cooking.extraReady", "extra"));
            }
        } else {
            var event = events.find(member, draft.event()).orElse(null);
            if (event == null) {
                output.send(row.chatId(), messages.getMessage("v2.empty"), null);
                return;
            }
            switch (row.state()) {
                case "detail" -> {
                    text = detail(event, draft.audit());
                    if (!event.corrections().isEmpty()) {
                        pages(buttons, "audit:", draft.audit(), draft.audit() + 1 < event.corrections().size());
                    }
                    if (events.canCorrect(member, event)) {
                        buttons.add(new MenuViews.Button("purchase.correct", "correct"));
                    }
                }
                case "resume" -> buttons.add(new MenuViews.Button("menu.resume", "resume"));
                case "select" -> {
                    var candidates = events.candidates(member);
                    CookingMenu.addCookButtons(buttons, draft.cooks(), draft.peoplePage(), candidates);
                    text = messages.getMessage("cooking.pickActual") + "\n" + comparison(event, draft, candidates);
                    if (!draft.cooks().isEmpty() && !event.actual().stream().map(Cook::id).toList()
                            .equals(candidates.stream().map(Cook::id).filter(draft.cooks()::contains).toList())) {
                        buttons.add(new MenuViews.Button("cooking.reasonButton", "reason"));
                    }
                }
                case "reason" -> buttons.add(new MenuViews.Button("v2.retry", "retry"));
                case "review" -> {
                    text = comparison(event, draft, events.candidates(member)) + "\n"
                            + messages.getMessage("cooking.reason", draft.reason());
                    buttons.add(new MenuViews.Button("menu.confirm", "confirm"));
                }
                default -> throw new IllegalStateException("Unexpected cooking history step");
            }
        }
        buttons.add(new MenuViews.Button("menu.back", "back"));
        buttons.add(new MenuViews.Button("menu.cancel", "cancel"));
        buttons.add(new MenuViews.Button("menu.home", "home"));
        views.send(row, kind(), text, buttons, output);
        if ("reason".equals(row.state())) {
            var sent = output.send(row.chatId(), messages.getMessage("cooking.reasonPrompt"),
                    ForceReplyKeyboard.builder().forceReply(true).build());
            if (sent != null && sent.getMessageId() != null) {
                sessions.bindPrompt(row, sent.getMessageId());
            }
        }
    }

    private String detail(Event event, int audit) {
        String text = messages.getMessage("cooking.historyRow", TIMESTAMP.format(event.confirmedAt()), event.occasion())
                + "\n" + messages.getMessage("cooking.scheduled", cooking.names(event.scheduled()))
                + "\n" + messages.getMessage("cooking.actual", cooking.names(event.actual()));
        if (event.note() != null) {
            text += "\n" + messages.getMessage("cooking.note", event.note());
        }
        if (audit >= 0 && audit < event.corrections().size()) {
            var item = event.corrections().get(audit);
            text += "\n\n" + messages.getMessage("cooking.audit", audit + 1, event.corrections().size(),
                    TIMESTAMP.format(item.editedAt()), cooking.names(item.before()), cooking.names(item.after()), item.reason());
        }
        return text;
    }

    private String comparison(Event event, Draft draft, List<Cook> candidates) {
        return messages.getMessage("cooking.comparison", cooking.names(event.actual()),
                cooking.names(candidates.stream().filter(cook -> draft.cooks().contains(cook.id())).toList()));
    }

    private static void pages(List<MenuViews.Button> buttons, String prefix, int page, boolean more) {
        if (page > 0) {
            buttons.add(new MenuViews.Button("catalog.previous", prefix + (page - 1)));
        }
        if (more) {
            buttons.add(new MenuViews.Button("catalog.next", prefix + (page + 1)));
        }
    }

    private InteractionSession move(InteractionSession row, String state, Draft draft) {
        return sessions.advance(row, state, write(draft), false);
    }

    private Draft read(InteractionSession row) {
        try {
            return json.readValue(row.payload(), Draft.class);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Invalid cooking history draft", failure);
        }
    }

    private String write(Draft draft) {
        try {
            return json.writeValueAsString(draft);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Could not save cooking history draft", failure);
        }
    }

    private record Draft(int historyPage, long event, int version, List<Long> cooks, int peoplePage,
                         int audit, String reason) {
        Draft selection(List<Long> cooks, int page) {
            return new Draft(historyPage, event, version, cooks, page, audit, reason);
        }
    }
}
