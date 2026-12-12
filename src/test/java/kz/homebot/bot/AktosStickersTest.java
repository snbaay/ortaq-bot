package kz.homebot.bot;

import kz.homebot.service.CallService.CallType;
import kz.homebot.service.NotificationService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AktosStickersTest {
    @Test
    void missingAndInvalidFilesDoNotClaimDelivery() {
        var notifications = mock(NotificationService.class);
        var output = mock(TelegramOutput.class);
        var config = new MockEnvironment().withProperty("bot.aktos.stickers.tea", "https://example.com/sticker");
        var stickers = new AktosStickers(config, notifications);

        stickers.announcement(1, -100, 7, CallType.TEA, output);
        stickers.announcement(1, -100, 8, CallType.URGENT, output);
        stickers.privateGreeting(10, output);

        verifyNoInteractions(notifications, output);
    }

    @Test
    void aDeliveredCallUsesItsConfiguredStickerAndRecordsSendFailure() {
        var notifications = mock(NotificationService.class);
        var output = mock(TelegramOutput.class);
        var config = new MockEnvironment().withProperty("bot.aktos.stickers.tea", "test_tea_sticker");
        var stickers = new AktosStickers(config, notifications);
        when(notifications.claimSticker(eq(1L), eq(-100L), eq("call:7"), any())).thenReturn(Optional.of("claim"));
        when(output.sticker(-100, "test_tea_sticker")).thenReturn(null);

        stickers.announcement(1, -100, 7, CallType.TEA, output);
        stickers.announcement(1, -100, 8, CallType.GUESTS, output);

        verify(output).sticker(-100, "test_tea_sticker");
        verify(notifications).finish("claim", null);
    }
}
