package kz.homebot.bot;

import kz.homebot.bot.menu.CallAnnouncements;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@Profile({"dev", "prod"})
public class CallDeliveryJob {
    private final HomeTelegramBot bot;
    private final CallAnnouncements announcements;

    public CallDeliveryJob(HomeTelegramBot bot, CallAnnouncements announcements) {
        this.bot = bot;
        this.announcements = announcements;
    }

    @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
    public void deliver() {
        announcements.retry(bot.output());
    }
}
