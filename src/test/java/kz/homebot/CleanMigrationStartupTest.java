package kz.homebot;

import kz.homebot.bot.HomeTelegramBot;
import kz.homebot.bot.CommandContext;
import kz.homebot.bot.CookingHandler;
import kz.homebot.bot.RepaymentHandler;
import kz.homebot.bot.Sender;
import kz.homebot.bot.TelegramOutput;
import kz.homebot.bot.callback.CallbackRouter;
import kz.homebot.bot.interaction.InteractionReplyRouter;
import kz.homebot.bot.menu.MenuViews;
import kz.homebot.domain.Member;
import kz.homebot.service.DigestJob;
import kz.homebot.service.BalanceService;
import kz.homebot.service.MonthlyReportService;
import kz.homebot.service.HouseholdSettingsService;
import kz.homebot.service.NotificationService;
import kz.homebot.service.CookingScheduleService;
import kz.homebot.service.CookingEventService;
import kz.homebot.service.MemberRegistrationService;
import kz.homebot.service.PurchaseDraft;
import kz.homebot.service.PurchaseService;
import kz.homebot.service.ExpenseService;
import kz.homebot.service.ShoppingService;
import kz.homebot.service.RepaymentRequestService;
import kz.homebot.service.RepaymentRequestService.Decision;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;

import org.telegram.telegrambots.meta.api.objects.CallbackQuery;
import org.telegram.telegrambots.meta.api.objects.Update;
import org.telegram.telegrambots.meta.api.objects.User;
import org.telegram.telegrambots.meta.api.objects.chat.Chat;
import org.telegram.telegrambots.meta.api.objects.message.Message;
import org.telegram.telegrambots.meta.api.objects.replykeyboard.InlineKeyboardMarkup;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.YearMonth;
import java.util.Locale;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@SpringBootTest(properties = {
        "spring.autoconfigure.exclude=org.telegram.telegrambots.longpolling.starter.TelegramBotStarterConfiguration",
        "spring.datasource.url=jdbc:h2:mem:clean_migration_startup;DB_CLOSE_DELAY=-1",
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate"
})
class CleanMigrationStartupTest {
    @MockBean HomeTelegramBot bot;
    @MockBean DigestJob digestJob;
    @Autowired JdbcTemplate jdbc;
    @Autowired MemberRegistrationService registration;
    @Autowired PurchaseService purchases;
    @Autowired ShoppingService shopping;
    @Autowired ExpenseService expenses;
    @Autowired BalanceService ledgerBalances;
    @Autowired MonthlyReportService ledgerReports;
    @Autowired RepaymentRequestService repayments;
    @Autowired RepaymentHandler repaymentCommand;
    @Autowired MenuViews menus;
    @Autowired CookingHandler cooking;
    @Autowired CookingScheduleService schedules;
    @Autowired CookingEventService cookingEvents;
    @Autowired CallbackRouter callbacks;
    @Autowired InteractionReplyRouter promptReplies;
    @Autowired HouseholdSettingsService routineSettings;
    @Autowired NotificationService routineNotifications;

    @Test
    void distinctStickerEventsCanSendBackToBackWhileReplaysAreSuppressed() {
        var host = registration.registerMember(-964L, "Home", 964L, "Host", null);
        long household = host.getHousehold().getId();
        var afternoon = Instant.parse("2026-12-12T08:00:00Z");
        assertThat(routineNotifications.claimSticker(household, -965L, "greeting", afternoon)).isEmpty();
        var greeting = routineNotifications.claimSticker(household, -964L, "greeting", afternoon).orElseThrow();
        routineNotifications.finish(greeting, 94);
        var tea = routineNotifications.claimSticker(household, -964L, "call:2", afternoon.plusSeconds(1)).orElseThrow();
        routineNotifications.finish(tea, 95);
        var restarted = new NotificationService(jdbc, routineSettings, schedules);
        assertThat(restarted.claimSticker(household, -964L, "greeting", afternoon.plusSeconds(2))).isEmpty();
        assertThat(restarted.claimSticker(household, -964L, "call:2", afternoon.plusSeconds(2))).isEmpty();
        assertThat(restarted.claimSticker(household, -964L, "call:3", afternoon.plusSeconds(10 * 3600))).isEmpty();
    }

    @Test
    void routineClaimsSurviveRestartAndRespectLegacyCutoverAndQuietHours() {
        var ali = registration.registerMember(-960L, "Home", 960L, "Ali", null);
        var household = ali.getHousehold();
        var now = LocalDateTime.of(2026, 12, 12, 9, 0);
        var due = List.of(new NotificationService.DueDeadline(1, "Today", 0),
                new NotificationService.DueDeadline(2, "Tomorrow", 1),
                new NotificationService.DueDeadline(3, "In three days", 3));
        var first = routineNotifications.morning(household, now, due);
        assertThat(first.morningId()).isNotNull();
        assertThat(first.deadlines()).extracting(NotificationService.DeadlineDelivery::deadline)
                .containsExactlyElementsOf(due);
        routineNotifications.finishMorning(household.getId(), now.toLocalDate(), first, 77);
        var settings = routineSettings.forHousehold(household.getId());
        var restarted = new NotificationService(jdbc, routineSettings, schedules);
        assertThat(restarted.morning(household, now, due).isEmpty()).isTrue();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM notification_delivery WHERE household_id = ?
                AND state = 'SENT' AND telegram_message_id = 77
                """, Integer.class, household.getId())).isEqualTo(4);

        var legacy = registration.registerMember(-961L, "Legacy", 961L, "Dana", null).getHousehold();
        jdbc.update("UPDATE household SET last_digest_date = ? WHERE id = ?", now.toLocalDate(), legacy.getId());
        assertThat(routineNotifications.morning(legacy, now, due).isEmpty()).isTrue();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM notification_delivery WHERE household_id = ? AND state = 'SKIPPED'
                """, Integer.class, legacy.getId())).isEqualTo(4);

        var night = now.toLocalDate().atTime(23, 15);
        assertThat(routineNotifications.night(household, night)).isEmpty();
        assertThat(routineSettings.changeSwitch(ali, settings.version(), HouseholdSettingsService.Switch.NIGHT, true)).isTrue();
        assertThat(routineNotifications.night(household, night)).isEmpty();
        int version = routineSettings.forHousehold(household.getId()).version();
        assertThat(routineSettings.changeQuietHours(ali, version, LocalTime.MIDNIGHT, LocalTime.of(7, 0))).isTrue();
        assertThat(restarted.night(household, night)).isEmpty();
        var nextNight = restarted.night(household, night.plusDays(1)).orElseThrow();
        routineNotifications.finish(nextNight, 78);
        assertThat(restarted.night(household, night.plusDays(1))).isEmpty();
    }

    @Test
    void undoingV2PurchasesAndRepaymentsRestoresTheHistoricalBalanceReportAndHistory() {
        long chat = -962L;
        var ali = registration.registerMember(chat, "Ledger", 962L, "Ali", null);
        var dana = registration.registerMember(chat, "Ledger", 963L, "Dana", null);
        var household = ali.getHousehold();
        var oldExpense = expenses.addExpense(household, ali, new BigDecimal("22.00"), "Historical groceries").expense();
        var oldSettlement = expenses.recordRepayment(household, dana, ali, new BigDecimal("4.00"), "Historical repayment");
        var date = YearMonth.from(oldExpense.getCreatedAt());
        var originalBalances = ledgerBalances.getBalances(household);
        assertThat(ledgerReports.report(household, date).total()).isEqualByComparingTo("22.00");

        var draft = PurchaseDraft.EMPTY.input("milk", "сүт", null).price(new BigDecimal("25.01"));
        var receipt = purchases.confirm(ali, "962" + "a".repeat(29), draft);
        assertThat(purchases.confirm(ali, "962" + "a".repeat(29), draft)).isEqualTo(receipt);
        assertThat(purchases.confirm(ali, "962" + "b".repeat(29), draft.sharing(true, null)).expenseId()).isNull();
        var due = repayments.submit(dana, ali.getId(), new BigDecimal("9.50"), "ledger-regression:1");
        repayments.delivered(due.id(), false, 961);
        var paid = repayments.decide(ali, chat, due.token(), 961, Decision.ACCEPT).orElseThrow();
        assertThat(repayments.decide(ali, chat, due.token(), 961, Decision.ACCEPT).orElseThrow().expenseId())
                .isEqualTo(paid.expenseId());
        assertThat(ledgerReports.report(household, date).total()).isEqualByComparingTo("47.01");
        assertThat(expenses.getHistory(household)).extracting(expense -> expense.getId())
                .containsExactlyInAnyOrder(oldExpense.getId(), oldSettlement.getId(), receipt.expenseId(), paid.expenseId());
        assertThat(ledgerBalances.getBalances(household).values().stream().reduce(BigDecimal.ZERO, BigDecimal::add)).isZero();
        assertThat(jdbc.queryForList("""
                SELECT e.id FROM expense e LEFT JOIN expense_share s ON s.expense_id = e.id
                WHERE e.household_id = ? AND NOT e.deleted GROUP BY e.id, e.amount
                HAVING COALESCE(SUM(s.share_amount), 0) <> e.amount
                """, Long.class, household.getId())).isEmpty();

        var undo = repayments.correct(dana, paid.id(), "Wrong transfer", "ledger-regression:2").orElseThrow();
        repayments.delivered(undo.id(), false, 962);
        assertThat(repayments.decide(ali, chat, undo.token(), 962, Decision.ACCEPT).orElseThrow().status())
                .isEqualTo("CONFIRMED");
        assertThat(purchases.voidReceipt(ali, receipt.id())).isTrue();
        assertThat(ledgerBalances.getBalances(household)).isEqualTo(originalBalances);
        assertThat(ledgerReports.report(household, date).total()).isEqualByComparingTo("22.00");
        assertThat(expenses.getHistory(household)).extracting(expense -> expense.getId())
                .containsExactlyInAnyOrder(oldExpense.getId(), oldSettlement.getId());
    }

    @Test
    void racingConfirmationsReturnOneReceiptAndOneExactLedgerExpense() throws Exception {
        var buyer = registration.registerMember(-210L, "Purchase", 81L, "Buyer", null);
        registration.registerMember(-210L, "Purchase", 82L, "Roommate", null);
        var draft = PurchaseDraft.EMPTY.input("bread", "нан", null).price(new BigDecimal("10.01"));
        var go = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<PurchaseService.Receipt> confirm = () -> {
                go.await();
                return purchases.confirm(buyer, "a".repeat(32), draft);
            };
            var first = executor.submit(confirm);
            var second = executor.submit(confirm);
            go.countDown();
            var receipt = first.get(20, TimeUnit.SECONDS);
            assertThat(second.get(20, TimeUnit.SECONDS)).isEqualTo(receipt);
            assertThat(jdbc.queryForObject("SELECT count(*) FROM expense WHERE household_id = ?", Integer.class,
                    buyer.getHousehold().getId())).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT sum(share_amount) FROM expense_share WHERE expense_id = ?",
                    BigDecimal.class, receipt.expenseId())).isEqualByComparingTo("10.01");
        }
        assertThat(purchases.confirm(buyer, "b".repeat(32), draft.sharing(true, null)).expenseId()).isNull();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM expense WHERE household_id = ?", Integer.class,
                buyer.getHousehold().getId())).isEqualTo(1);
    }

    @Test
    void aShareWriteFailureRollsBackTheReceiptAndTheExpense() {
        var buyer = registration.registerMember(-211L, "Rollback", 81L, "Buyer", null);
        var draft = PurchaseDraft.EMPTY.input("bread", "нан", null).price(new BigDecimal("19.99"));
        jdbc.execute("ALTER TABLE expense_share ADD CONSTRAINT test_reject_share CHECK (share_amount <> 19.99)");
        try {
            assertThatThrownBy(() -> purchases.confirm(buyer, "c".repeat(32), draft)).isInstanceOf(RuntimeException.class);
        } finally {
            jdbc.execute("ALTER TABLE expense_share DROP CONSTRAINT test_reject_share");
        }
        long household = buyer.getHousehold().getId();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM expense WHERE household_id = ?", Integer.class, household)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM purchase WHERE household_id = ?", Integer.class, household)).isZero();
    }

    @Test
    void receiptsAndRecentPicksAreScopedAndExcludeVoids() {
        var buyer = registration.registerMember(-212L, "Receipt", 84L, "Buyer", null);
        var outsider = registration.registerMember(-213L, "Other", 84L, "Other", null);
        var draft = PurchaseDraft.EMPTY.sharing(true, null).attach(new PurchaseDraft.Photo("fake_file", "image/jpeg", 42));
        long id = 0;
        int key = 0;
        for (String item : java.util.List.of("нан", "сүт", "күріш", "сабын", "шай", "Нан", "өшкен")) {
            id = purchases.confirm(buyer, "%032x".formatted(++key),
                    draft.input(null, item, null).price(new BigDecimal("12.34"))).id();
        }
        jdbc.update("UPDATE purchase SET status = 'VOID' WHERE id = ?", id);
        assertThat(purchases.recent(buyer)).extracting(PurchaseService.RecentProduct::label)
                .containsExactly("Нан", "шай", "сабын", "күріш", "сүт");
        var receipt = purchases.receipt(buyer, id).orElseThrow();
        assertThat(receipt.total()).isEqualByComparingTo("12.34");
        assertThat(receipt.buyer()).isEqualTo("Buyer");
        assertThat(receipt.photo().fileId()).isEqualTo("fake_file");
        assertThat(receipt.lines()).extracting(PurchaseDraft.Line::label).containsExactly("өшкен");
        assertThat(purchases.receipt(outsider, id)).isEmpty();
        assertThat(purchases.recent(outsider)).isEmpty();
    }

    @Test
    void listMarkingAndBuyerOnlyVoidKeepTheLegacyLedgerConsistent() {
        var buyer = registration.registerMember(-214L, "List", 84L, "Buyer", null);
        var roommate = registration.registerMember(-214L, "List", 85L, "Roommate", null);
        var household = buyer.getHousehold();
        long listId = shopping.add(household, buyer, "сүт").getFirst().getId();
        var draft = PurchaseDraft.EMPTY.input("milk", "сүт", null).price(new BigDecimal("25.50"))
                .shopping(java.util.List.of(listId));
        var receipt = purchases.confirm(buyer, "d".repeat(32), draft);
        assertThat(shopping.open(household)).isEmpty();
        assertThat(shopping.buy(household, buyer, listId)).isFalse();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM purchase_shopping_item WHERE purchase_id = ?",
                Integer.class, receipt.id())).isEqualTo(1);

        assertThat(purchases.voidReceipt(roommate, receipt.id())).isFalse();
        assertThat(expenses.deleteEntryById(household, buyer, receipt.expenseId())).isEqualTo(ExpenseService.DeleteResult.MANAGED);
        assertThat(purchases.voidReceipt(buyer, receipt.id())).isTrue();
        assertThat(purchases.voidReceipt(buyer, receipt.id())).isTrue();
        assertThat(purchases.receipt(buyer, receipt.id()).orElseThrow().status()).isEqualTo("VOID");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM expense WHERE household_id = ? AND NOT deleted",
                Integer.class, household.getId())).isZero();
        assertThat(purchases.recent(buyer)).isEmpty();
    }

    @Test
    void pendingRepaymentNeedsItsRecipientAndRacingTapsPostExactlyOneSettlement() throws Exception {
        var sender = registration.registerMember(-215L, "Repay", 84L, "Sender", null);
        var recipient = registration.registerMember(-215L, "Repay", 85L, "Recipient", null);
        var other = registration.registerMember(-215L, "Repay", 86L, "Other", null);
        var remote = registration.registerMember(-216L, "Other", 85L, "Recipient", null);
        var amount = new BigDecimal("17.25");
        var pending = repayments.submit(sender, recipient.getId(), amount, "test_bot:100");
        assertThat(repayments.submit(sender, recipient.getId(), amount, "test_bot:100").id()).isEqualTo(pending.id());
        assertThat(pending.expenseId()).isNull();
        assertThat(expenses.getHistory(sender.getHousehold())).isEmpty();
        assertThat(repayments.claimDelivery(pending.id(), false)).isTrue();
        assertThat(repayments.claimDelivery(pending.id(), false)).isFalse();
        repayments.delivered(pending.id(), false, 15);
        assertThat(repayments.decide(sender, -215, pending.token(), 15, Decision.ACCEPT)).isEmpty();
        assertThat(repayments.decide(other, -215, pending.token(), 15, Decision.ACCEPT)).isEmpty();
        assertThat(repayments.decide(remote, -216, pending.token(), 15, Decision.ACCEPT)).isEmpty();
        assertThat(repayments.decide(recipient, -215, pending.token(), 16, Decision.ACCEPT)).isEmpty();
        assertThat(expenses.getHistory(sender.getHousehold())).isEmpty();

        var go = new CountDownLatch(1);
        RepaymentRequestService.Request accepted;
        try (var executor = Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<RepaymentRequestService.Request> accept = () -> {
                go.await();
                return repayments.decide(recipient, -215, pending.token(), 15, Decision.ACCEPT).orElseThrow();
            };
            var first = executor.submit(accept);
            var second = executor.submit(accept);
            go.countDown();
            accepted = first.get(20, TimeUnit.SECONDS);
            assertThat(second.get(20, TimeUnit.SECONDS).expenseId()).isEqualTo(accepted.expenseId());
        }
        assertThat(expenses.getHistory(sender.getHousehold())).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM expense_share WHERE expense_id = ?", Integer.class,
                accepted.expenseId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT share_amount FROM expense_share WHERE expense_id = ? AND member_id = ?",
                BigDecimal.class, accepted.expenseId(), recipient.getId())).isEqualByComparingTo(amount);

        assertThat(expenses.deleteEntryById(sender.getHousehold(), sender, accepted.expenseId())).isEqualTo(ExpenseService.DeleteResult.MANAGED);
        assertThat(repayments.forExpense(other, accepted.expenseId())).isEmpty();
        var proposed = repayments.correct(sender, accepted.id(), "duplicate", "test_bot:101").orElseThrow();
        assertThat(repayments.correct(recipient, accepted.id(), "other", "test_bot:102")).isEmpty();
        repayments.delivered(proposed.id(), false, 21);
        assertThat(repayments.decide(recipient, -215, proposed.token(), 21, Decision.REJECT).orElseThrow().status())
                .isEqualTo("REJECTED");
        assertThat(expenses.getHistory(sender.getHousehold())).hasSize(1);
        var reverse = repayments.correct(recipient, accepted.id(), "wrong amount", "test_bot:103").orElseThrow();
        repayments.delivered(reverse.id(), false, 22);
        assertThat(repayments.decide(recipient, -215, reverse.token(), 22, Decision.ACCEPT)).isEmpty();
        assertThat(expenses.getHistory(sender.getHousehold())).hasSize(1);
        assertThat(repayments.decide(sender, -215, reverse.token(), 22, Decision.ACCEPT).orElseThrow().status())
                .isEqualTo("CONFIRMED");
        assertThat(repayments.decide(sender, -215, reverse.token(), 22, Decision.ACCEPT).orElseThrow().status())
                .isEqualTo("CONFIRMED");
        assertThat(expenses.getHistory(sender.getHousehold())).isEmpty();
        assertThat(repayments.forMember(sender, accepted.id()).orElseThrow().status()).isEqualTo("VOID");
    }

    @Test
    void expiredAndSenderCancelledRepaymentsNeverPostAnExpense() {
        var sender = registration.registerMember(-217L, "Repay", 84L, "Sender", null);
        var recipient = registration.registerMember(-217L, "Repay", 85L, "Recipient", null);
        var expiry = repayments.submit(sender, recipient.getId(), new BigDecimal("13.83"), "test_bot:104");
        repayments.delivered(expiry.id(), false, 30);
        jdbc.update("UPDATE repayment_request SET expires_at = CURRENT_TIMESTAMP - INTERVAL '1' DAY WHERE id = ?", expiry.id());
        assertThat(repayments.decide(recipient, -217, expiry.token(), 30, Decision.ACCEPT).orElseThrow().status()).isEqualTo("EXPIRED");
        var cancelled = repayments.submit(sender, recipient.getId(), new BigDecimal("10.00"), "test_bot:105");
        repayments.delivered(cancelled.id(), false, 31);
        assertThat(repayments.decide(recipient, -217, cancelled.token(), 31, Decision.CANCEL)).isEmpty();
        assertThat(repayments.decide(sender, -217, cancelled.token(), 31, Decision.CANCEL).orElseThrow().status()).isEqualTo("VOID");
        assertThat(expenses.getHistory(sender.getHousehold())).isEmpty();
    }

    @Test
    void commandAndButtonBothUseAConfirmationPreviewAndCreateOnlyPendingRequests() {
        long chat = -218L;
        var sender = registration.registerMember(chat, "Repay interface", 84L, "Sender", null);
        var recipient = registration.registerMember(chat, "Repay interface", 85L, "Recipient", null);
        var telegram = new CapturedTelegram(chat);
        var ctx = new CommandContext(chat, "group", new Sender(84L, "Sender", null), "tolem", "Recipient 1250,50",
                List.of(), text -> telegram.output.send(chat, text, null), "/tolem Recipient 1250,50",
                new CommandContext.CommandSource("test_bot", 299, sender, telegram.output));
        repaymentCommand.handle(ctx);
        assertThat(pendingRequests(sender)).isZero();
        tap(telegram, sender, 300, "confirm");
        assertThat(pendingRequests(sender)).isEqualTo(1);

        menus.main(sender, chat, "menu", telegram.output);
        tap(telegram, sender, 301, "finance");
        tap(telegram, sender, 302, "repay");
        tap(telegram, sender, 303, "to:" + Long.toString(recipient.getId(), 36));
        Message amount = new Message();
        amount.setChat(telegram.chat);
        amount.setFrom(new User(84L, "Sender", false));
        amount.setReplyToMessage(telegram.messages.getLast());
        amount.setText("250,50");
        promptReplies.route(amount, telegram.output);
        assertThat(pendingRequests(sender)).isEqualTo(1);
        tap(telegram, sender, 304, "confirm");

        assertThat(pendingRequests(sender)).isEqualTo(2);
        assertThat(expenses.getHistory(sender.getHousehold())).isEmpty();
    }

    @Test
    void scheduleButtonMatchesCommandForEmptyWeekAndHandover() {
        long chat = -221L;
        var ali = registration.registerMember(chat, "Schedule", 851L, "Ali", null);
        var dana = registration.registerMember(chat, "Schedule", 852L, "Dana", null);
        var telegram = new CapturedTelegram(chat);
        menus.main(ali, chat, "Menu", telegram.output);
        tap(telegram, ali, 681, "cook");
        tap(telegram, ali, 682, "schedule");
        assertThat(telegram.messages.getLast().getText()).endsWith(weekText(chat))
                .contains("Кезек кестесі әлі бос.", "Бүгін: демалыс").hasLineCount(12);

        LocalDate today = LocalDate.now(ZoneId.of("Asia/Almaty"));
        String day = today.getDayOfWeek().name().substring(0, 3).toLowerCase(Locale.ROOT);
        schedules.setSchedule(ali.getHousehold(), day + " Ali");
        schedules.handOver(ali.getHousehold(), today, ali, "Dana");
        tap(telegram, ali, 683, "schedule");

        assertThat(telegram.messages.getLast().getText()).endsWith(weekText(chat))
                .contains("Бүгін: " + dana.getDisplayName(), "демалыс")
                .doesNotContain("Кезек кестесі әлі бос.", "Ali").hasLineCount(11);
    }

    private String weekText(long chat) {
        List<String> replies = new ArrayList<>();
        cooking.handle(new CommandContext(chat, "group", new Sender(851L, "Ali", null),
                "kezek", "", List.of(), replies::add));
        return replies.getFirst();
    }

    @Test
    void managerCorrectsCookingFromHistoryWithExplicitReasonAndPreview() {
        long chat = -230L;
        var manager = registration.registerMember(chat, "Kitchen", 101L, "Manager", null);
        var cook = registration.registerMember(chat, "Kitchen", 102L, "Dana", null);
        var confirmer = registration.registerMember(chat, "Kitchen", 103L, "Ali", null);
        var event = cookingEvents.confirm(confirmer, LocalDate.now(CookingEventService.ZONE), List.of(cook.getId()), null);
        var telegram = new CapturedTelegram(chat);
        menus.main(manager, chat, "menu", telegram.output);
        tap(telegram, manager, 710, "cook");
        tap(telegram, manager, 711, "cookHistory");
        tap(telegram, manager, 712, "event:" + Long.toString(event.id(), 36));
        tap(telegram, manager, 713, "correct");
        tap(telegram, manager, 714, "pick:" + Long.toString(cook.getId(), 36));
        tap(telegram, manager, 715, "pick:" + Long.toString(confirmer.getId(), 36));
        tap(telegram, manager, 716, "reason");
        var reason = new Message();
        reason.setChat(telegram.chat);
        reason.setFrom(new User(manager.getTelegramUserId(), manager.getDisplayName(), false));
        reason.setReplyToMessage(telegram.messages.getLast());
        reason.setText("Ас дайындаған адам басқа.");
        promptReplies.route(reason, telegram.output);

        assertThat(telegram.messages.getLast().getText()).contains("Dana", "Ali", reason.getText());
        assertThat(cookingEvents.find(manager, event.id())).contains(event);
        Message preview = telegram.messages.getLast();
        tap(telegram, manager, 717, "confirm");
        tap(telegram, preview, manager, 718, "confirm");
        var corrected = cookingEvents.find(manager, event.id()).orElseThrow();
        assertThat(corrected.actual()).extracting(CookingEventService.Cook::name).containsExactly("Ali");
        assertThat(corrected.corrections()).hasSize(1);
        assertThat(telegram.messages.getLast().getText()).contains("Dana", "Ali", reason.getText());
    }

    @Test
    void readyCommandAndMenuShareSelectionWithoutCreditingTheClicker() {
        long chat = -226L;
        var cook = registration.registerMember(chat, "Kitchen", 101L, "Dana", null);
        var helper = registration.registerMember(chat, "Kitchen", 102L, "Helper", null);
        var clicker = registration.registerMember(chat, "Kitchen", 103L, "Ali", null);
        var telegram = new CapturedTelegram(chat);
        var source = new CommandContext.CommandSource("test_bot", 692, clicker, telegram.output);
        var ctx = new CommandContext(chat, "group", new Sender(103L, "Ali", null), "dayyn", "", List.of(),
                text -> telegram.output.send(chat, text, null), "/dayyn", source);
        LocalDate date = LocalDate.now(CookingEventService.ZONE);

        cooking.handle(ctx);
        tap(telegram, clicker, 693, "confirm");
        assertThat(cookingEvents.forDay(clicker, date)).isEmpty();
        tap(telegram, clicker, 694, "pick:" + Long.toString(cook.getId(), 36));
        tap(telegram, clicker, 695, "pick:" + Long.toString(helper.getId(), 36));
        Message confirmation = telegram.messages.getLast();
        tap(telegram, clicker, 696, "confirm");
        var event = cookingEvents.forDay(clicker, date).orElseThrow();
        assertThat(event.confirmerId()).isEqualTo(clicker.getId());
        assertThat(event.scheduled()).isEmpty();
        assertThat(event.actual()).extracting(CookingEventService.Cook::name).containsExactly("Dana", "Helper");
        assertThat(telegram.messages.getLast().getText()).contains("Dana, Helper").doesNotContain("Ali");
        assertThat(telegram.messages.getLast().getReplyMarkup().getKeyboard().stream().flatMap(List::stream)
                .map(button -> button.getText())).contains("🍽️ Асқа кел!");

        int sent = telegram.messages.size();
        tap(telegram, confirmation, clicker, 697, "confirm");
        assertThat(telegram.messages).hasSize(sent);

        menus.main(clicker, chat, "menu", telegram.output);
        tap(telegram, clicker, 698, "cook");
        tap(telegram, clicker, 699, "ready");
        assertThat(telegram.messages.getLast().getText()).contains("Dana, Helper");
        assertThat(cookingEvents.forDay(clicker, date)).contains(event);
    }

    private int pendingRequests(Member sender) {
        return jdbc.queryForObject("SELECT count(*) FROM repayment_request WHERE household_id = ? AND status = 'PENDING'",
                Integer.class, sender.getHousehold().getId());
    }

    @Test
    void urgentPreviewOnlyMentionsSelectedMembersAfterConfirmation() {
        long chat = -250L;
        var host = registration.registerMember(chat, "Calls", 601L, "Dana", null);
        var target = registration.registerMember(chat, "Calls", 602L, "Ali", null, "only_target");
        registration.registerMember(chat, "Calls", 603L, "Other", null, "excluded_user");
        var telegram = new CapturedTelegram(chat);
        menus.main(host, chat, "menu", telegram.output);
        tap(telegram, host, 770, "calls");
        tap(telegram, host, 771, "urgent");
        tap(telegram, host, 772, "pick:" + Long.toString(target.getId(), 36));
        tap(telegram, host, 773, "next");
        assertThat(telegram.messages.getLast().getText()).contains("＠only_target").doesNotContain("@only_target", "excluded_user");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM social_event WHERE household_id = ?", Integer.class,
                host.getHousehold().getId())).isZero();
        tap(telegram, host, 774, "confirm");
        assertThat(telegram.messages.getLast().getText()).contains("@only_target").doesNotContain("excluded_user");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM social_event WHERE household_id = ?", Integer.class,
                host.getHousehold().getId())).isEqualTo(1);
    }

    @Test
    void gamesAndGuestsUseOwnedPromptsAndDifferentResponseOptions() {
        long chat = -244L;
        var host = registration.registerMember(chat, "Calls", 81L, "Dana", null);
        var guest = registration.registerMember(chat, "Calls", 82L, "Ali", null);
        var telegram = new CapturedTelegram(chat);
        menus.main(host, chat, "menu", telegram.output);
        tap(telegram, host, 750, "calls");
        tap(telegram, host, 751, "play");
        assertThat(telegram.messages.getLast().getReplyMarkup().getKeyboard().stream().flatMap(List::stream)
                .map(button -> button.getText())).contains("🎮 FIFA", "🎬 Кино", "🚶 Серуен", "✍️ Басқа");
        tap(telegram, host, 752, "customPlay");
        var entry = new Message();
        entry.setChat(telegram.chat);
        entry.setFrom(new User(81L, "Dana", false));
        entry.setReplyToMessage(telegram.messages.getLast());
        entry.setText(" ");
        promptReplies.route(entry, telegram.output);
        assertThat(telegram.messages.getLast().getText()).contains("мысалы");
        entry.setText("Шахмат");
        promptReplies.route(entry, telegram.output);
        tap(telegram, host, 753, "confirm");
        assertThat(telegram.messages.getLast().getText()).contains("Шахмат");
        assertThat(telegram.messages.getLast().getReplyMarkup().getKeyboard().stream().flatMap(List::stream)
                .map(button -> button.getText())).contains("🙋 Қосыламын", "🙅 Бұл жолы жоқ");
        tap(telegram, guest, 754, "yes");

        menus.main(host, chat, "menu", telegram.output);
        tap(telegram, host, 755, "calls");
        tap(telegram, host, 756, "guests");
        tap(telegram, host, 757, "hour");
        tap(telegram, host, 758, "confirm");
        var announcement = telegram.messages.getLast();
        assertThat(announcement.getText()).contains("қонақ келеді", "1 сағатта");
        tap(telegram, guest, 759, "ack");
        tap(telegram, announcement, guest, 760, "discuss");
        assertThat(telegram.messages.getLast().getText()).contains("топта");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM social_response r JOIN social_event e ON e.id = r.event_id
                WHERE e.household_id = ? AND e.event_type = 'GUESTS'
                """, Integer.class, host.getHousehold().getId())).isEqualTo(1);
    }

    @Test
    void aStoreCallUsesTheOpenShoppingListAndRejectsAReplyAfterClosing() {
        long chat = -242L;
        var shopper = registration.registerMember(chat, "Store", 81L, "Dana", null);
        var neighbor = registration.registerMember(chat, "Store", 82L, "Ali", null);
        var telegram = new CapturedTelegram(chat);
        menus.main(shopper, chat, "menu", telegram.output);
        tap(telegram, shopper, 740, "calls");
        tap(telegram, shopper, 741, "store");
        tap(telegram, shopper, 742, "confirm");
        Message store = telegram.messages.getLast();
        tap(telegram, store, neighbor, 743, "need");
        Message prompt = telegram.messages.getLast();
        var reply = new Message();
        reply.setFrom(new User(82L, "Ali", false));
        reply.setChat(telegram.chat);
        reply.setReplyToMessage(prompt);
        reply.setText("сүт");
        promptReplies.route(reply, telegram.output);
        assertThat(shopping.open(shopper.getHousehold())).extracting(item -> item.getText()).containsExactly("сүт");
        tap(telegram, store, neighbor, 744, "list");
        assertThat(telegram.messages.getLast().getText()).contains("сүт");
        tap(telegram, store, neighbor, 745, "need");
        reply.setReplyToMessage(telegram.messages.getLast());
        tap(telegram, store, shopper, 746, "close");
        reply.setText("нан");
        promptReplies.route(reply, telegram.output);
        assertThat(telegram.messages.getLast().getText()).contains("Шақыру аяқталды");
        assertThat(shopping.open(shopper.getHousehold())).extracting(item -> item.getText()).containsExactly("сүт");
        assertThat(expenses.getHistory(shopper.getHousehold())).isEmpty();
    }

    @Test
    void quickInvitationsPreviewAndReadyMealLinksToTheExistingCookingEvent() {
        long chat = -240L;
        var host = registration.registerMember(chat, "Calls", 81L, "Dana", null);
        var guest = registration.registerMember(chat, "Calls", 82L, "Ali", null);
        var telegram = new CapturedTelegram(chat);
        menus.main(host, chat, "menu", telegram.output);
        tap(telegram, host, 730, "calls");
        tap(telegram, host, 731, "tea");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM social_event WHERE household_id = ?", Integer.class,
                host.getHousehold().getId())).isZero();
        tap(telegram, host, 732, "confirm");
        assertThat(telegram.messages.getLast().getText()).contains("Dana", "шайға");
        assertThat(telegram.messages.getLast().getReplyMarkup().getKeyboard().stream().flatMap(List::stream)
                .map(button -> button.getText())).containsExactly("🙋 Келемін", "⏱ 5 минутта", "🙅 Келмеймін", "✅ Жабу");
        tap(telegram, guest, 733, "soon");
        verify(telegram.output).edit(eq(chat), anyInt(), contains("5 минутта"), any());

        var event = cookingEvents.confirm(host, LocalDate.now(CookingEventService.ZONE), List.of(host.getId()), null);
        var source = new CommandContext.CommandSource("test_bot", 734, host, telegram.output);
        cooking.handle(new CommandContext(chat, "group", new Sender(81L, "Dana", null), "dayyn", "", List.of(),
                null, "/dayyn", source));
        tap(telegram, guest, 735, "meal");
        Message preview = telegram.messages.getLast();
        tap(telegram, guest, 736, "confirm");
        assertThat(telegram.messages.getLast().getReplyMarkup().getKeyboard().stream().flatMap(List::stream)
                .map(button -> button.getText())).contains("🍲 Маған қалдырыңдар");
        tap(telegram, preview, guest, 737, "confirm");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM social_event WHERE cooking_event_id = ?", Integer.class,
                event.id())).isEqualTo(1);
    }

    private void tap(CapturedTelegram telegram, Member sender, int updateId, String action) {
        tap(telegram, telegram.messages.getLast(), sender, updateId, action);
    }

    private void tap(CapturedTelegram telegram, Message screen, Member sender, int updateId, String action) {
        String data = screen.getReplyMarkup().getKeyboard().stream().flatMap(List::stream)
                .map(button -> button.getCallbackData()).filter(token -> token.endsWith(":" + action))
                .findFirst().orElseThrow();
        var query = new CallbackQuery();
        query.setId("interface-" + updateId);
        query.setFrom(new User(sender.getTelegramUserId(), sender.getDisplayName(), false));
        query.setMessage(screen);
        query.setData(data);
        var update = new Update();
        update.setUpdateId(updateId);
        update.setCallbackQuery(query);
        callbacks.route("test_bot", update, telegram.output);
    }

    private static final class CapturedTelegram {
        private final TelegramOutput output = mock(TelegramOutput.class);
        private final List<Message> messages = new ArrayList<>();
        private final Chat chat;

        private CapturedTelegram(long id) {
            chat = Chat.builder().id(id).type("group").build();
            var bot = new User(10L, "Bot", true);
            bot.setUserName("test_bot");
            when(output.send(eq(id), anyString(), any())).thenAnswer(call -> {
                var message = new Message();
                message.setChat(chat);
                message.setFrom(bot);
                message.setMessageId(messages.size() + 1);
                message.setText(call.getArgument(1));
                if (call.getArgument(2) instanceof InlineKeyboardMarkup markup) {
                    message.setReplyMarkup(markup);
                }
                messages.add(message);
                return message;
            });
        }
    }

    @Test
    void springStartsWithFlywayThenHibernateValidation() {
        assertThat(jdbc.queryForObject("SELECT count(*) FROM \"flyway_schema_history\" WHERE \"version\" = '1' AND \"success\" = TRUE", Integer.class))
                .isEqualTo(1);
    }
}
