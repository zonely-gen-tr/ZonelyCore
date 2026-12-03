package dev.zonely.whiteeffect.lottery;

import static org.junit.Assert.assertEquals;

import java.util.Locale;
import org.junit.Test;

public class LotteryCountdownTest {
    @Test
    public void remainingTimeClosesExactlyAtTheDeadline() {
        assertEquals(1, LotteryMenu.secondsRemaining(1000, 999));
        assertEquals(0, LotteryMenu.secondsRemaining(1000, 1000));
        assertEquals(0, LotteryMenu.secondsRemaining(1000, 1020));
    }

    @Test
    public void formatsHoursMinutesAndSecondsWithinTheDay() {
        assertEquals("00:00:00", LotteryMenu.clock(0, Locale.US));
        assertEquals("23:59:59", LotteryMenu.clock(86399, Locale.US));
        assertEquals("01:02:03", LotteryMenu.clock(86400 + 3723, Locale.US));
        assertEquals("01:02:03", LotteryMenu.clock(3723, new Locale("tr", "TR")));
    }
}
