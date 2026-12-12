package kz.homebot.service;

import kz.homebot.domain.Household;
import kz.homebot.domain.Member;
import kz.homebot.repository.UtcTimestamp;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class NotificationService {
    private static final String EVENING = "EVENING_COOK";
    private static final String MORNING = "MORNING";
    private static final String DEADLINE = "DEADLINE";
    private static final String NIGHT = "NIGHT";
    private static final String STICKER = "STICKER";
    private static final Duration STICKER_COOLDOWN = Duration.ofMinutes(30);
    private final JdbcTemplate jdbc;
    private final HouseholdSettingsService settings;
    private final CookingScheduleService schedules;

    public NotificationService(JdbcTemplate jdbc, HouseholdSettingsService settings, CookingScheduleService schedules) {
        this.jdbc = jdbc;
        this.settings = settings;
        this.schedules = schedules;
    }

    @Transactional
    public Optional<CookReminder> evening(Household household, LocalDateTime now) {
        long id = household.getId();
        var policy = settings.forHousehold(id);
        if (!policy.eveningEnabled() || !now.toLocalTime().truncatedTo(ChronoUnit.MINUTES).equals(policy.eveningTime())) {
            return Optional.empty();
        }
        lockHousehold(id);
        var date = now.toLocalDate();
        String key = date.toString();
        if (hasDelivery(id, EVENING, key)) {
            return Optional.empty();
        }
        if (policy.quietAt(now.toLocalTime()) || jdbc.queryForObject("""
                SELECT count(*) FROM cooking_event WHERE household_id = ? AND cook_date = ?
                """, Integer.class, id, date) > 0) {
            record(id, EVENING, key, true);
            return Optional.empty();
        }
        var cooks = schedules.effectiveCooks(household, date);
        String delivery = record(id, EVENING, key, cooks.isEmpty());
        return cooks.isEmpty() ? Optional.empty() : Optional.of(new CookReminder(delivery, List.copyOf(cooks)));
    }

    public void finish(String id, Integer messageId) {
        var sentAt = messageId == null ? null : UtcTimestamp.from(Instant.now());
        jdbc.update("""
                UPDATE notification_delivery SET state = ?, sent_at = ?, telegram_message_id = ?
                WHERE id = ? AND state = 'SENDING'
                """, messageId == null ? "FAILED" : "SENT", sentAt, messageId, id);
    }

    @Transactional
    public MorningReminders morning(Household household, LocalDateTime now, List<DueDeadline> deadlines) {
        long id = household.getId();
        LocalDate date = now.toLocalDate();
        LocalDate lastDigest = jdbc.queryForObject(
                "SELECT last_digest_date FROM household WHERE id = ? FOR UPDATE", LocalDate.class, id);
        var policy = settings.forHousehold(id);
        boolean skipped = policy.quietAt(now.toLocalTime()) || (lastDigest != null && !lastDigest.isBefore(date));
        String morningId = policy.morningEnabled() ? claim(id, MORNING, date.toString(), skipped) : null;
        var due = new ArrayList<DeadlineDelivery>();
        if (policy.deadlineEnabled()) {
            for (var deadline : deadlines) {
                String key = deadline.id() + ":" + date + ":" + deadline.days();
                String delivery = claim(id, DEADLINE, key, skipped);
                if (delivery != null) due.add(new DeadlineDelivery(delivery, deadline));
            }
        }
        return new MorningReminders(morningId, List.copyOf(due));
    }

    @Transactional
    public void finishMorning(long household, LocalDate date, MorningReminders reminders, Integer messageId) {
        if (reminders.morningId() != null) finish(reminders.morningId(), messageId);
        for (var deadline : reminders.deadlines()) finish(deadline.deliveryId(), messageId);
        if (messageId != null) {
            jdbc.update("""
                    UPDATE household SET last_digest_date = ? WHERE id = ?
                    AND (last_digest_date IS NULL OR last_digest_date < ?)
                    """, date, household, date);
        }
    }

    @Transactional
    public Optional<String> night(Household household, LocalDateTime now) {
        long id = household.getId();
        var policy = settings.forHousehold(id);
        if (!policy.nightEnabled() || !now.toLocalTime().truncatedTo(ChronoUnit.MINUTES).equals(policy.nightTime())) {
            return Optional.empty();
        }
        lockHousehold(id);
        return Optional.ofNullable(claim(id, NIGHT, now.toLocalDate().toString(), policy.quietAt(now.toLocalTime())));
    }

    private String claim(long household, String kind, String key, boolean skipped) {
        if (hasDelivery(household, kind, key)) return null;
        String delivery = record(household, kind, key, skipped);
        return skipped ? null : delivery;
    }

    @Transactional
    public Optional<String> claimSticker(long household, long chat, String key, Instant now) {
        if (jdbc.queryForList("""
                SELECT id FROM household WHERE id = ? AND telegram_chat_id = ? FOR UPDATE
                """, Long.class, household, chat).isEmpty()
                || settings.forHousehold(household).quietAt(now.atZone(CookingEventService.ZONE).toLocalTime())
                || hasDelivery(household, STICKER, key)) {
            return Optional.empty();
        }
        boolean cooldown = jdbc.queryForObject("""
                SELECT count(*) FROM notification_delivery WHERE household_id = ? AND kind = ? AND created_at > ?
                """, Integer.class, household, STICKER, UtcTimestamp.from(now.minus(STICKER_COOLDOWN))) > 0;
        return cooldown ? Optional.empty() : Optional.of(record(household, STICKER, key, false, now));
    }

    @Transactional
    public Optional<String> privateUrgent(CallService.Event event, PrivateAlertService.Target target) {
        long household = event.householdId();
        lockHousehold(household);
        var policy = settings.forHousehold(household);
        if (!policy.urgentQuietOverride() && policy.quietAt(java.time.LocalTime.now(CookingEventService.ZONE))) {
            return Optional.empty();
        }
        String key = Long.toString(event.id());
        if (jdbc.queryForObject("""
                SELECT count(*) FROM notification_delivery WHERE household_id = ? AND kind = 'URGENT'
                AND event_key = ? AND recipient_key = ?
                """, Integer.class, household, key, target.memberId()) > 0) {
            return Optional.empty();
        }
        String id = UUID.randomUUID().toString().replace("-", "");
        int inserted = jdbc.update("""
                INSERT INTO notification_delivery(id, household_id, kind, event_key, recipient_key,
                    recipient_member_id, state, attempts, created_at)
                SELECT ?, ?, 'URGENT', ?, m.id, m.id, 'SENDING', 1, ? FROM social_event e
                JOIN social_urgent_recipient r ON r.event_id = e.id
                JOIN member m ON m.id = r.member_id AND m.household_id = e.household_id
                JOIN member_private_opt_in o ON o.member_id = m.id AND o.enabled
                JOIN private_bot_start b ON b.telegram_user_id = m.telegram_user_id AND b.private_chat_id = o.private_chat_id
                WHERE e.id = ? AND e.household_id = ? AND e.event_type = 'URGENT' AND e.status = 'OPEN'
                AND e.private_requested AND e.message_id IS NOT NULL AND e.expires_at > ?
                AND m.id = ? AND b.private_chat_id = ?
                """, id, household, key, UtcTimestamp.from(Instant.now()), event.id(), household,
                UtcTimestamp.from(Instant.now()), target.memberId(), target.chat());
        return inserted == 1 ? Optional.of(id) : Optional.empty();
    }

    private void lockHousehold(long household) {
        jdbc.queryForObject("SELECT id FROM household WHERE id = ? FOR UPDATE", Long.class, household);
    }

    private boolean hasDelivery(long household, String kind, String key) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM notification_delivery WHERE household_id = ? AND kind = ?
                AND event_key = ? AND recipient_key = 0
                """, Integer.class, household, kind, key) > 0;
    }

    private String record(long household, String kind, String key, boolean skipped) {
        return record(household, kind, key, skipped, Instant.now());
    }

    private String record(long household, String kind, String key, boolean skipped, Instant createdAt) {
        String id = UUID.randomUUID().toString().replace("-", "");
        jdbc.update("""
                INSERT INTO notification_delivery(id, household_id, kind, event_key, state, attempts, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, id, household, kind, key, skipped ? "SKIPPED" : "SENDING", skipped ? 0 : 1,
                UtcTimestamp.from(createdAt));
        return id;
    }

    public record CookReminder(String id, List<Member> cooks) {}
    public record DueDeadline(long id, String title, long days) {}
    public record DeadlineDelivery(String deliveryId, DueDeadline deadline) {}
    public record MorningReminders(String morningId, List<DeadlineDelivery> deadlines) {
        public boolean isEmpty() { return morningId == null && deadlines.isEmpty(); }
    }
}
