package kz.homebot.bot;

import kz.homebot.domain.Household;
import kz.homebot.domain.Member;
import kz.homebot.domain.PaymentDeadline;
import kz.homebot.repository.HouseholdRepository;
import kz.homebot.repository.MemberRepository;
import kz.homebot.service.DeadlineService;
import kz.homebot.service.MessageService;
import kz.homebot.service.MoneyFormatter;
import kz.homebot.service.PaymentCountdown;
import org.springframework.stereotype.Component;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

@Component
public class DeadlineHandler implements CommandHandler {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd.MM.yyyy");
    private final HouseholdRepository households;
    private final MemberRepository members;
    private final DeadlineService deadlines;
    private final PaymentCountdown countdown;
    private final MessageService messages;
    private final MoneyFormatter money;
    public DeadlineHandler(HouseholdRepository households, MemberRepository members, DeadlineService deadlines,
                           PaymentCountdown countdown, MessageService messages, MoneyFormatter money) {
        this.households = households; this.members = members; this.deadlines = deadlines;
        this.countdown = countdown; this.messages = messages; this.money = money;
    }
    @Override public List<String> commands() { return List.of("merzim", "merzim_qosu", "merzim_oshiru"); }
    @Override public void handle(CommandContext ctx) {
        if (!ctx.isGroup()) { ctx.reply(messages.getMessage("error.groupOnly")); return; }
        var household = households.findByTelegramChatId(ctx.chatId()).orElse(null);
        if (household == null) return;
        switch (ctx.command()) {
            case "merzim_qosu" -> {
                var creator = members.findByHouseholdAndTelegramUserId(household, ctx.sender().id()).orElse(null);
                if (creator == null) return;
                try {
                    ctx.reply(add(household, creator, ctx.args()));
                } catch (IllegalArgumentException e) {
                    ctx.reply(messages.getMessage("deadline.invalid"));
                }
            }
            case "merzim_oshiru" -> {
                var requester = members.findByHouseholdAndTelegramUserId(household, ctx.sender().id()).orElse(null);
                if (requester == null) return;
                try {
                    long id = Long.parseLong(ctx.args().trim());
                    String key = switch (deadlines.delete(household, requester, id)) {
                        case DELETED -> "deadline.deleted";
                        case NOT_FOUND -> "deadline.notFound";
                        case NOT_OWNER -> "deadline.notOwner";
                    };
                    ctx.reply(messages.getMessage(key));
                } catch (NumberFormatException e) { ctx.reply(messages.getMessage("deadline.usageDelete")); }
            }
            case "merzim" -> {
                LocalDate today = LocalDate.now(ZoneId.of("Asia/Almaty"));
                ctx.reply(list(today, deadlines.upcoming(household, today)));
            }
            default -> { }
        }
    }

    public String add(Household household, Member member, String input) {
        String[] parts = input.trim().split("\\s+", 3);
        if (parts.length < 3) return messages.getMessage("deadline.usage");
        int day = Integer.parseInt(parts[0]);
        BigDecimal amount = "-".equals(parts[1]) ? null : new BigDecimal(parts[1].replace(",", "."));
        return messages.getMessage("deadline.added", deadlines.add(household, member, day, amount, parts[2]).getId());
    }

    public String list(LocalDate today, List<PaymentDeadline> upcoming) {
        if (upcoming.isEmpty()) return messages.getMessage("deadline.empty");
        var reply = new StringBuilder(messages.getMessage("deadline.header"));
        for (var deadline : upcoming) {
            long days = countdown.daysLeft(today, deadline.getDayOfMonth());
            String time = days == 0 ? messages.getMessage("deadline.today")
                    : days == 1 ? messages.getMessage("deadline.tomorrow")
                    : messages.getMessage("deadline.days", days);
            reply.append("\n#").append(deadline.getId()).append(" ").append(deadline.getTitle());
            if (deadline.getAmount() != null) reply.append(" — ").append(money.format(deadline.getAmount()));
            reply.append(" — ").append(today.plusDays(days).format(DATE)).append(" (").append(time).append(")");
        }
        return reply.toString();
    }
}
