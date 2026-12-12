package kz.homebot.bot;

import kz.homebot.config.Limits;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.telegram.telegrambots.meta.api.methods.AnswerCallbackQuery;
import org.telegram.telegrambots.meta.api.methods.send.SendMessage;
import org.telegram.telegrambots.meta.api.methods.send.SendPhoto;
import org.telegram.telegrambots.meta.api.methods.send.SendSticker;
import org.telegram.telegrambots.meta.api.methods.updatingmessages.EditMessageText;
import org.telegram.telegrambots.meta.api.objects.InputFile;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.ReplyKeyboard;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.exceptions.TelegramApiException;
import org.telegram.telegrambots.meta.generics.TelegramClient;

public class TelegramOutput {
    private static final Logger log = LoggerFactory.getLogger(TelegramOutput.class);
    private final TelegramClient client;

    public TelegramOutput(TelegramClient client) {
        this.client = client;
    }

    public void answer(String id, String text) {
        try {
            client.execute(AnswerCallbackQuery.builder().callbackQueryId(id).text(text).build());
        } catch (TelegramApiException e) {
            log.debug("Could not answer callback: {}", e.getClass().getSimpleName());
        }
    }

    public boolean photo(long chatId, String fileId, String caption) {
        try {
            client.execute(SendPhoto.builder().chatId(chatId).photo(new InputFile(fileId)).caption(caption).build());
            return true;
        } catch (TelegramApiException e) {
            log.warn("Could not send receipt photo to {}: {}", chatId, e.getClass().getSimpleName());
            return false;
        }
    }

    public Integer sticker(long chatId, String fileId) {
        try {
            var sent = client.execute(SendSticker.builder().chatId(chatId).sticker(new InputFile(fileId))
                    .disableNotification(true).build());
            return sent == null ? null : sent.getMessageId();
        } catch (TelegramApiException failure) {
            log.warn("Could not send optional sticker: {}", failure.getClass().getSimpleName());
            return null;
        }
    }

    public Message send(Long chatId, String text, ReplyKeyboard keyboard) {
        if (text.length() > Limits.TELEGRAM_MESSAGE) {
            int end = Limits.TELEGRAM_MESSAGE - 1;
            if (Character.isHighSurrogate(text.charAt(end - 1))) {
                end--;
            }
            text = text.substring(0, end) + "…";
        }
        try {
            return client.execute(SendMessage.builder().chatId(chatId).text(text).replyMarkup(keyboard).build());
        } catch (TelegramApiException e) {
            log.warn("Could not send message to {}: {}", chatId, e.getClass().getSimpleName());
            return null;
        }
    }

    public void edit(long chatId, int messageId, String text, InlineKeyboardMarkup keyboard) {
        try {
            client.execute(EditMessageText.builder().chatId(chatId).messageId(messageId).text(text)
                    .replyMarkup(keyboard).build());
        } catch (TelegramApiException failure) {
            log.debug("Could not update message in {}: {}", chatId, failure.getClass().getSimpleName());
        }
    }
}
