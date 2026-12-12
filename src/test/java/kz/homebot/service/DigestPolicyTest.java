package kz.homebot.service;

import org.junit.jupiter.api.Test;
import java.time.LocalDate;
import static org.assertj.core.api.Assertions.assertThat;

class DigestPolicyTest {
    private final DigestPolicy policy = new DigestPolicy();
    private final LocalDate today = LocalDate.of(2026, 10, 29);

    @Test void beforeNine() { assertThat(policy.isMorningTime(today.atTime(8, 59))).isFalse(); }
    @Test void atNine() { assertThat(policy.isMorningTime(today.atTime(9, 0, 15))).isTrue(); }
    @Test void afterNineDoesNotCatchUp() { assertThat(policy.isMorningTime(today.atTime(15, 0))).isFalse(); }
    @Test void afterMorningMinute() { assertThat(policy.isMorningTime(today.atTime(9, 1))).isFalse(); }
    @Test void afterMidnight() { assertThat(policy.isMorningTime(today.atTime(0, 1))).isFalse(); }
}
