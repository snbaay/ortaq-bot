package kz.homebot.service;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;

public class DigestPolicy {
    public boolean isMorningTime(LocalDateTime nowAlmaty) {
        return nowAlmaty.toLocalTime().truncatedTo(ChronoUnit.MINUTES).equals(LocalTime.of(9, 0));
    }
}
