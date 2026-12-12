package kz.homebot;

import kz.homebot.bot.*;
import kz.homebot.bot.callback.CallbackRouter;
import kz.homebot.bot.interaction.InteractionReplyRouter;
import kz.homebot.bot.menu.MenuViews;
import kz.homebot.domain.Member;
import kz.homebot.domain.PresenceStatus.State;
import kz.homebot.repository.ExpenseRepository;
import kz.homebot.repository.NoteRepository;
import kz.homebot.service.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.chat.Chat;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.ReplyKeyboard;

import java.util.ArrayList;
import java.util.List;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "spring.autoconfigure.exclude=org.telegram.telegrambots.longpolling.starter.TelegramBotStarterConfiguration",
        "spring.datasource.url=jdbc:h2:mem:clean_migration_startup;DB_CLOSE_DELAY=-1",
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate"
})
class HouseholdListCommandReliabilityTest {
    @MockBean HomeTelegramBot bot;
    @MockBean DigestJob digestJob;
    @Autowired MemberRegistrationService registration;
    @Autowired NoteService notes;
    @Autowired NoteRepository noteRows;
    @Autowired ChoreService chores;
    @Autowired ShoppingService shopping;
    @Autowired NoteHandler noteHandler;
    @Autowired ChoreHandler choreHandler;
    @Autowired ShoppingHandler shoppingHandler;
    @Autowired ExpenseRepository expenses;
    @Autowired MenuViews views;
    @Autowired CallbackRouter callbacks;
    @Autowired InteractionReplyRouter replies;
    @Autowired DeadlineService deadlines;
    @Autowired ExpenseService ledger;
    @Autowired PurchaseService purchases;
    @Autowired ReportHandler reportCommand;
    @Autowired PresenceService presence;
    @Autowired DinnerPollService dinner;
    @Autowired HouseholdSettingsService settings;

    @Test
    void dinnerPollIsUniqueAndVotesChangeOnlyInTheOriginalHouseholdBeforeDinner() throws Exception {
        long chat = -953L;
        var ali = registration.registerMember(chat, "Home", 953L, "Ali", null);
        var dana = registration.registerMember(chat, "Home", 954L, "Dana", null);
        var outsider = registration.registerMember(-954L, "Other", 954L, "Dana", null);
        var preferences = settings.forHousehold(ali.getHousehold().getId());
        assertThat(settings.changeTime(ali, preferences.version(), HouseholdSettingsService.TimeSetting.DINNER,
                java.time.LocalTime.of(20, 30))).isTrue();
        var now = Instant.parse("2026-12-12T15:15:00Z");
        assertThat(dinner.start(outsider, chat, now).status()).isEqualTo(DinnerPollService.StartStatus.DENIED);

        DinnerPollService.Start created;
        try (var executor = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var gate = new java.util.concurrent.CountDownLatch(1);
            var first = executor.submit(() -> { gate.await(); return dinner.start(ali, chat, now); });
            var second = executor.submit(() -> { gate.await(); return dinner.start(dana, chat, now); });
            gate.countDown();
            var starts = List.of(first.get(5, java.util.concurrent.TimeUnit.SECONDS),
                    second.get(5, java.util.concurrent.TimeUnit.SECONDS));
            assertThat(starts).extracting(DinnerPollService.Start::status).containsExactlyInAnyOrder(
                    DinnerPollService.StartStatus.CREATED, DinnerPollService.StartStatus.EXISTS);
            created = starts.stream().filter(start -> start.token() != null).findFirst().orElseThrow();
        }

        String token = created.token();
        dinner.announced(token, 951);
        var yes = DinnerPollService.Choice.YES;
        var no = DinnerPollService.Choice.NO;
        var unsure = DinnerPollService.Choice.UNSURE;
        assertThat(dinner.vote(outsider, -954L, 951, token, yes, now)).isEmpty();
        assertThat(dinner.vote(dana, chat, 952, token, yes, now)).isEmpty();
        assertThat(dinner.vote(dana, chat, 951, token, yes, now).orElseThrow().counts()).containsEntry(yes, 1);
        assertThat(dinner.vote(dana, chat, 951, token, no, now).orElseThrow().counts())
                .containsOnlyKeys(no).containsEntry(no, 1);
        assertThat(dinner.vote(ali, chat, 951, token, unsure, now).orElseThrow().counts()).containsEntry(unsure, 1);
        var ended = dinner.vote(ali, chat, 951, token, yes, now.plus(Duration.ofMinutes(15))).orElseThrow();
        assertThat(ended.ended()).isTrue();
        assertThat(ended.counts()).containsOnlyKeys(no, unsure);
        assertThat(dinner.start(dana, chat, now.plus(Duration.ofDays(1))).status())
                .isEqualTo(DinnerPollService.StartStatus.CREATED);
    }

    @Test
    void presenceIsVoluntaryHouseholdScopedAndExpiresWithoutKeepingHistory() {
        long chat = -949L;
        var ali = registration.registerMember(chat, "Home", 949L, "Ali", null);
        var dana = registration.registerMember(chat, "Home", 950L, "Dana", null);
        var outsider = registration.registerMember(-950L, "Other", 949L, "Ali", null);
        var output = new MenuOutput(chat);
        output.updates = 94900;
        views.main(ali, chat, "Menu", output);
        click(ali, output, ":other");
        click(ali, output, ":presence");
        click(ali, output, ":atHome");
        click(ali, output, ":view");
        assertThat(output.answer).contains("Ali үйде");
        assertThat(output.text).doesNotContain("Ali");
        click(ali, output, ":away");
        click(ali, output, ":view");
        assertThat(output.answer).contains("Ali сыртта");
        click(ali, output, ":clear");
        click(ali, output, ":view");
        assertThat(output.answer).contains("ешкім");

        var now = Instant.parse("2026-12-12T12:00:00Z");
        assertThat(presence.set(dana, chat, State.HOME, now)).isTrue();
        assertThat(presence.set(dana, chat, State.AWAY, now)).isTrue();
        assertThat(presence.set(outsider, chat, State.HOME, now)).isFalse();
        assertThat(presence.active(outsider, chat, now)).isEmpty();
        assertThat(presence.active(ali, chat, now)).singleElement().satisfies(status -> {
            assertThat(status.state()).isEqualTo(State.AWAY);
            assertThat(status.name()).isEqualTo("Dana");
            assertThat(status.expiresAt()).isEqualTo(now.plus(Duration.ofHours(12)));
        });
        var expiry = now.plus(Duration.ofHours(12));
        assertThat(presence.active(ali, chat, expiry)).isEmpty();
        assertThat(presence.removeExpired(expiry)).isEqualTo(1);
        assertThat(presence.removeExpired(expiry)).isZero();
    }

    @Test
    void helperMenusUseCommandValidationAndLedgerTotals() {
        long chat = -947L;
        var ali = registration.registerMember(chat, "Home", 947L, "Ali", null);
        var dana = registration.registerMember(chat, "Home", 948L, "Dana", null);
        var household = ali.getHousehold();
        var home = new MenuOutput(chat);
        home.updates = 94700;
        views.main(ali, chat, "Menu", home);
        click(ali, home, ":other");
        click(ali, home, ":deadlines");
        assertThat(home.text).contains("Төлем мерзімі жоқ");
        click(ali, home, ":add");
        reply(ali, home, "32 - Invalid");
        assertThat(home.text).contains("1–31");
        assertThat(deadlines.upcoming(household, java.time.LocalDate.now())).isEmpty();
        views.main(ali, chat, "Menu", home);
        click(ali, home, ":other");
        click(ali, home, ":deadlines");
        click(ali, home, ":add");
        reply(ali, home, "31 - Internet");
        assertThat(home.text).contains("Internet");
        var deadline = deadlines.upcoming(household, java.time.LocalDate.now()).getFirst();
        click(ali, home, ":del:" + Long.toString(deadline.getId(), 36));
        click(ali, home, ":confirm");
        assertThat(deadlines.upcoming(household, java.time.LocalDate.now())).isEmpty();

        views.main(ali, chat, "Menu", home);
        click(ali, home, ":other");
        click(ali, home, ":random");
        click(ali, home, ":tandau");
        reply(ali, home, "tea");
        assertThat(home.text).contains("2–10");
        views.main(ali, chat, "Menu", home);
        click(ali, home, ":other");
        click(ali, home, ":random");
        click(ali, home, ":kim");
        assertThat(home.text).containsAnyOf("Ali", "Dana");

        var shared = PurchaseDraft.EMPTY.input(null, "Shared tea", null).price(new BigDecimal("52.00"));
        purchases.confirm(ali, "947" + "a".repeat(29), shared);
        purchases.confirm(ali, "947" + "b".repeat(29), shared.sharing(true, null));
        ledger.addExpense(household, ali, new BigDecimal("10.00"), "Historic expense");
        ledger.recordRepayment(household, dana, ali, new BigDecimal("5.00"), "Repayment");
        List<String> report = new ArrayList<>();
        reportCommand.handle(command(chat, ali.getTelegramUserId(), "Ali", "esep", "", report));
        views.main(ali, chat, "Menu", home);
        click(ali, home, ":finance");
        click(ali, home, ":report");
        assertThat(home.text).isEqualTo(report.getFirst()).contains("62", "Historic expense").doesNotContain("Repayment");
    }

    @Test
    void householdMenusPageListsAndKeepWritesScoped() {
        long chat = -945L;
        var ali = registration.registerMember(chat, "Home", 945L, "Ali", null);
        var dana = registration.registerMember(chat, "Home", 946L, "Dana", null);
        var foreign = registration.registerMember(-946L, "Other", 945L, "Ali", null);
        var foreignItem = shopping.add(foreign.getHousehold(), foreign, "foreign").getFirst();
        var home = new MenuOutput(chat);
        views.main(ali, chat, "Menu", home);
        click(ali, home, ":other");
        click(ali, home, ":shopping");
        assertThat(home.text).contains("Тізім бос");
        click(ali, home, ":add");
        reply(dana, home, "wrong user");
        assertThat(shopping.open(ali.getHousehold())).isEmpty();
        reply(ali, home, "milk, bread, apples, salt, tea, rice");
        assertThat(home.text).contains("milk", "Ali").doesNotContain("rice");
        click(ali, home, ":p1");
        assertThat(home.text).contains("rice").doesNotContain("milk");
        click(ali, home, ":p0");
        long expenseCount = expenses.count();
        String buy = home.button(":").replaceFirst(":buy:[0-9a-z]+$", ":buy:" + Long.toString(foreignItem.getId(), 36));
        press(ali, home, buy);
        assertThat(shopping.open(foreign.getHousehold())).extracting(item -> item.getText()).containsExactly("foreign");
        click(ali, home, ":p1");
        click(ali, home, ":");
        assertThat(shopping.open(ali.getHousehold())).hasSize(5);
        assertThat(expenses.count()).isEqualTo(expenseCount);

        var note = notes.add(ali.getHousehold(), ali, "Shared note");
        views.main(dana, chat, "Menu", home);
        click(dana, home, ":other");
        click(dana, home, ":notes");
        assertThat(home.text).contains("Shared note", "Ali");
        assertThat(home.buttons).noneMatch(data -> data.contains(":del:"));
        views.main(ali, chat, "Menu", home);
        click(ali, home, ":other");
        click(ali, home, ":notes");
        click(ali, home, ":del:" + Long.toString(note.getId(), 36));
        click(ali, home, ":confirm");
        assertThat(noteRows.findById(note.getId()).orElseThrow().isDeleted()).isTrue();

        chores.add(ali.getHousehold(), ali, "Cleaned table");
        views.main(dana, chat, "Menu", home);
        click(dana, home, ":other");
        click(dana, home, ":chores");
        click(dana, home, ":last");
        reply(dana, home, "table");
        assertThat(home.text).contains("Соңғы рет", "Cleaned table", "Ali");
    }

    private void click(Member member, MenuOutput output, String action) {
        press(member, output, output.button(action));
    }

    private void press(Member member, MenuOutput output, String data) {
        var query = new CallbackQuery();
        query.setId("list-menu-" + ++output.updates);
        query.setFrom(new User(member.getTelegramUserId(), member.getDisplayName(), false));
        query.setMessage(output.message);
        query.setData(data);
        var update = new Update();
        update.setUpdateId(output.updates);
        update.setCallbackQuery(query);
        callbacks.route("test_bot", update, output);
    }

    private void reply(Member member, MenuOutput output, String input) {
        var message = new Message();
        message.setChat(output.message.getChat());
        message.setFrom(new User(member.getTelegramUserId(), member.getDisplayName(), false));
        message.setReplyToMessage(output.message);
        message.setText(input);
        replies.route(message, output);
    }

    private static class MenuOutput extends TelegramOutput {
        private final long chat;
        private int updates = 94000;
        private int messageId;
        private Message message;
        private String text;
        private String answer;
        private List<String> buttons;

        MenuOutput(long chat) {
            super(null);
            this.chat = chat;
        }

        @Override public void answer(String id, String text) { answer = text; }

        @Override public Message send(Long chatId, String text, ReplyKeyboard keyboard) {
            assertThat(chatId).isEqualTo(chat);
            this.text = text;
            buttons = keyboard instanceof InlineKeyboardMarkup markup ? markup.getKeyboard().stream()
                    .flatMap(List::stream).map(button -> button.getCallbackData()).toList() : List.of();
            message = new Message();
            message.setChat(new Chat(chat, "group"));
            message.setMessageId(++messageId);
            var bot = new User(1L, "Bot", true);
            bot.setUserName("test_bot");
            message.setFrom(bot);
            return message;
        }

        String button(String action) {
            return buttons.stream().filter(data -> action.equals(":") ? data.contains(":buy:") : data.endsWith(action))
                    .findFirst().orElseThrow(() -> new AssertionError("Missing button " + action + " in " + buttons));
        }
    }

    @Test
    void detachedAuthorsAndChoreMembersRenderAndAnotherAuthorCannotDelete() {
        var ali = registration.registerMember(-941L, "Home", 941L, "Ali", null);
        var dana = registration.registerMember(-941L, "Home", 942L, "Dana", null);
        var note = notes.add(ali.getHousehold(), ali, "Shared note");
        chores.add(ali.getHousehold(), ali, "Cleaned table");
        List<String> replies = new ArrayList<>();

        noteHandler.handle(command(-941L, 942L, "Dana", "jazba", "", replies));
        choreHandler.handle(command(-941L, 942L, "Dana", "ister", "", replies));
        choreHandler.handle(command(-941L, 942L, "Dana", "songy", "table", replies));
        noteHandler.handle(command(-941L, 942L, "Dana", "jazba_oshiru", note.getId().toString(), replies));

        assertThat(replies.get(0)).contains("Ali", "Shared note");
        assertThat(replies.get(1)).contains("Ali", "Cleaned table");
        assertThat(replies.get(2)).contains("Ali", "Cleaned table");
        assertThat(noteRows.findById(note.getId()).orElseThrow().isDeleted()).isFalse();
        assertThat(replies.get(3)).contains("рұқсатың жоқ");
        assertThat(dana.getId()).isNotEqualTo(ali.getId());
    }

    @Test
    void boughtShoppingItemNeverCreatesExpenseAndCannotBeBoughtAcrossHouseholds() {
        var buyer = registration.registerMember(-942L, "Home", 943L, "Buyer", null);
        var outsider = registration.registerMember(-943L, "Other", 944L, "Outsider", null);
        var item = shopping.add(buyer.getHousehold(), buyer, "milk").get(0);
        List<String> replies = new ArrayList<>();

        shoppingHandler.handle(command(-943L, 944L, "Outsider", "satyp", item.getId().toString(), replies));
        shoppingHandler.handle(command(-942L, 943L, "Buyer", "satyp", item.getId().toString(), replies));

        assertThat(replies).hasSize(2);
        assertThat(shopping.open(buyer.getHousehold())).isEmpty();
        assertThat(outsider.getHousehold().getId()).isNotEqualTo(buyer.getHousehold().getId());
    }

    private CommandContext command(long chat, long user, String name, String cmd, String args, List<String> replies) {
        return new CommandContext(chat, "group", new Sender(user, name, null), cmd, args,
                List.of(), replies::add);
    }
}
