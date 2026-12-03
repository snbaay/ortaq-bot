package kz.homebot.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalTime;

@Entity
@Table(name = "household_settings")
public class HouseholdSettings {
    public static final LocalTime DEFAULT_QUIET_FROM = LocalTime.of(22, 0);
    public static final LocalTime DEFAULT_QUIET_TO = LocalTime.of(8, 0);
    public static final LocalTime DEFAULT_EVENING_TIME = LocalTime.of(18, 30);
    public static final LocalTime DEFAULT_NIGHT_TIME = LocalTime.of(23, 15);
    public static final LocalTime DEFAULT_DINNER_TIME = LocalTime.of(20, 0);

    @Id
    @Column(name = "household_id")
    private Long householdId;

    @Column(name = "manager_member_id")
    private Long managerMemberId;

    @Column(name = "quiet_from", nullable = false)
    @JdbcTypeCode(SqlTypes.LOCAL_TIME)
    private LocalTime quietFrom = DEFAULT_QUIET_FROM;

    @Column(name = "quiet_to", nullable = false)
    @JdbcTypeCode(SqlTypes.LOCAL_TIME)
    private LocalTime quietTo = DEFAULT_QUIET_TO;

    @Column(name = "cooking_reminder_enabled", nullable = false)
    private boolean cookingReminderEnabled = true;

    @Column(name = "cooking_reminder_time", nullable = false)
    @JdbcTypeCode(SqlTypes.LOCAL_TIME)
    private LocalTime cookingReminderTime = DEFAULT_EVENING_TIME;

    @Column(name = "morning_enabled", nullable = false)
    private boolean morningEnabled = true;

    @Column(name = "deadline_enabled", nullable = false)
    private boolean deadlineEnabled = true;

    @Column(name = "night_enabled", nullable = false)
    private boolean nightEnabled;

    @Column(name = "night_time", nullable = false)
    @JdbcTypeCode(SqlTypes.LOCAL_TIME)
    private LocalTime nightTime = DEFAULT_NIGHT_TIME;

    @Column(name = "urgent_quiet_override", nullable = false)
    private boolean urgentQuietOverride;

    @Column(name = "dinner_time", nullable = false)
    @JdbcTypeCode(SqlTypes.LOCAL_TIME)
    private LocalTime dinnerTime = DEFAULT_DINNER_TIME;

    @Version
    private Integer version;

    protected HouseholdSettings() {}

    public HouseholdSettings(long householdId, long managerMemberId) {
        this.householdId = householdId;
        this.managerMemberId = managerMemberId;
    }

    public Long getManagerMemberId() {
        return managerMemberId;
    }

    public LocalTime getQuietFrom() { return quietFrom; }
    public LocalTime getQuietTo() { return quietTo; }
    public boolean isCookingReminderEnabled() { return cookingReminderEnabled; }
    public LocalTime getCookingReminderTime() { return cookingReminderTime; }
    public Integer getVersion() { return version; }
    public boolean isMorningEnabled() { return morningEnabled; }
    public boolean isDeadlineEnabled() { return deadlineEnabled; }
    public boolean isNightEnabled() { return nightEnabled; }
    public LocalTime getNightTime() { return nightTime; }
    public boolean isUrgentQuietOverride() { return urgentQuietOverride; }
    public LocalTime getDinnerTime() { return dinnerTime; }
}
