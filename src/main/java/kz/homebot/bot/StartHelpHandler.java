package kz.homebot.bot;

import kz.homebot.service.MessageService;
import kz.homebot.service.PrivateAlertService;
import kz.homebot.bot.menu.MenuViews;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class StartHelpHandler implements CommandHandler {

    private final MessageService messageService;

    private final MenuViews menus;
    private final PrivateAlertService privateAlerts;

    public StartHelpHandler(MessageService messageService) {
        this(messageService, null, null);
    }

    @Autowired
    public StartHelpHandler(MessageService messageService, MenuViews menus, PrivateAlertService privateAlerts) {
        this.messageService = messageService;
        this.menus = menus;
        this.privateAlerts = privateAlerts;
    }

    @Override
    public List<String> commands() {
        return List.of("start", "komek");
    }

    @Override
    public void handle(CommandContext ctx) {
        boolean start = "start".equalsIgnoreCase(ctx.command());
        if (start && "private".equals(ctx.chatType()) && ctx.source() != null && privateAlerts != null) {
            privateAlerts.recordStart(ctx.sender().id(), ctx.chatId());
        }
        String text = messageService.getMessage(start ? "bot.start.greeting" : "bot.komek.text");
        if (menus != null && ctx.source() != null && ctx.isGroup() && ctx.source().member() != null && start) {
            menus.main(ctx.source().member(), ctx.chatId(), text, ctx.source().output());
        } else if (menus != null && ctx.source() != null && !ctx.isGroup()) {
            menus.privateHelp(ctx.chatId(), text, ctx.source().output());
        } else {
            ctx.reply(text);
        }
    }
}
