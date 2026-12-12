package kz.homebot.bot.menu;

import kz.homebot.bot.AktosStickers;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import kz.homebot.bot.TelegramOutput;
import kz.homebot.bot.callback.CallbackRouter;
import kz.homebot.bot.interaction.InteractionReplyRouter;
import kz.homebot.bot.interaction.InteractionSession;
import kz.homebot.bot.interaction.SessionStore;
import kz.homebot.config.AllowedChats;
import kz.homebot.domain.Member;
import kz.homebot.repository.MemberRepository;
import kz.homebot.service.CookingEventService;
import kz.homebot.service.CookingEventService.Cook;
import kz.homebot.service.CookingEventService.Event;
import kz.homebot.service.MessageService;
import org.springframework.stereotype.Component;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.ForceReplyKeyboard;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

@Component
public class CookingMenu implements CallbackRouter.Handler, InteractionReplyRouter.Handler, MainMenuHandler.Destination {
    private static final String KIND = "cooking";
    private static final int PAGE_SIZE = 8;

    private final SessionStore sessions;
    private final MenuViews views;
    private final MainMenuHandler main;
    private final CallMenu calls;
    private final CookingEventService events;
    private final MemberRepository members;
    private final AllowedChats allowedChats;
    private final MessageService messages;
    private final ObjectMapper json;
    private final AktosStickers stickers;

    public CookingMenu(SessionStore sessions, MenuViews views, MainMenuHandler main, CallMenu calls, CookingEventService events,
                       MemberRepository members, AllowedChats allowedChats, MessageService messages, ObjectMapper json,
                       AktosStickers stickers) {
        this.sessions = sessions;
        this.views = views;
        this.main = main;
        this.calls = calls;
        this.events = events;
        this.members = members;
        this.allowedChats = allowedChats;
        this.messages = messages;
        this.json = json;
        this.stickers = stickers;
    }

    @Override public String kind() { return "k"; }
    @Override public String replyKind() { return KIND; }
    @Override public boolean supports(String action) { return "ready".equals(action); }

    @Override
    public void open(String action, CallbackRouter.Call call) {
        openReady(call.member(), call.message().getChatId(), call.output());
    }

    public void openReady(Member member, long chat, TelegramOutput output) {
        LocalDate today = LocalDate.now(CookingEventService.ZONE);
        var confirmed = events.forDay(member, today);
        if (confirmed.isPresent()) {
            showReady(member, chat, confirmed.get(), output);
            return;
        }
        openDraft(member, chat, today, 1, output);
    }

    public void openExtraReady(Member member, long chat, TelegramOutput output) {
        var today = LocalDate.now(CookingEventService.ZONE);
        int occasion = events.nextOccasion(member, today);
        if (occasion == 0) {
            output.send(chat, messages.getMessage("v2.denied"), null);
            return;
        }
        openDraft(member, chat, today, occasion, output);
    }

    private void openDraft(Member member, long chat, LocalDate today, int occasion, TelegramOutput output) {
        var initial = new Draft(today, events.suggestions(member, today), null, 0, occasion);
        var row = sessions.withOwned(member, chat, KIND, "select", write(initial), session -> {
            if (!read(session).date().equals(today)) {
                sessions.advance(session, "closed", session.payload(), true);
                return null;
            }
            String state = session.version() == 0 ? "select" : "resume";
            return sessions.advance(session, state, session.payload(), false);
        });
        if (row == null) {
            openDraft(member, chat, today, occasion, output);
        } else {
            showDraft(row, member, output);
        }
    }

    @Override
    public void handle(CallbackRouter.Call call) {
        String[] fields = call.data().split(":", 3);
        if (fields.length == 3 && "confirm".equals(fields[2])) {
            confirm(call);
            return;
        }
        var row = sessions.withButton(call, KIND, (session, action) -> navigate(session, call.member(), action));
        if (row.isEmpty()) {
            call.answer().send(messages.getMessage("v2.stale"));
            return;
        }
        call.answer().send(null);
        var next = row.get();
        if (next.state().startsWith("event:")) {
            calls.openMeal(call, Long.parseLong(next.state().substring(6)));
        } else if ("home".equals(next.state())) {
            views.main(call.member(), next.chatId(), messages.getMessage("menu.title"), call.output());
        } else if ("closed".equals(next.state())) {
            main.submenu(call, "cook", messages.getMessage("v2.empty"));
        } else {
            showDraft(next, call.member(), call.output());
        }
    }

    private InteractionSession navigate(InteractionSession row, Member member, String action) {
        if (row.state().startsWith("event:")) {
            return "meal".equals(action) && events.find(member, Long.parseLong(row.state().substring(6))).isPresent()
                    ? row : null;
        }
        if ("home".equals(action) || "cancel".equals(action)
                || "back".equals(action) && "select".equals(row.state())) {
            return sessions.advance(row, "home".equals(action) ? "home" : "closed", row.payload(), true);
        }
        Draft draft = read(row);
        if (!draft.date().equals(LocalDate.now(CookingEventService.ZONE))) {
            return null;
        }
        if ("resume".equals(action) && "resume".equals(row.state())) {
            return sessions.advance(row, "select", row.payload(), false);
        }
        if ("note".equals(action) && "select".equals(row.state())
                || "retry".equals(action) && "note".equals(row.state())) {
            return sessions.advance(row, "note", row.payload(), false);
        }
        if ("back".equals(action) && "note".equals(row.state())) {
            return sessions.advance(row, "select", row.payload(), false);
        }
        if (!"select".equals(row.state())) {
            return null;
        }
        var candidates = events.candidates(member);
        if (action.matches("page:[0-9]{1,6}")) {
            int page = Integer.parseInt(action.substring(5));
            if (page * PAGE_SIZE < candidates.size()) {
                return sessions.advance(row, "select",
                        write(new Draft(draft.date(), draft.cooks(), draft.note(), page, draft.occasion())), false);
            }
        }
        if (action.matches("pick:[0-9a-z]{1,13}")) {
            long id = Long.parseLong(action.substring(5), 36);
            if (candidates.stream().anyMatch(candidate -> candidate.id() == id)) {
                var selected = new ArrayList<>(draft.cooks());
                if (!selected.remove(Long.valueOf(id))) {
                    selected.add(id);
                }
                return sessions.advance(row, "select",
                        write(new Draft(draft.date(), selected, draft.note(), draft.page(), draft.occasion())), false);
            }
        }
        return null;
    }

    private void confirm(CallbackRouter.Call call) {
        var result = sessions.withHouseholdConfirmation(call, KIND, (row, action) -> {
            if ("confirmed".equals(row.state())) {
                return events.find(call.member(), Long.parseLong(row.payload()))
                        .map(event -> new CookingEventService.Confirmation(event, false)).orElse(null);
            }
            if (!"select".equals(row.state())) {
                return null;
            }
            var draft = read(row);
            if (!draft.date().equals(LocalDate.now(CookingEventService.ZONE))) {
                return null;
            }
            if (draft.cooks().isEmpty()) {
                return new CookingEventService.Confirmation(null, false);
            }
            var confirmed = events.confirmOccasion(call.member(), draft.date(), draft.occasion(), draft.cooks(), draft.note());
            sessions.finish(row, Long.toString(confirmed.event().id()));
            return confirmed;
        });
        if (result.isEmpty()) {
            call.answer().send(messages.getMessage("v2.stale"));
        } else if (result.get().event() == null) {
            call.answer().send(messages.getMessage("cooking.pickRequired"));
        } else if (result.get().created()) {
            call.answer().send(null);
            var event = result.get().event();
            if (!deliverReady(call.member(), event, call.output())) {
                call.output().send(call.message().getChatId(), messages.getMessage("cooking.readyPending", event.id()), null);
            }
        } else {
            call.answer().send(messages.getMessage("cooking.alreadyReady", result.get().event().id()));
        }
    }

    @Override
    public void reply(InteractionSession expected, Member member, Message message, TelegramOutput output) {
        String note;
        try {
            note = CookingEventService.shortText(message.getText(), true);
        } catch (IllegalArgumentException invalid) {
            output.send(expected.chatId(), messages.getMessage("cooking.badNote", CookingEventService.TEXT_LIMIT), null);
            return;
        }
        var next = sessions.withReply(expected, row -> {
            Draft draft = read(row);
            if (!"note".equals(row.state()) || !draft.date().equals(LocalDate.now(CookingEventService.ZONE))) {
                return null;
            }
            return sessions.advance(row, "select",
                    write(new Draft(draft.date(), draft.cooks(), note, draft.page(), draft.occasion())), false);
        });
        if (next.isPresent()) {
            showDraft(next.get(), member, output);
        } else {
            output.send(expected.chatId(), messages.getMessage("v2.promptExpired"), null);
        }
    }

    private void showDraft(InteractionSession row, Member member, TelegramOutput output) {
        Draft draft = read(row);
        var buttons = new ArrayList<MenuViews.Button>();
        String text = messages.getMessage("cooking.pickActual");
        switch (row.state()) {
            case "resume" -> {
                text = messages.getMessage("cooking.savedDraft");
                buttons.add(new MenuViews.Button("menu.resume", "resume"));
            }
            case "select" -> {
                var candidates = events.candidates(member);
                addCookButtons(buttons, draft.cooks(), draft.page(), candidates);
                var actual = candidates.stream().filter(cook -> draft.cooks().contains(cook.id())).toList();
                text += "\n" + messages.getMessage("cooking.actual", names(actual));
                if (draft.occasion() > 1) {
                    text += "\n" + messages.getMessage("cooking.occasion", draft.occasion());
                }
                if (draft.note() != null) {
                    text += "\n" + messages.getMessage("cooking.note", draft.note());
                }
                buttons.add(new MenuViews.Button("cooking.noteButton", "note"));
                buttons.add(new MenuViews.Button("menu.confirm", "confirm"));
            }
            case "note" -> buttons.add(new MenuViews.Button("v2.retry", "retry"));
            default -> throw new IllegalStateException("Unexpected cooking step");
        }
        if (!"resume".equals(row.state())) {
            buttons.add(new MenuViews.Button("menu.back", "back"));
        }
        buttons.add(new MenuViews.Button("menu.cancel", "cancel"));
        buttons.add(new MenuViews.Button("menu.home", "home"));
        views.send(row, kind(), text, buttons, output);
        if ("note".equals(row.state())) {
            var sent = output.send(row.chatId(), messages.getMessage("cooking.notePrompt"),
                    ForceReplyKeyboard.builder().forceReply(true).build());
            if (sent != null && sent.getMessageId() != null) {
                sessions.bindPrompt(row, sent.getMessageId());
            }
        }
    }

    static void addCookButtons(List<MenuViews.Button> buttons, List<Long> selected, int page, List<Cook> candidates) {
        int end = Math.min(candidates.size(), (page + 1) * PAGE_SIZE);
        for (int index = page * PAGE_SIZE; index < end; index++) {
            var cook = candidates.get(index);
            buttons.add(new MenuViews.Button(selected.contains(cook.id()) ? "cooking.selected" : "menu.value",
                    "pick:" + Long.toString(cook.id(), 36), cook.name()));
        }
        if (page > 0) {
            buttons.add(new MenuViews.Button("catalog.previous", "page:" + (page - 1)));
        }
        if (end < candidates.size()) {
            buttons.add(new MenuViews.Button("catalog.next", "page:" + (page + 1)));
        }
    }

    public void retryAnnouncements(TelegramOutput output) {
        for (var pending : events.dueAnnouncements()) {
            members.findWithHouseholdById(pending.confirmerId()).ifPresent(member ->
                    events.find(member, pending.id()).ifPresent(event -> deliverReady(member, event, output)));
        }
    }

    private boolean deliverReady(Member member, Event event, TelegramOutput output) {
        long chat = member.getHousehold().getTelegramChatId();
        if (!allowedChats.allows(chat) || !events.claimAnnouncement(event.id())) {
            return false;
        }
        var sent = showReady(member, chat, event, output);
        if (sent == null || sent.getMessageId() == null) {
            return false;
        }
        events.announced(event.id(), sent.getMessageId());
        stickers.group(member.getHousehold().getId(), chat, AktosStickers.Event.READY, "ready:" + event.id(), output);
        return true;
    }

    private Message showReady(Member member, long chat, Event event, TelegramOutput output) {
        String text = messages.getMessage("cooking.ready", names(event.actual()));
        if (event.note() != null) {
            text += "\n" + messages.getMessage("cooking.note", event.note());
        }
        var shared = sessions.shared(member, chat, KIND, "event:" + event.id());
        return views.send(shared, kind(), text, List.of(new MenuViews.Button("menu.meal", "meal")), output);
    }

    String names(List<Cook> cooks) {
        return cooks.isEmpty() ? messages.getMessage("v2.empty")
                : cooks.stream().map(Cook::name).collect(Collectors.joining(", "));
    }

    private Draft read(InteractionSession row) {
        try {
            return json.readValue(row.payload(), Draft.class);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Invalid cooking draft", failure);
        }
    }

    private String write(Draft draft) {
        try {
            return json.writeValueAsString(draft);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Could not save cooking draft", failure);
        }
    }

    private record Draft(LocalDate date, List<Long> cooks, String note, int page, int occasion) {
        private Draft {
            occasion = Math.max(1, occasion);
        }
    }
}
