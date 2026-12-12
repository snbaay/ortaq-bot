package kz.homebot.bot;

import kz.homebot.service.CallService.CallType;
import kz.homebot.service.NotificationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.time.Instant;

@Component
public class AktosStickers {
    private static final Logger log = LoggerFactory.getLogger(AktosStickers.class);
    private static final String PREFIX = "bot.aktos.stickers.";
    private final Environment environment;
    private final NotificationService notifications;

    public AktosStickers(Environment environment, NotificationService notifications) {
        this.environment = environment;
        this.notifications = notifications;
    }

    public void announcement(long household, long chat, long id, CallType type, TelegramOutput output) {
        Event event = switch (type) {
            case TEA -> Event.TEA;
            case STORE -> Event.STORE;
            case PLAY -> Event.PLAY;
            case URGENT -> Event.URGENT;
            default -> null;
        };
        if (event != null) group(household, chat, event, "call:" + id, output);
    }

    public void group(long household, long chat, Event event, String key, TelegramOutput output) {
        String file = configuredFile(event);
        if (file == null) return;
        try {
            notifications.claimSticker(household, chat, key, Instant.now()).ifPresent(delivery -> {
                Integer messageId = null;
                try {
                    messageId = output.sticker(chat, file);
                } finally {
                    notifications.finish(delivery, messageId);
                }
            });
        } catch (RuntimeException failure) {
            log.warn("Optional sticker {} failed: {}", event, failure.getClass().getSimpleName());
        }
    }

    public void privateGreeting(long chat, TelegramOutput output) {
        String file = configuredFile(Event.GREETING);
        if (file == null) return;
        try {
            output.sticker(chat, file);
        } catch (RuntimeException failure) {
            log.warn("Optional sticker {} failed: {}", Event.GREETING, failure.getClass().getSimpleName());
        }
    }

    private String configuredFile(Event event) {
        String value = environment.getProperty(PREFIX + event.key, "").strip();
        return value.matches("[A-Za-z0-9_=-]{1,512}") ? value : null;
    }

    public enum Event {
        GREETING("greeting"), THOUGHTFUL("thoughtful"), TEA("tea"), READY("food-ready"),
        STORE("store"), PLAY("play"), NIGHT("night"), URGENT("urgent");

        private final String key;

        Event(String key) {
            this.key = key;
        }
    }
}
