package kz.homebot.bot;

import kz.homebot.bot.menu.CookingMenu;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@Profile({"dev", "prod"})
public class CookingDeliveryJob {
    private final HomeTelegramBot bot;
    private final CookingMenu cooking;

    public CookingDeliveryJob(HomeTelegramBot bot, CookingMenu cooking) {
        this.bot = bot;
        this.cooking = cooking;
    }

    @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
    public void deliver() {
        cooking.retryAnnouncements(bot.output());
    }
}
