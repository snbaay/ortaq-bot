package kz.homebot.bot.menu;

import kz.homebot.bot.TelegramOutput;
import kz.homebot.bot.callback.CallbackRouter;
import kz.homebot.bot.interaction.InteractionSession;
import kz.homebot.bot.interaction.SessionStore;
import kz.homebot.domain.Member;
import kz.homebot.domain.PresenceStatus.State;
import kz.homebot.service.MessageService;
import kz.homebot.service.PresenceService;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;

@Component
public class PresenceMenu implements MainMenuHandler.Destination, CallbackRouter.Handler {
    private static final String KIND = "presence";
    private final SessionStore sessions;
    private final MenuViews views;
    private final MainMenuHandler menus;
    private final PresenceService presence;
    private final MessageService messages;

    public PresenceMenu(SessionStore sessions, MenuViews views, MainMenuHandler menus, PresenceService presence,
                        MessageService messages) {
        this.sessions = sessions;
        this.views = views;
        this.menus = menus;
        this.presence = presence;
        this.messages = messages;
    }

    @Override public String kind() { return "v"; }
    @Override public boolean supports(String action) { return KIND.equals(action); }

    @Override
    public void open(String action, CallbackRouter.Call call) {
        var session = sessions.navigate(call.member(), call.message().getChatId(), KIND, KIND, "0");
        show(session, call.output(), false, false);
    }

    @Override
    public void handle(CallbackRouter.Call call) {
        var result = sessions.withButton(call, KIND, (row, action) -> {
            var actor = call.member();
            var now = Instant.now();
            return switch (action) {
                case "atHome" -> presence.set(actor, row.chatId(), State.HOME, now)
                        ? new Result(row, messages.getMessage("presence.saved"), false, false) : null;
                case "away" -> presence.set(actor, row.chatId(), State.AWAY, now)
                        ? new Result(row, messages.getMessage("presence.saved"), false, false) : null;
                case "clear" -> presence.clear(actor, row.chatId())
                        ? new Result(row, messages.getMessage("presence.cleared"), false, false) : null;
                case "back", "home" -> new Result(sessions.advance(row, action, "0", true), null, false, false);
                case "view", "previous", "next" -> page(row, actor, action, now);
                default -> null;
            };
        });
        if (result.isEmpty()) {
            call.answer().send(messages.getMessage("v2.stale"));
            return;
        }
        var view = result.orElseThrow();
        call.answer().send(view.answer());
        var row = view.session();
        switch (row.state()) {
            case "back" -> menus.submenu(call, "other", messages.getMessage("v2.empty"));
            case "home" -> views.main(call.member(), row.chatId(), messages.getMessage("menu.title"), call.output());
            case "page" -> {
                if (row.menuId() == null) show(row, call.output(), view.previous(), view.more());
            }
            default -> { }
        }
    }

    private Result page(InteractionSession row, Member member, String action, Instant now) {
        var active = presence.active(member, row.chatId(), now);
        int page = Integer.parseInt(row.payload());
        int pages = Math.max(1, (active.size() + 2) / 3);
        int current = switch (action) {
            case "previous" -> Math.max(0, page - 1);
            case "next" -> Math.min(pages - 1, page + 1);
            default -> 0;
        };
        current = Math.min(current, pages - 1);
        String text = active.isEmpty() ? messages.getMessage("presence.empty")
                : active.subList(current * 3, Math.min(current * 3 + 3, active.size())).stream()
                        .map(status -> messages.getMessage(status.state() == State.HOME
                                ? "presence.lineHome" : "presence.lineAway", shortName(status.name())))
                        .collect(java.util.stream.Collectors.joining("\n"));
        var next = sessions.advance(row, "page", Integer.toString(current), false);
        return new Result(next, text, current > 0, current + 1 < pages);
    }

    private static String shortName(String name) {
        var shortName = new StringBuilder();
        name.codePoints().limit(24).forEach(shortName::appendCodePoint);
        return shortName.toString();
    }

    private void show(InteractionSession session, TelegramOutput output, boolean previous, boolean more) {
        var buttons = new java.util.ArrayList<>(List.of(
                new MenuViews.Button("presence.home", "atHome"), new MenuViews.Button("presence.away", "away"),
                new MenuViews.Button("presence.clear", "clear"), new MenuViews.Button("presence.view", "view")));
        if (previous) buttons.add(new MenuViews.Button("list.previous", "previous"));
        if (more) buttons.add(new MenuViews.Button("list.next", "next"));
        buttons.add(new MenuViews.Button("menu.back", "back"));
        buttons.add(new MenuViews.Button("menu.home", "home"));
        views.send(session, kind(), messages.getMessage("presence.info"), buttons, output);
    }

    private record Result(InteractionSession session, String answer, boolean previous, boolean more) {}
}
