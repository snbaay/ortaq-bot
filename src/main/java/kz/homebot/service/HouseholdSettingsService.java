package kz.homebot.service;

import kz.homebot.domain.HouseholdSettings;
import kz.homebot.domain.Member;
import kz.homebot.repository.HouseholdSettingsRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

@Service
public class HouseholdSettingsService {
    private static final Preferences DEFAULTS = new Preferences(null, HouseholdSettings.DEFAULT_QUIET_FROM,
            HouseholdSettings.DEFAULT_QUIET_TO, true, HouseholdSettings.DEFAULT_EVENING_TIME, true, true, false,
            HouseholdSettings.DEFAULT_NIGHT_TIME, false, HouseholdSettings.DEFAULT_DINNER_TIME, 0);
    private final HouseholdSettingsRepository settings;
    private final JdbcTemplate jdbc;

    public HouseholdSettingsService(HouseholdSettingsRepository settings, JdbcTemplate jdbc) {
        this.settings = settings;
        this.jdbc = jdbc;
    }

    public Preferences forHousehold(long household) {
        return settings.findById(household).map(row -> new Preferences(row.getManagerMemberId(),
                row.getQuietFrom(), row.getQuietTo(), row.isCookingReminderEnabled(), row.getCookingReminderTime(),
                row.isMorningEnabled(), row.isDeadlineEnabled(), row.isNightEnabled(), row.getNightTime(),
                row.isUrgentQuietOverride(), row.getDinnerTime(), row.getVersion())).orElse(DEFAULTS);
    }

    @Transactional
    public boolean updateEvening(Member actor, Boolean enabled, LocalTime time) {
        if (time != null && (time.isBefore(LocalTime.of(17, 0)) || time.isAfter(LocalTime.of(21, 0))
                || time.getSecond() != 0 || time.getNano() != 0)) {
            throw new IllegalArgumentException("Invalid evening reminder time");
        }
        return jdbc.update("""
                UPDATE household_settings SET cooking_reminder_enabled = coalesce(?, cooking_reminder_enabled),
                    cooking_reminder_time = coalesce(?, cooking_reminder_time), version = version + 1
                WHERE household_id = ? AND manager_member_id = ?
                AND EXISTS (SELECT 1 FROM member WHERE id = ? AND household_id = ? AND telegram_user_id = ?)
                """, enabled, time, actor.getHousehold().getId(), actor.getId(), actor.getId(),
                actor.getHousehold().getId(), actor.getTelegramUserId()) == 1;
    }

    @Transactional
    public boolean changeSwitch(Member actor, int version, Switch setting, boolean enabled) {
        return update(actor, version, setting.column + " = ?", List.of(enabled));
    }

    @Transactional
    public boolean changeQuietHours(Member actor, int version, LocalTime from, LocalTime to) {
        return update(actor, version, "quiet_from = ?, quiet_to = ?", List.of(from, to));
    }

    @Transactional
    public boolean changeTime(Member actor, int version, TimeSetting setting, LocalTime time) {
        return update(actor, version, setting.column + " = ?", List.of(time));
    }

    private boolean update(Member actor, int version, String assignments, List<Object> values) {
        long household = actor.getHousehold().getId();
        var args = new ArrayList<>(values);
        args.add(household);
        args.add(actor.getId());
        args.add(version);
        args.add(actor.getTelegramUserId());
        return jdbc.update("UPDATE household_settings SET " + assignments + """
                , version = version + 1 WHERE household_id = ? AND manager_member_id = ? AND version = ?
                AND EXISTS (SELECT 1 FROM member WHERE id = household_settings.manager_member_id
                    AND household_id = household_settings.household_id AND telegram_user_id = ?)
                """, args.toArray()) == 1;
    }

    public enum Switch {
        MORNING("morning_enabled"), DEADLINES("deadline_enabled"), NIGHT("night_enabled"), URGENT("urgent_quiet_override");

        private final String column;
        Switch(String column) { this.column = column; }
    }

    public enum TimeSetting {
        NIGHT("night_time"), DINNER("dinner_time");

        private final String column;
        TimeSetting(String column) { this.column = column; }
    }

    public record Preferences(Long managerId, LocalTime quietFrom, LocalTime quietTo,
                              boolean eveningEnabled, LocalTime eveningTime, boolean morningEnabled,
                              boolean deadlineEnabled, boolean nightEnabled, LocalTime nightTime,
                              boolean urgentQuietOverride, LocalTime dinnerTime, int version) {
        public boolean managedBy(Member member) {
            return Objects.equals(managerId, member.getId());
        }

        public boolean quietAt(LocalTime time) {
            if (quietFrom.equals(quietTo)) {
                return false;
            }
            return quietFrom.isBefore(quietTo) ? !time.isBefore(quietFrom) && time.isBefore(quietTo)
                    : !time.isBefore(quietFrom) || time.isBefore(quietTo);
        }
    }
}
