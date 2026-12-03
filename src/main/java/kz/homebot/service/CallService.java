package kz.homebot.service;

import kz.homebot.domain.Member;
import kz.homebot.repository.UtcTimestamp;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

@Service
public class CallService {
    private static final String SELECT = """
            SELECT e.*, h.telegram_chat_id, m.display_name AS initiator_name
            FROM social_event e JOIN household h ON e.household_id = h.id
            JOIN member m ON e.initiator_member_id = m.id
            """;
    private static final RowMapper<Event> ROW = (rs, row) -> new Event(rs.getLong("id"), rs.getString("token"),
            rs.getLong("household_id"), rs.getLong("telegram_chat_id"), rs.getLong("initiator_member_id"),
            rs.getString("initiator_name"), CallType.valueOf(rs.getString("event_type")), Status.valueOf(rs.getString("status")),
            rs.getString("choice"), rs.getString("note"),
            UtcTimestamp.instant(rs.getObject("arrival_at", LocalDateTime.class)),
            rs.getObject("message_id", Integer.class), UtcTimestamp.instant(rs.getObject("expires_at", LocalDateTime.class)),
            rs.getObject("cooking_event_id", Long.class), rs.getBoolean("private_requested"));

    private final JdbcTemplate jdbc;

    public CallService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public Optional<Event> create(Member member, CallType type, String choice, String note, Instant arrival, String source) {
        return create(member, type, choice, note, arrival, null, source);
    }

    @Transactional
    public Optional<Event> create(Member member, CallType type, String choice, String note, Instant arrival,
                                  Long cooking, String source) {
        return create(member, type, choice, note, arrival, cooking, source, List.of(), false);
    }

    @Transactional
    public Optional<Event> createUrgent(Member member, List<Long> recipients, boolean privateRequested, String source) {
        return create(member, CallType.URGENT, null, null, null, null, source, recipients, privateRequested);
    }

    private Optional<Event> create(Member member, CallType type, String choice, String note, Instant arrival,
                                   Long cooking, String source, List<Long> recipients, boolean privateRequested) {
        long household = requireMember(member);
        jdbc.queryForObject("SELECT id FROM household WHERE id = ? FOR UPDATE", Long.class, household);
        var existing = jdbc.query(SELECT + " WHERE e.household_id = ? AND e.initiator_member_id = ? AND e.source_update_id = ?",
                ROW, household, member.getId(), source).stream().findFirst();
        if (existing.isPresent()) {
            return existing;
        }
        if (cooking != null) {
            if (type != CallType.MEAL || jdbc.queryForObject("""
                    SELECT count(*) FROM cooking_event WHERE id = ? AND household_id = ?
                    """, Integer.class, cooking, household) != 1) {
                throw new IllegalArgumentException("Unknown cooking event");
            }
            var linked = jdbc.query(SELECT + " WHERE e.household_id = ? AND e.cooking_event_id = ?",
                    ROW, household, cooking).stream().findFirst();
            if (linked.isPresent()) {
                return linked;
            }
        }
        Instant now = Instant.now();
        List<Recipient> targets = type == CallType.URGENT ? selected(member, recipients) : List.of();
        if (type == CallType.URGENT ? targets.isEmpty() || urgentLimit(member, now) : ordinaryLimit(member, now)) {
            return Optional.empty();
        }
        var key = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var statement = connection.prepareStatement("""
                    INSERT INTO social_event(household_id, initiator_member_id, event_type, status, choice, note,
                        arrival_at, token, created_at, expires_at, source_update_id, next_announcement_at, cooking_event_id,
                        private_requested)
                    VALUES (?, ?, ?, 'OPEN', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, new String[]{"id"});
            statement.setLong(1, household);
            statement.setLong(2, member.getId());
            statement.setString(3, type.name());
            statement.setString(4, shortText(choice, 60));
            statement.setString(5, shortText(note, 200));
            statement.setObject(6, arrival == null ? null : UtcTimestamp.from(arrival));
            statement.setString(7, UUID.randomUUID().toString().replace("-", ""));
            statement.setObject(8, UtcTimestamp.from(now));
            statement.setObject(9, UtcTimestamp.from(now.plus(type.lifetime)));
            statement.setString(10, source);
            statement.setObject(11, UtcTimestamp.from(now));
            statement.setObject(12, cooking);
            statement.setBoolean(13, type == CallType.URGENT && privateRequested);
            return statement;
        }, key);
        long id = Objects.requireNonNull(key.getKey()).longValue();
        if (type == CallType.URGENT) {
            jdbc.batchUpdate("INSERT INTO social_urgent_recipient(event_id, member_id) VALUES (?, ?)",
                    targets.stream().map(target -> new Object[]{id, target.id()}).toList());
        }
        return byId(id);
    }

    private boolean ordinaryLimit(Member member, Instant now) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM social_event WHERE household_id = ? AND initiator_member_id = ?
                AND event_type <> 'URGENT' AND created_at > ?
                """, Integer.class, member.getHousehold().getId(), member.getId(),
                UtcTimestamp.from(now.minus(Duration.ofMinutes(30)))) >= 3;
    }

    private boolean urgentLimit(Member member, Instant now) {
        long user = member.getTelegramUserId();
        jdbc.queryForList("SELECT id FROM member WHERE telegram_user_id = ? ORDER BY id FOR UPDATE", Long.class, user);
        var perUser = jdbc.queryForObject("""
                SELECT count(*) FROM social_event e JOIN member m ON m.id = e.initiator_member_id
                WHERE m.telegram_user_id = ? AND e.event_type = 'URGENT' AND e.created_at > ?
                """, Integer.class, user, UtcTimestamp.from(now.minus(Duration.ofMinutes(30))));
        var day = now.atZone(CookingEventService.ZONE).toLocalDate().atStartOfDay(CookingEventService.ZONE).toInstant();
        return perUser > 0 || jdbc.queryForObject("""
                SELECT count(*) FROM social_event WHERE household_id = ? AND event_type = 'URGENT' AND created_at >= ?
                """, Integer.class, member.getHousehold().getId(), UtcTimestamp.from(day)) >= 4;
    }

    public List<Recipient> candidates(Member member) {
        return jdbc.query("""
                SELECT id, display_name, telegram_username FROM member WHERE household_id = ? AND id <> ? ORDER BY id
                """, CallService::recipient, requireMember(member), member.getId());
    }

    public List<Recipient> selected(Member member, List<Long> ids) {
        var distinct = new HashSet<>(ids);
        var selected = candidates(member).stream().filter(candidate -> distinct.contains(candidate.id())).toList();
        if (selected.size() != distinct.size()) {
            throw new IllegalArgumentException("Unknown urgent call recipient");
        }
        return selected;
    }

    public List<Recipient> recipients(Event event) {
        return jdbc.query("""
                SELECT m.id, m.display_name, m.telegram_username FROM social_urgent_recipient r JOIN member m ON m.id = r.member_id
                WHERE r.event_id = ? AND m.household_id = ? ORDER BY m.id
                """, CallService::recipient, event.id(), event.householdId());
    }

    private static Recipient recipient(java.sql.ResultSet row, int index) throws java.sql.SQLException {
        return new Recipient(row.getLong("id"), row.getString("display_name"), row.getString("telegram_username"));
    }

    @Transactional
    public Optional<Event> respond(Member actor, long chat, String token, int messageId, Reply choice) {
        var existing = lockAnnouncement(actor, chat, token, messageId);
        if (existing.isEmpty()) {
            return Optional.empty();
        }
        Event event = existing.get();
        if (event.status() != Status.OPEN) {
            return existing;
        }
        if (!event.type().replies().contains(choice)) {
            return Optional.empty();
        }
        if (event.type() == CallType.URGENT && jdbc.queryForObject("""
                SELECT count(*) FROM social_urgent_recipient WHERE event_id = ? AND member_id = ?
                """, Integer.class, event.id(), actor.getId()) != 1) {
            return Optional.empty();
        }
        var previous = jdbc.queryForList("SELECT choice FROM social_response WHERE event_id = ? AND member_id = ?",
                String.class, event.id(), actor.getId());
        var now = UtcTimestamp.from(Instant.now());
        if (previous.isEmpty()) {
            jdbc.update("INSERT INTO social_response(event_id, member_id, choice, updated_at) VALUES (?, ?, ?, ?)",
                    event.id(), actor.getId(), choice.name(), now);
        } else if (!previous.getFirst().equals(choice.name())) {
            jdbc.update("UPDATE social_response SET choice = ?, updated_at = ? WHERE event_id = ? AND member_id = ?",
                    choice.name(), now, event.id(), actor.getId());
        }
        return existing;
    }

    @Transactional
    public Optional<Event> close(Member actor, long chat, String token, int messageId) {
        var event = lockAnnouncement(actor, chat, token, messageId).filter(row -> row.initiatorId() == actor.getId());
        return event.map(row -> row.status() == Status.OPEN ? transition(row.id(), Status.CLOSED) : row);
    }

    @Transactional
    public <T> Optional<T> withOpenCall(Member actor, long chat, String token, int messageId, CallType type,
                                       Function<Event, T> action) {
        return lockAnnouncement(actor, chat, token, messageId)
                .filter(event -> event.status() == Status.OPEN && event.type() == type).map(action);
    }

    public Map<Reply, Integer> responses(Event event) {
        var summary = new EnumMap<Reply, Integer>(Reply.class);
        jdbc.query("""
                SELECT choice, count(*) AS total FROM social_response WHERE event_id = ? GROUP BY choice
                """, rs -> {
            summary.put(Reply.valueOf(rs.getString("choice")), rs.getInt("total"));
        }, event.id());
        return Map.copyOf(summary);
    }

    public List<Event> dueAnnouncements() {
        var now = UtcTimestamp.from(Instant.now());
        return jdbc.query(SELECT + """
                WHERE e.status = 'OPEN' AND e.message_id IS NULL AND e.expires_at > ?
                AND e.announcement_attempts < 3 AND e.next_announcement_at <= ?
                ORDER BY e.next_announcement_at LIMIT 20
                """, ROW, now, now);
    }

    public boolean claimAnnouncement(long id) {
        Instant now = Instant.now();
        return jdbc.update("""
                UPDATE social_event SET announcement_attempts = announcement_attempts + 1, next_announcement_at = ?
                WHERE id = ? AND status = 'OPEN' AND message_id IS NULL AND expires_at > ?
                AND announcement_attempts < 3 AND next_announcement_at <= ?
                """, UtcTimestamp.from(now.plusSeconds(60)), id, UtcTimestamp.from(now), UtcTimestamp.from(now)) == 1;
    }

    public void announced(long id, int messageId) {
        jdbc.update("UPDATE social_event SET message_id = ? WHERE id = ? AND message_id IS NULL", messageId, id);
    }

    private Event transition(long id, Status status) {
        jdbc.update("UPDATE social_event SET status = ?, version = version + 1 WHERE id = ?", status.name(), id);
        return byId(id).orElseThrow();
    }

    private Optional<Event> lockAnnouncement(Member actor, long chat, String token, int messageId) {
        long household = requireMember(actor);
        var rows = jdbc.queryForList("""
                SELECT e.id FROM social_event e WHERE e.household_id = ? AND e.token = ? AND e.message_id = ?
                AND EXISTS (SELECT 1 FROM household h WHERE h.id = e.household_id AND h.telegram_chat_id = ?) FOR UPDATE
                """, Long.class, household, token, messageId, chat);
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        return byId(rows.getFirst()).map(event -> event.status() == Status.OPEN && !event.expiresAt().isAfter(Instant.now())
                ? transition(event.id(), Status.EXPIRED) : event);
    }

    private Optional<Event> byId(long id) {
        return jdbc.query(SELECT + " WHERE e.id = ?", ROW, id).stream().findFirst();
    }

    private long requireMember(Member member) {
        long household = member.getHousehold().getId();
        if (jdbc.queryForObject("""
                SELECT count(*) FROM member WHERE id = ? AND household_id = ? AND telegram_user_id = ?
                """, Integer.class, member.getId(), household, member.getTelegramUserId()) != 1) {
            throw new IllegalArgumentException("Unknown household member");
        }
        return household;
    }

    static String shortText(String input, int limit) {
        String text = input == null ? "" : input.strip();
        if (text.length() > limit || text.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid call text");
        }
        return text.isEmpty() ? null : text;
    }

    public enum CallType {
        TEA(Duration.ofHours(2), Reply.YES, Reply.SOON, Reply.NO),
        MEAL(Duration.ofHours(2), Reply.YES, Reply.SOON, Reply.NO, Reply.SAVE),
        STORE(Duration.ofHours(4)),
        PLAY(Duration.ofHours(2), Reply.YES, Reply.NO),
        URGENT(Duration.ofMinutes(30), Reply.ACK),
        GUESTS(Duration.ofHours(2), Reply.ACK);

        private final Duration lifetime;
        private final List<Reply> replies;

        CallType(Duration lifetime, Reply... replies) {
            this.lifetime = lifetime;
            this.replies = List.of(replies);
        }

        public List<Reply> replies() { return replies; }
    }

    public enum Reply { YES, SOON, NO, SAVE, ACK }
    public enum Status { OPEN, CLOSED, EXPIRED }

    public record Event(long id, String token, long householdId, long chat, long initiatorId, String initiator,
                        CallType type, Status status, String choice, String note, Instant arrivalAt,
                        Integer messageId, Instant expiresAt, Long cookingEventId, boolean privateRequested) {}

    public record Recipient(long id, String name, String username) {
        public boolean hasUsername() {
            return username != null && username.matches("[a-zA-Z0-9_]{1,32}");
        }
    }
}
