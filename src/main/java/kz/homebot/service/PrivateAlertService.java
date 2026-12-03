package kz.homebot.service;

import kz.homebot.domain.Member;
import kz.homebot.repository.UtcTimestamp;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalTime;
import java.util.List;

@Service
public class PrivateAlertService {
    private final JdbcTemplate jdbc;
    private final HouseholdSettingsService settings;

    public PrivateAlertService(JdbcTemplate jdbc, HouseholdSettingsService settings) {
        this.jdbc = jdbc;
        this.settings = settings;
    }

    public void recordStart(long user, long chat) {
        if (user <= 0 || chat != user) {
            return;
        }
        try {
            jdbc.update("""
                    INSERT INTO private_bot_start(telegram_user_id, private_chat_id, first_started_at)
                    SELECT ?, ?, ? WHERE NOT EXISTS (SELECT 1 FROM private_bot_start WHERE telegram_user_id = ?)
                    """, user, chat, UtcTimestamp.from(Instant.now()), user);
        } catch (DuplicateKeyException concurrentStart) {
            // Either delivery of the same start establishes the same private chat binding.
        }
    }

    public boolean started(Member member) {
        return jdbc.queryForObject("SELECT count(*) FROM private_bot_start WHERE telegram_user_id = ?",
                Integer.class, member.getTelegramUserId()) == 1;
    }

    public boolean enabled(Member member) {
        return jdbc.queryForObject("SELECT count(*) FROM member_private_opt_in WHERE member_id = ? AND enabled",
                Integer.class, member.getId()) == 1;
    }

    @Transactional
    public boolean changeEnabled(Member member, boolean enabled) {
        var locked = jdbc.queryForList("""
                SELECT id FROM member WHERE id = ? AND household_id = ? AND telegram_user_id = ? FOR UPDATE
                """, Long.class, member.getId(), member.getHousehold().getId(), member.getTelegramUserId());
        if (locked.isEmpty()) {
            return false;
        }
        var chat = jdbc.queryForList("SELECT private_chat_id FROM private_bot_start WHERE telegram_user_id = ?",
                Long.class, member.getTelegramUserId());
        if (chat.isEmpty()) {
            return false;
        }
        var now = UtcTimestamp.from(Instant.now());
        if (jdbc.update("UPDATE member_private_opt_in SET enabled = ?, updated_at = ? WHERE member_id = ?",
                enabled, now, member.getId()) == 0) {
            jdbc.update("""
                    INSERT INTO member_private_opt_in(member_id, private_chat_id, enabled, updated_at)
                    VALUES (?, ?, ?, ?)
                    """, member.getId(), chat.getFirst(), enabled, now);
        }
        return true;
    }

    public List<Target> targets(CallService.Event event, LocalTime time) {
        if (event.type() != CallService.CallType.URGENT || !event.privateRequested()) {
            return List.of();
        }
        var policy = settings.forHousehold(event.householdId());
        if (!policy.urgentQuietOverride() && policy.quietAt(time)) {
            return List.of();
        }
        return jdbc.query("""
                SELECT m.id, o.private_chat_id FROM social_urgent_recipient r
                JOIN social_event e ON e.id = r.event_id
                JOIN member m ON m.id = r.member_id AND m.household_id = e.household_id
                JOIN member_private_opt_in o ON o.member_id = m.id
                JOIN private_bot_start s ON s.telegram_user_id = m.telegram_user_id AND s.private_chat_id = o.private_chat_id
                WHERE r.event_id = ? AND e.status = 'OPEN' AND e.message_id IS NOT NULL
                AND e.expires_at > ? AND o.enabled ORDER BY m.id
                """, (rs, row) -> new Target(rs.getLong("id"), rs.getLong("private_chat_id")),
                event.id(), UtcTimestamp.from(Instant.now()));
    }

    public record Target(long memberId, long chat) {}
}
