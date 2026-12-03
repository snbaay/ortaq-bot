package kz.homebot.bot.menu;

import kz.homebot.bot.CommandContext;
import kz.homebot.bot.Sender;
import kz.homebot.bot.ShoppingHandler;
import kz.homebot.bot.TelegramOutput;
import kz.homebot.bot.callback.CallbackRouter;
import kz.homebot.bot.interaction.InteractionReplyRouter;
import kz.homebot.bot.interaction.InteractionSession;
import kz.homebot.bot.interaction.SessionStore;
import kz.homebot.domain.Member;
import kz.homebot.service.CallService;
import kz.homebot.service.CallService.CallType;
import kz.homebot.service.MessageService;
import kz.homebot.service.ShoppingService;
import org.springframework.stereotype.Component;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.ForceReplyKeyboard;

import java.util.List;

@Component
public class StoreNeedsMenu implements CallbackRouter.Handler, InteractionReplyRouter.Handler {
    private static final String KIND = "storeNeed";
    private final SessionStore sessions;
    private final CallService calls;
    private final MenuViews views;
    private final ShoppingService shopping;
    private final ShoppingHandler commands;
    private final MessageService messages;

    public StoreNeedsMenu(SessionStore sessions, CallService calls, MenuViews views, ShoppingService shopping,
                          ShoppingHandler commands, MessageService messages) {
        this.sessions = sessions;
        this.calls = calls;
        this.views = views;
        this.shopping = shopping;
        this.commands = commands;
        this.messages = messages;
    }

    @Override public String kind() { return "b"; }
    @Override public String replyKind() { return KIND; }

    void fromAnnouncement(CallbackRouter.Call call, String token, int messageId, boolean add) {
        var member = call.member();
        long chat = call.message().getChatId();
        if (calls.withOpenCall(member, chat, token, messageId, CallType.STORE, event -> event).isEmpty()) {
            call.answer().send(messages.getMessage("call.ended"));
            return;
        }
        call.answer().send(null);
        if (add) {
            var row = sessions.navigate(member, chat, KIND, "input", token + ":" + messageId);
            prompt(row, call.output());
        } else {
            commands.handle(new CommandContext(chat, call.message().getChat().getType(),
                    new Sender(member.getTelegramUserId(), member.getDisplayName(), member.getTelegramUsername()),
                    "tizim", "", List.of(), text -> call.output().send(chat, text, null)));
        }
    }

    @Override
    public void handle(CallbackRouter.Call call) {
        var result = sessions.withButton(call, KIND, (row, action) -> switch (action) {
            case "cancel" -> sessions.advance(row, "closed", row.payload(), true);
            case "retry" -> sessions.advance(row, "input", row.payload(), false);
            default -> null;
        });
        if (result.isEmpty()) {
            call.answer().send(messages.getMessage("v2.stale"));
        } else if ("closed".equals(result.get().state())) {
            call.answer().send(messages.getMessage("call.store.cancelled"));
        } else {
            call.answer().send(null);
            prompt(result.get(), call.output());
        }
    }

    @Override
    public void reply(InteractionSession session, Member member, Message message, TelegramOutput output) {
        int count;
        try {
            count = sessions.withReply(session, row -> {
                String[] target = row.payload().split(":", 2);
                var added = calls.withOpenCall(member, row.chatId(), target[0], Integer.parseInt(target[1]),
                        CallType.STORE, event -> shopping.add(member.getHousehold(), member, message.getText()).size());
                sessions.advance(row, "closed", row.payload(), true);
                return added.orElse(-1);
            }).orElse(-2);
        } catch (IllegalArgumentException failure) {
            output.send(session.chatId(), messages.getMessage("shopping.invalid"), null);
            return;
        }
        String key = count == -2 ? "v2.promptExpired" : count == -1 ? "call.ended" : "shopping.added";
        output.send(session.chatId(), messages.getMessage(key, count), null);
    }

    private void prompt(InteractionSession session, TelegramOutput output) {
        views.send(session, kind(), messages.getMessage("call.store.need"), List.of(
                new MenuViews.Button("v2.retry", "retry"), new MenuViews.Button("menu.cancel", "cancel")), output);
        var sent = output.send(session.chatId(), messages.getMessage("call.store.prompt"),
                ForceReplyKeyboard.builder().forceReply(true).build());
        if (sent != null && sent.getMessageId() != null) {
            sessions.bindPrompt(session, sent.getMessageId());
        }
    }
}
