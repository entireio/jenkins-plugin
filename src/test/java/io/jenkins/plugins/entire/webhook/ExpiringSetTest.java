package io.jenkins.plugins.entire.webhook;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class ExpiringSetTest {
    private static final Instant NOW = Instant.parse("2026-11-27T00:00:00Z");
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    void remembersKeysUntilTheyExpire() {
        ExpiringSet set = new ExpiringSet(10, false, clock);

        assertThat(set.add("a", NOW.plusSeconds(60)), is(ExpiringSet.Result.ADDED));
        assertThat(set.add("a", NOW.plusSeconds(60)), is(ExpiringSet.Result.PRESENT));
        assertThat(set.add("b", NOW), is(ExpiringSet.Result.ADDED));
        assertThat(set.add("b", NOW.plusSeconds(60)), is(ExpiringSet.Result.ADDED));
    }

    @Test
    void refusesNewKeysWhenFullOfUnexpiredOnes() {
        ExpiringSet set = new ExpiringSet(2, false, clock);
        set.add("a", NOW.plusSeconds(60));
        set.add("b", NOW.minusSeconds(1));

        assertThat(set.add("c", NOW.plusSeconds(60)), is(ExpiringSet.Result.ADDED));
        assertThat(set.add("d", NOW.plusSeconds(60)), is(ExpiringSet.Result.FULL));
        assertThat(set.add("a", NOW.plusSeconds(60)), is(ExpiringSet.Result.PRESENT));
        assertThat(set.size(), is(2));
    }

    @Test
    void canEvictTheOldestKeyInstead() {
        ExpiringSet set = new ExpiringSet(2, true, clock);
        set.add("a", NOW.plusSeconds(60));
        set.add("b", NOW.plusSeconds(60));

        assertThat(set.add("c", NOW.plusSeconds(60)), is(ExpiringSet.Result.ADDED));
        assertThat(set.add("b", NOW.plusSeconds(60)), is(ExpiringSet.Result.PRESENT));
        assertThat(set.add("a", NOW.plusSeconds(60)), is(ExpiringSet.Result.ADDED));
        assertThat(set.size(), is(2));
    }
}
