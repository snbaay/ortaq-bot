package kz.homebot.bot;

import kz.homebot.service.MessageService;
import kz.homebot.service.CookingEventService;
import kz.homebot.service.PrivateAlertService;
import kz.homebot.bot.menu.MenuViews;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.List;
import java.time.LocalDate;

@Component
public class StartHelpHandler implements CommandHandler {

    private final MessageService messageService;

    private final MenuViews menus;
    private final PrivateAlertService privateAlerts;
    private final AktosStickers stickers;

    public StartHelpHandler(MessageService messageService) {
        this(messageService, null, null, null);
    }

    @Autowired
    public StartHelpHandler(MessageService messageService, MenuViews menus, PrivateAlertService privateAlerts,
                            AktosStickers stickers) {
        this.messageService = messageService;
        this.menus = menus;
        this.privateAlerts = privateAlerts;
        this.stickers = stickers;
    }

    @Override
    public List<String> commands() {
        return List.of("start", "komek");
    }

    @Override
    public void handle(CommandContext ctx) {
        boolean start = "start".equalsIgnoreCase(ctx.command());
        boolean firstPrivateStart = start && "private".equals(ctx.chatType()) && ctx.source() != null && privateAlerts != null
                && privateAlerts.recordStart(ctx.sender().id(), ctx.chatId());
        String text = messageService.getMessage(start ? "bot.start.greeting" : "bot.komek.text");
        if (menus != null && ctx.source() != null && ctx.isGroup() && ctx.source().member() != null) {
            var member = ctx.source().member();
            var output = ctx.source().output();
            var sent = start ? menus.main(member, ctx.chatId(), text, output)
                    : menus.withMainButton(member, ctx.chatId(), text, output);
            if (sent != null && sent.getMessageId() != null) {
                var event = start ? AktosStickers.Event.GREETING : AktosStickers.Event.THOUGHTFUL;
                String key = start ? "greeting" : "help:" + LocalDate.now(CookingEventService.ZONE);
                stickers.group(member.getHousehold().getId(), ctx.chatId(), event, key, output);
            }
        } else if (menus != null && ctx.source() != null && !ctx.isGroup()) {
            var sent = menus.privateHelp(ctx.chatId(), text, ctx.source().output());
            if (firstPrivateStart && sent != null && sent.getMessageId() != null) {
                stickers.privateGreeting(ctx.chatId(), ctx.source().output());
            }
        } else {
            ctx.reply(text);
        }
    }
}
