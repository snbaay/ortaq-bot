package kz.homebot.service;

import kz.homebot.domain.Household;
import kz.homebot.domain.Member;
import kz.homebot.repository.UtcTimestamp;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class NotificationService {
    private static final String EVENING = "EVENING_COOK";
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
        String id = UUID.randomUUID().toString().replace("-", "");
        jdbc.update("""
                INSERT INTO notification_delivery(id, household_id, kind, event_key, state, attempts, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, id, household, kind, key, skipped ? "SKIPPED" : "SENDING", skipped ? 0 : 1,
                UtcTimestamp.from(Instant.now()));
        return id;
    }

    public record CookReminder(String id, List<Member> cooks) {}
}
