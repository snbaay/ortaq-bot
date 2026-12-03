package kz.homebot.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import kz.homebot.domain.Member;
import kz.homebot.repository.MemberRepository;
import kz.homebot.repository.HouseholdSettingsRepository;
import kz.homebot.repository.UtcTimestamp;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

@Service
public class CookingEventService {
    public static final ZoneId ZONE = ZoneId.of("Asia/Almaty");
    public static final int TEXT_LIMIT = 200;
    private static final RowMapper<Header> HEADER = (rs, row) -> new Header(rs.getLong("id"),
            rs.getObject("cook_date", LocalDate.class), rs.getInt("occasion_no"),
            rs.getLong("confirmed_by_member_id"), UtcTimestamp.instant(rs.getObject("confirmed_at", LocalDateTime.class)),
            rs.getString("note"), rs.getInt("version"));

    private final JdbcTemplate jdbc;
    private final MemberRepository members;
    private final HouseholdSettingsRepository settings;
    private final CookingScheduleService schedules;
    private final ObjectMapper json;

    public CookingEventService(JdbcTemplate jdbc, MemberRepository members, CookingScheduleService schedules,
                               HouseholdSettingsRepository settings, ObjectMapper json) {
        this.jdbc = jdbc;
        this.members = members;
        this.schedules = schedules;
        this.settings = settings;
        this.json = json;
    }

    @Transactional
    public Event confirm(Member confirmer, LocalDate date, Collection<Long> actualIds, String note) {
        return confirmOnce(confirmer, date, actualIds, note).event();
    }

    @Transactional
    public Confirmation confirmOnce(Member confirmer, LocalDate date, Collection<Long> actualIds, String note) {
        return confirmOccasion(confirmer, date, 1, actualIds, note);
    }

    @Transactional
    public Confirmation confirmOccasion(Member confirmer, LocalDate date, int occasion,
                                        Collection<Long> actualIds, String note) {
        long household = lockHousehold(confirmer);
        if (occasion < 1 || occasion > 1 && !isManager(confirmer)) {
            throw new IllegalArgumentException("Cannot create cooking occasion");
        }
        var existing = headerForDay(household, date, occasion);
        if (existing.isPresent()) {
            return new Confirmation(event(existing.get()), false);
        }
        if (occasion > 1 && occasion != latestOccasion(household, date) + 1) {
            throw new IllegalArgumentException("Invalid cooking occasion");
        }
        List<Cook> actual = validCooks(confirmer, actualIds);
        String cleanNote = shortText(note, false);
        List<Cook> scheduled = schedules.effectiveCooks(confirmer.getHousehold(), date).stream()
                .map(CookingEventService::cook).toList();
        var key = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var statement = connection.prepareStatement("""
                    INSERT INTO cooking_event(household_id, cook_date, occasion_no, confirmed_by_member_id, confirmed_at, note,
                        next_announcement_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """, new String[]{"id"});
            statement.setLong(1, household);
            statement.setObject(2, date);
            statement.setInt(3, occasion);
            statement.setLong(4, confirmer.getId());
            var now = UtcTimestamp.from(Instant.now());
            statement.setObject(5, now);
            statement.setString(6, cleanNote);
            statement.setObject(7, now);
            return statement;
        }, key);
        long id = Objects.requireNonNull(key.getKey()).longValue();
        insertCooks(id, scheduled, "SCHEDULED");
        insertCooks(id, actual, "ACTUAL");
        return new Confirmation(event(header(household, id).orElseThrow()), true);
    }

    @Transactional(readOnly = true)
    public Optional<Event> forDay(Member member, LocalDate date) {
        return headerForDay(requireMember(member), date, 1).map(this::event);
    }

    @Transactional(readOnly = true)
    public Optional<Event> find(Member member, long id) {
        return header(requireMember(member), id).map(this::event);
    }

    @Transactional(readOnly = true)
    public List<Event> history(Member member, int offset, int count) {
        return jdbc.query("""
                SELECT * FROM cooking_event WHERE household_id = ?
                ORDER BY cook_date DESC, occasion_no DESC LIMIT ? OFFSET ?
                """, HEADER, requireMember(member), count, offset).stream().map(this::event).toList();
    }

    public boolean isManager(Member member) {
        return settings.findById(requireMember(member)).map(row -> Objects.equals(row.getManagerMemberId(), member.getId()))
                .orElse(false);
    }

    public boolean canCorrect(Member member, Event event) {
        return header(requireMember(member), event.id())
                .filter(row -> row.confirmerId() == member.getId() || isManager(member)).isPresent();
    }

    public int nextOccasion(Member member, LocalDate date) {
        if (!isManager(member)) {
            return 0;
        }
        int latest = latestOccasion(member.getHousehold().getId(), date);
        return latest == 0 ? 0 : latest + 1;
    }

    private int latestOccasion(long household, LocalDate date) {
        return jdbc.queryForObject("SELECT coalesce(max(occasion_no), 0) FROM cooking_event WHERE household_id = ? AND cook_date = ?",
                Integer.class, household, date);
    }

    @Transactional
    public Optional<Event> correct(Member editor, long id, int expectedVersion,
                                   Collection<Long> actualIds, String reason, String confirmationKey) {
        long household = lockHousehold(editor);
        var header = header(household, id).orElse(null);
        if (header == null || header.confirmerId() != editor.getId() && !isManager(editor)) {
            return Optional.empty();
        }
        if (jdbc.queryForObject("""
                SELECT count(*) FROM cooking_correction WHERE event_id = ? AND confirmation_key = ?
                AND editor_member_id = ?
                """, Integer.class, id, confirmationKey, editor.getId()) > 0) {
            return Optional.of(event(header));
        }
        if (header.version() != expectedVersion) {
            return Optional.empty();
        }
        String cleanReason = shortText(reason, true);
        var before = cooks(id, "ACTUAL");
        var after = validCooks(editor, actualIds);
        if (before.stream().map(Cook::id).toList().equals(after.stream().map(Cook::id).toList())) {
            return Optional.empty();
        }
        jdbc.update("""
                INSERT INTO cooking_correction(event_id, editor_member_id, edited_at, reason,
                    before_json, after_json, confirmation_key) VALUES (?, ?, ?, ?, ?, ?, ?)
                """, id, editor.getId(), UtcTimestamp.from(Instant.now()), cleanReason,
                encode(before), encode(after), confirmationKey);
        jdbc.update("DELETE FROM cooking_event_cook WHERE event_id = ? AND cook_role = 'ACTUAL'", id);
        insertCooks(id, after, "ACTUAL");
        jdbc.update("UPDATE cooking_event SET version = version + 1 WHERE id = ?", id);
        return header(household, id).map(this::event);
    }

    public List<Cook> candidates(Member member) {
        requireMember(member);
        return members.findByHousehold(member.getHousehold()).stream().map(CookingEventService::cook)
                .sorted(Comparator.comparingLong(Cook::id)).toList();
    }

    public List<Long> suggestions(Member member, LocalDate date) {
        requireMember(member);
        return schedules.effectiveCooks(member.getHousehold(), date).stream().map(Member::getId).toList();
    }

    public List<Announcement> dueAnnouncements() {
        Instant now = Instant.now();
        return jdbc.query("""
                SELECT id, confirmed_by_member_id FROM cooking_event WHERE announcement_message_id IS NULL
                AND announcement_attempts < 3 AND next_announcement_at <= ? AND confirmed_at > ?
                ORDER BY next_announcement_at LIMIT 20
                """, (rs, row) -> new Announcement(rs.getLong("id"), rs.getLong("confirmed_by_member_id")),
                UtcTimestamp.from(now), UtcTimestamp.from(now.minus(Duration.ofMinutes(30))));
    }

    public boolean claimAnnouncement(long id) {
        Instant now = Instant.now();
        return jdbc.update("""
                UPDATE cooking_event SET announcement_attempts = announcement_attempts + 1, next_announcement_at = ?
                WHERE id = ? AND announcement_message_id IS NULL AND announcement_attempts < 3
                AND next_announcement_at <= ? AND confirmed_at > ?
                """, UtcTimestamp.from(now.plusSeconds(60)), id, UtcTimestamp.from(now),
                UtcTimestamp.from(now.minus(Duration.ofMinutes(30)))) == 1;
    }

    public void announced(long id, int messageId) {
        jdbc.update("""
                UPDATE cooking_event SET announcement_message_id = ?
                WHERE id = ? AND announcement_message_id IS NULL
                """, messageId, id);
    }

    public static String shortText(String input, boolean required) {
        String text = input == null ? "" : input.strip();
        if (text.length() > TEXT_LIMIT || text.chars().anyMatch(Character::isISOControl) || required && text.isEmpty()) {
            throw new IllegalArgumentException("Invalid cooking text");
        }
        return text.isEmpty() ? null : text;
    }

    private long lockHousehold(Member member) {
        long household = requireMember(member);
        return jdbc.queryForObject("SELECT id FROM household WHERE id = ? FOR UPDATE", Long.class, household);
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

    private List<Cook> validCooks(Member member, Collection<Long> ids) {
        var distinctIds = new HashSet<>(ids);
        var result = candidates(member).stream().filter(cook -> distinctIds.contains(cook.id())).toList();
        if (result.isEmpty() || result.size() != distinctIds.size()) {
            throw new IllegalArgumentException("Invalid actual cooks");
        }
        return result;
    }

    private Optional<Header> header(long household, long id) {
        return jdbc.query("SELECT * FROM cooking_event WHERE household_id = ? AND id = ?", HEADER, household, id)
                .stream().findFirst();
    }

    private Optional<Header> headerForDay(long household, LocalDate date, int occasion) {
        return jdbc.query("SELECT * FROM cooking_event WHERE household_id = ? AND cook_date = ? AND occasion_no = ?",
                HEADER, household, date, occasion).stream().findFirst();
    }

    private Event event(Header header) {
        long id = header.id();
        var corrections = jdbc.query("SELECT * FROM cooking_correction WHERE event_id = ? ORDER BY id",
                (rs, row) -> new Correction(rs.getLong("editor_member_id"),
                        UtcTimestamp.instant(rs.getObject("edited_at", LocalDateTime.class)), rs.getString("reason"),
                        decode(rs.getString("before_json")), decode(rs.getString("after_json"))), id);
        return new Event(id, header.date(), header.occasion(), header.confirmerId(), header.confirmedAt(), header.note(),
                header.version(), cooks(id, "SCHEDULED"), cooks(id, "ACTUAL"), List.copyOf(corrections));
    }

    private List<Cook> cooks(long id, String role) {
        return List.copyOf(jdbc.query("""
                SELECT member_id, display_name FROM cooking_event_cook
                WHERE event_id = ? AND cook_role = ? ORDER BY member_id
                """, (rs, row) -> new Cook(rs.getLong("member_id"), rs.getString("display_name")), id, role));
    }

    private void insertCooks(long event, List<Cook> cooks, String role) {
        jdbc.batchUpdate("INSERT INTO cooking_event_cook(event_id, member_id, display_name, cook_role) VALUES (?, ?, ?, ?)",
                cooks.stream().map(cook -> new Object[]{event, cook.id(), cook.name(), role}).toList());
    }

    private String encode(List<Cook> cooks) {
        try {
            return json.writeValueAsString(cooks);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Unable to save cooking correction", failure);
        }
    }

    private List<Cook> decode(String snapshot) {
        try {
            return List.copyOf(json.readValue(snapshot, new TypeReference<List<Cook>>() {}));
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Invalid cooking correction", failure);
        }
    }

    private static Cook cook(Member member) {
        return new Cook(member.getId(), member.getDisplayName());
    }

    private record Header(long id, LocalDate date, int occasion, long confirmerId, Instant confirmedAt,
                          String note, int version) {}

    public record Cook(long id, String name) {}

    public record Correction(long editorId, Instant editedAt, String reason, List<Cook> before, List<Cook> after) {}

    public record Event(long id, LocalDate date, int occasion, long confirmerId, Instant confirmedAt, String note,
                        int version, List<Cook> scheduled, List<Cook> actual, List<Correction> corrections) {}

    public record Confirmation(Event event, boolean created) {}

    public record Announcement(long id, long confirmerId) {}
}
