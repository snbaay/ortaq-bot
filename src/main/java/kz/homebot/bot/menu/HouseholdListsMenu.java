package kz.homebot.bot.menu;

import kz.homebot.bot.ChoreHandler;
import kz.homebot.bot.TelegramOutput;
import kz.homebot.bot.callback.CallbackRouter;
import kz.homebot.bot.interaction.InteractionReplyRouter;
import kz.homebot.bot.interaction.InteractionSession;
import kz.homebot.bot.interaction.SessionStore;
import kz.homebot.domain.Member;
import kz.homebot.service.ChoreService;
import kz.homebot.service.MessageService;
import kz.homebot.service.NoteService;
import kz.homebot.service.ShoppingService;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Slice;
import org.springframework.stereotype.Component;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.ForceReplyKeyboard;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

@Component
public class HouseholdListsMenu implements MainMenuHandler.Destination, CallbackRouter.Handler, InteractionReplyRouter.Handler {
    private static final String KIND = "householdLists";
    private static final Set<String> AREAS = Set.of("shopping", "notes", "chores");
    private static final int PAGE_SIZE = 5;
    private static final DateTimeFormatter NOTE_TIME = DateTimeFormatter.ofPattern("dd.MM.yyyy HH:mm");
    private static final DateTimeFormatter CHORE_DATE = DateTimeFormatter.ofPattern("d MMMM", Locale.forLanguageTag("kk"));

    private final SessionStore sessions;
    private final MenuViews views;
    private final MainMenuHandler menus;
    private final ShoppingService shopping;
    private final NoteService notes;
    private final ChoreService chores;
    private final ChoreHandler choreCommand;
    private final MessageService messages;

    public HouseholdListsMenu(SessionStore sessions, MenuViews views, MainMenuHandler menus, ShoppingService shopping,
                              NoteService notes, ChoreService chores, ChoreHandler choreCommand, MessageService messages) {
        this.sessions = sessions;
        this.views = views;
        this.menus = menus;
        this.shopping = shopping;
        this.notes = notes;
        this.chores = chores;
        this.choreCommand = choreCommand;
        this.messages = messages;
    }

    @Override public String kind() { return "l"; }
    @Override public String replyKind() { return KIND; }
    @Override public boolean supports(String action) { return AREAS.contains(action); }

    @Override
    public void open(String action, CallbackRouter.Call call) {
        open(action, "other", call);
    }

    @Override
    public void open(String action, String parent, CallbackRouter.Call call) {
        var session = sessions.navigate(call.member(), call.message().getChatId(), KIND, action,
                new Screen(parent, 0, "list").payload());
        show(session, call.member(), call.output(), null);
    }

    @Override
    public void handle(CallbackRouter.Call call) {
        var result = sessions.withButton(call, KIND, (row, action) -> select(row, action, call.member()));
        if (result.isEmpty()) {
            call.answer().send(messages.getMessage("v2.stale"));
            return;
        }
        call.answer().send(null);
        var next = result.orElseThrow();
        if ("home".equals(next.destination())) {
            views.main(call.member(), next.row().chatId(), messages.getMessage("menu.title"), call.output());
        } else if (next.destination() != null) {
            menus.submenu(call, next.destination(), messages.getMessage("v2.empty"));
        } else {
            show(next.row(), call.member(), call.output(), next.notice());
        }
    }

    private Selection select(InteractionSession row, String action, Member member) {
        var screen = Screen.read(row);
        if ("home".equals(action) || ("back".equals(action) && "list".equals(screen.step()))) {
            var closed = sessions.advance(row, row.state(), row.payload(), true);
            return new Selection(closed, "home".equals(action) ? action : screen.parent(), null);
        }
        if ("back".equals(action) || "cancel".equals(action)) {
            return change(row, screen.page(), "list", null);
        }
        if ("retry".equals(action) && screen.input()) {
            return change(row, screen.page(), screen.step(), null);
        }
        if ("confirm".equals(action) && "notes".equals(row.state()) && screen.step().startsWith("del:")) {
            long id = Long.parseLong(screen.step().substring(4), 36);
            String key = switch (notes.delete(member.getHousehold(), member, id)) {
                case DELETED -> "note.deleted";
                case NOT_FOUND -> "note.notFound";
                case NOT_OWNER -> "note.notOwner";
            };
            return change(row, screen.page(), "list", messages.getMessage(key));
        }
        if (!"list".equals(screen.step())) {
            return null;
        }
        if (action.matches("p[0-9a-z]{1,6}")) {
            int nextPage = Integer.parseInt(action.substring(1), 36);
            return Math.abs(nextPage - screen.page()) == 1 ? change(row, nextPage, "list", null) : null;
        }
        if ("add".equals(action) || ("last".equals(action) && "chores".equals(row.state()))) {
            return change(row, screen.page(), action, null);
        }
        if (action.startsWith("buy:") && "shopping".equals(row.state())) {
            Long id = itemId(action);
            if (id != null) {
                boolean bought = shopping.buy(member.getHousehold(), member, id);
                return change(row, screen.page(), "list", messages.getMessage(bought ? "shopping.bought" : "shopping.notFound"));
            }
        }
        if (action.startsWith("del:") && "notes".equals(row.state()) && itemId(action) != null) {
            return change(row, screen.page(), action, null);
        }
        return null;
    }

    private static Long itemId(String action) {
        try {
            return Long.parseLong(action.substring(4), 36);
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    private Selection change(InteractionSession row, int page, String step, String notice) {
        var screen = new Screen(Screen.read(row).parent(), page, step);
        return new Selection(sessions.advance(row, row.state(), screen.payload(), false), null, notice);
    }

    @Override
    public void reply(InteractionSession session, Member member, Message message, TelegramOutput output) {
        if (message.getText() == null) {
            return;
        }
        try {
            var result = sessions.withReply(session, row -> {
                var screen = Screen.read(row);
                if (!screen.input()) {
                    return null;
                }
                String text = message.getText();
                var household = member.getHousehold();
                String notice = "last".equals(screen.step()) ? choreCommand.last(household, text) : switch (row.state()) {
                    case "shopping" -> messages.getMessage("shopping.added", shopping.add(household, member, text).size());
                    case "notes" -> messages.getMessage("note.added", notes.add(household, member, text).getId());
                    case "chores" -> {
                        chores.add(household, member, text);
                        yield messages.getMessage("chore.added");
                    }
                    default -> throw new IllegalStateException("Unknown household list");
                };
                return change(row, 0, "list", notice);
            });
            if (result.isPresent()) {
                var next = result.orElseThrow();
                show(next.row(), member, output, next.notice());
            } else {
                output.send(session.chatId(), messages.getMessage("v2.promptExpired"), null);
            }
        } catch (IllegalArgumentException invalid) {
            String key = switch (session.state()) {
                case "shopping" -> "shopping.invalid";
                case "notes" -> "note.invalid";
                default -> "list.chores.invalid";
            };
            output.send(session.chatId(), messages.getMessage(key), null);
        }
    }

    private void show(InteractionSession row, Member member, TelegramOutput output, String notice) {
        var screen = Screen.read(row);
        if (screen.input()) {
            views.send(row, kind(), messages.getMessage("menu." + row.state()), List.of(
                    new MenuViews.Button("v2.retry", "retry"), new MenuViews.Button("menu.back", "back"),
                    new MenuViews.Button("menu.cancel", "cancel")), output);
            String key = "last".equals(screen.step()) ? "list.chores.lastPrompt" : "list." + row.state() + ".prompt";
            var sent = output.send(row.chatId(), messages.getMessage(key), ForceReplyKeyboard.builder().forceReply(true).build());
            if (sent != null && sent.getMessageId() != null) {
                sessions.bindPrompt(row, sent.getMessageId());
            }
        } else if (screen.step().startsWith("del:")) {
            views.send(row, kind(), messages.getMessage("list.notes.confirm", Long.toString(itemId(screen.step()))), List.of(
                    new MenuViews.Button("menu.confirm", "confirm"), new MenuViews.Button("menu.cancel", "cancel")), output);
        } else {
            showList(row, member, output, screen.page(), notice);
        }
    }

    private void showList(InteractionSession row, Member member, TelegramOutput output, int page, String notice) {
        var request = PageRequest.of(page, PAGE_SIZE);
        var household = member.getHousehold();
        var buttons = new ArrayList<MenuViews.Button>();
        buttons.add(new MenuViews.Button("list.add", "add"));
        var lines = new ArrayList<String>();
        Slice<?> entries;
        String prefix;
        switch (row.state()) {
            case "shopping" -> {
                prefix = "shopping";
                var items = shopping.open(household, request);
                entries = items;
                items.forEach(item -> {
                    lines.add("#" + item.getId() + " " + item.getText() + " — " + item.getAddedBy().getDisplayName());
                    buttons.add(new MenuViews.Button("list.shopping.buy", "buy:" + Long.toString(item.getId(), 36),
                            Long.toString(item.getId())));
                });
            }
            case "notes" -> {
                prefix = "note";
                var pageOfNotes = notes.page(household, request);
                entries = pageOfNotes;
                pageOfNotes.forEach(note -> {
                    lines.add("#" + note.getId() + " " + note.getText() + " — " + note.getAuthor().getDisplayName()
                            + ", " + note.getCreatedAt().format(NOTE_TIME));
                    if (note.getAuthor().getId().equals(member.getId())) {
                        buttons.add(new MenuViews.Button("list.notes.delete", "del:" + Long.toString(note.getId(), 36),
                                Long.toString(note.getId())));
                    }
                });
            }
            default -> {
                prefix = "chore";
                var logs = chores.page(household, request);
                entries = logs;
                buttons.add(new MenuViews.Button("list.chores.last", "last"));
                logs.forEach(log -> lines.add(log.getCreatedAt().format(CHORE_DATE)
                        + " — " + log.getMember().getDisplayName() + ": " + log.getText()));
            }
        }
        if (page > 0) {
            buttons.add(new MenuViews.Button("list.previous", "p" + Integer.toString(page - 1, 36)));
        }
        if (entries.hasNext()) {
            buttons.add(new MenuViews.Button("list.next", "p" + Integer.toString(page + 1, 36)));
        }
        buttons.add(new MenuViews.Button("menu.back", "back"));
        buttons.add(new MenuViews.Button("menu.home", "home"));
        String text = entries.isEmpty() ? messages.getMessage(prefix + ".empty")
                : messages.getMessage(prefix + ".header") + "\n" + String.join("\n", lines);
        views.send(row, kind(), notice == null ? text : notice + "\n\n" + text, buttons, output);
    }

    private record Screen(String parent, int page, String step) {
        static Screen read(InteractionSession row) {
            String[] fields = row.payload().split(":", 3);
            return new Screen(fields[0], Integer.parseInt(fields[1]), fields[2]);
        }

        String payload() { return parent + ":" + page + ":" + step; }
        boolean input() { return "add".equals(step) || "last".equals(step); }
    }

    private record Selection(InteractionSession row, String destination, String notice) {}
}
