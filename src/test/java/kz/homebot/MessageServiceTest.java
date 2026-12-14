package kz.homebot;

import kz.homebot.config.AppConfig;
import kz.homebot.service.MessageService;
import org.junit.jupiter.api.Test;
import org.springframework.context.MessageSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MessageServiceTest {

    private final MessageSource messageSource = new AppConfig().messageSource();
    private final MessageService messageService = new MessageService(messageSource);

    @Test
    void shouldLoadKazakhCommandDescriptions() {
        assertEquals("Бастау", messageService.getMessage("command.start.description"));
        assertEquals("Шығын қосу", messageService.getMessage("command.shygyn.description"));
        assertEquals("Кім кімге қарыз", messageService.getMessage("command.qaryz.description"));
        assertEquals("Баланс", messageService.getMessage("command.balans.description"));
        assertEquals("Төлемді растауды сұрау", messageService.getMessage("command.tolem.description"));
        assertEquals("Жазбаны өшіру", messageService.getMessage("command.oshiru.description"));
    }

    @Test
    void shouldLoadKazakhGreeting() {
        String greeting = messageService.getMessage("bot.start.greeting");
        assertNotNull(greeting);
        assertTrue(greeting.contains("Сәлем!"));
        assertTrue(greeting.contains("Мен Ақтөспін"), greeting);
        assertTrue(greeting.contains("Әуп-әуп!"), greeting);
    }

    @Test
    void shouldShowAktosInTheMenuAndKeepHelpCommands() {
        assertTrue(messageService.getMessage("menu.title").contains("Ақтөс"));
        String help = messageService.getMessage("bot.komek.text");
        assertTrue(help.startsWith("Ақтөс"), help);
        assertTrue(help.contains("/shygyn") && help.contains("/kezek"), help);
    }

    @Test
    void shouldKeepTheInitiatorAndAddWarmInvitations() {
        String tea = messageService.getMessage("call.tea", "Асан");
        String ready = messageService.getMessage("cooking.ready", "Әлия");
        String play = messageService.getMessage("call.play", "Марат", "FIFA");

        assertTrue(tea.contains("Асан") && tea.contains("Шай ішеміз бе?"), tea);
        assertTrue(ready.contains("Әлия") && ready.contains("Әуп-әуп, асқа келіңдер!"), ready);
        assertTrue(play.contains("Марат") && play.contains("FIFA") && play.contains("Кім қосылады?"), play);
    }
}
