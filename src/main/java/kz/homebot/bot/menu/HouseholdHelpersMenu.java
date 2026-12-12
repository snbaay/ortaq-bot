package kz.homebot.bot.menu;

import kz.homebot.bot.CommandContext;
import kz.homebot.bot.CommandRouter;
import kz.homebot.bot.DeadlineHandler;
import kz.homebot.bot.Sender;
import kz.homebot.bot.TelegramOutput;
import kz.homebot.bot.callback.CallbackRouter;
import kz.homebot.bot.interaction.InteractionReplyRouter;
import kz.homebot.bot.interaction.InteractionSession;
import kz.homebot.bot.interaction.SessionStore;
import kz.homebot.domain.Member;
import kz.homebot.service.DeadlineService;
import kz.homebot.service.MessageService;
import org.springframework.stereotype.Component;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.ForceReplyKeyboard;

import java.time.LocalDate;
import java.time.Month;
import java.time.ZoneId;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

@Component
public class HouseholdHelpersMenu implements MainMenuHandler.Destination, CallbackRouter.Handler, InteractionReplyRouter.Handler {
    private static final String KIND = "householdHelpers";
    private static final Set<String> AREAS = Set.of("deadlines", "random", "report");
    private static final ZoneId ALMATY = ZoneId.of("Asia/Almaty");
    private static final int PAGE_SIZE = 5;

    private final SessionStore sessions;
    private final MenuViews views;
    private final MainMenuHandler menus;
    private final CommandRouter commands;
    private final DeadlineHandler deadlineCommand;
    private final DeadlineService deadlines;
    private final MessageService messages;

    public HouseholdHelpersMenu(SessionStore sessions, MenuViews views, MainMenuHandler menus, CommandRouter commands,
                                DeadlineHandler deadlineCommand, DeadlineService deadlines, MessageService messages) {
        this.sessions = sessions;
        this.views = views;
        this.menus = menus;
        this.commands = commands;
        this.deadlineCommand = deadlineCommand;
        this.deadlines = deadlines;
        this.messages = messages;
    }

    @Override public String kind() { return "u"; }
    @Override public String replyKind() { return KIND; }
    @Override public boolean supports(String action) { return AREAS.contains(action); }

    @Override
    public void open(String action, CallbackRouter.Call call) {
        var row = sessions.navigate(call.member(), call.message().getChatId(), KIND, action, "0");
        show(row, call.member(), call.output(), null);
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
        if (next.row().closedAt() != null) {
            if ("home".equals(next.notice())) {
                views.main(call.member(), next.row().chatId(), messages.getMessage("menu.title"), call.output());
            } else {
                menus.submenu(call, "report".equals(next.row().state()) ? "finance" : "other", messages.getMessage("v2.empty"));
            }
        } else {
            show(next.row(), call.member(), call.output(), next.notice());
        }
    }

    private Result select(InteractionSession row, String action, Member member) {
        if ("home".equals(action) || ("back".equals(action) && AREAS.contains(row.state()))) {
            return new Result(sessions.advance(row, row.state(), row.payload(), true), action);
        }
        if ("cancel".equals(action) || "back".equals(action)) {
            return switch (row.state()) {
                case "deadlineAdd", "deadlineDelete" -> next(row, "deadlines", "0", null);
                case "randomOptions" -> next(row, "random", "0", null);
                default -> null;
            };
        }
        return switch (row.state()) {
            case "deadlines" -> {
                if ("add".equals(action)) yield next(row, "deadlineAdd", "0", null);
                if (action.matches("p[0-9]{1,2}")) yield next(row, "deadlines", action.substring(1), null);
                if (action.matches("del:[0-9a-z]{1,13}")) {
                    try {
                        yield next(row, "deadlineDelete", Long.toString(Long.parseLong(action.substring(4), 36)), null);
                    } catch (NumberFormatException invalid) {
                        yield null;
                    }
                }
                yield null;
            }
            case "deadlineDelete" -> "confirm".equals(action) ? next(row, "deadlines", "0",
                    command(row, member, "merzim_oshiru", row.payload())) : null;
            case "random" -> switch (action) {
                case "kim", "tiyn" -> next(row, "random", "0", command(row, member, action, ""));
                case "tandau" -> next(row, "randomOptions", "0", null);
                default -> null;
            };
            case "report" -> action.matches("m([1-9]|1[0-2])")
                    ? next(row, "report", action.substring(1), null) : null;
            case "deadlineAdd", "randomOptions" -> "retry".equals(action) ? next(row, row.state(), row.payload(), null) : null;
            default -> null;
        };
    }

    @Override
    public void reply(InteractionSession session, Member member, Message message, TelegramOutput output) {
        if (message.getText() == null) {
            return;
        }
        try {
            var result = sessions.withReply(session, row -> switch (row.state()) {
                case "deadlineAdd" -> next(row, "deadlines", "0",
                        deadlineCommand.add(member.getHousehold(), member, message.getText()));
                case "randomOptions" -> next(row, "random", "0", command(row, member, "tandau", message.getText()));
                default -> null;
            });
            if (result.isPresent()) {
                var next = result.orElseThrow();
                show(next.row(), member, output, next.notice());
            } else {
                output.send(session.chatId(), messages.getMessage("v2.promptExpired"), null);
            }
        } catch (IllegalArgumentException invalid) {
            output.send(session.chatId(), messages.getMessage("deadline.invalid"), null);
        }
    }

    private Result next(InteractionSession row, String state, String payload, String notice) {
        return new Result(sessions.advance(row, state, payload, false), notice);
    }

    private String command(InteractionSession row, Member member, String name, String args) {
        var text = new StringBuilder();
        commands.route(new CommandContext(row.chatId(), "group",
                new Sender(member.getTelegramUserId(), member.getDisplayName(), member.getTelegramUsername()),
                name, args, List.of(), text::append));
        return text.toString();
    }

    private void show(InteractionSession row, Member member, TelegramOutput output, String notice) {
        var buttons = new ArrayList<MenuViews.Button>();
        String text;
        switch (row.state()) {
            case "deadlines" -> {
                var today = LocalDate.now(ALMATY);
                var all = deadlines.upcoming(member.getHousehold(), today);
                int page = Integer.parseInt(row.payload());
                int start = Math.min(page * PAGE_SIZE, all.size());
                var entries = all.subList(start, Math.min(start + PAGE_SIZE, all.size()));
                text = deadlineCommand.list(today, entries);
                buttons.add(new MenuViews.Button("list.add", "add"));
                entries.stream().filter(deadline -> deadline.getCreatedBy().getId().equals(member.getId()))
                        .forEach(deadline -> buttons.add(new MenuViews.Button("list.notes.delete",
                                "del:" + Long.toString(deadline.getId(), 36), Long.toString(deadline.getId()))));
                if (page > 0) buttons.add(new MenuViews.Button("list.previous", "p" + (page - 1)));
                if (start + PAGE_SIZE < all.size()) buttons.add(new MenuViews.Button("list.next", "p" + (page + 1)));
            }
            case "deadlineDelete" -> {
                text = messages.getMessage("helper.deadline.confirm", row.payload());
                buttons.add(new MenuViews.Button("menu.confirm", "confirm"));
                buttons.add(new MenuViews.Button("menu.cancel", "cancel"));
            }
            case "random" -> {
                text = notice == null ? messages.getMessage("menu.random") : notice;
                notice = null;
                for (String tool : List.of("kim", "tandau", "tiyn")) {
                    buttons.add(new MenuViews.Button("helper.random." + tool, tool));
                }
            }
            case "report" -> {
                text = command(row, member, "esep", "0".equals(row.payload()) ? "" : row.payload());
                for (var month : Month.values()) {
                    buttons.add(new MenuViews.Button("menu.value", "m" + month.getValue(),
                            month.getDisplayName(TextStyle.FULL_STANDALONE, Locale.forLanguageTag("kk"))));
                }
            }
            default -> {
                boolean deadline = "deadlineAdd".equals(row.state());
                views.send(row, kind(), messages.getMessage(deadline ? "menu.deadlines" : "menu.random"), List.of(
                        new MenuViews.Button("v2.retry", "retry"), new MenuViews.Button("menu.back", "back"),
                        new MenuViews.Button("menu.cancel", "cancel")), output);
                var sent = output.send(row.chatId(), messages.getMessage(deadline ? "helper.deadline.prompt" : "helper.random.prompt"),
                        ForceReplyKeyboard.builder().forceReply(true).build());
                if (sent != null && sent.getMessageId() != null) sessions.bindPrompt(row, sent.getMessageId());
                return;
            }
        }
        buttons.add(new MenuViews.Button("menu.back", "back"));
        buttons.add(new MenuViews.Button("menu.home", "home"));
        views.send(row, kind(), notice == null ? text : notice + "\n\n" + text, buttons, output);
    }

    private record Result(InteractionSession row, String notice) {}
}
