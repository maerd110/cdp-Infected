package com.cdp.infected;

import com.cdp.infected.client.InfectedMinimapTest;

public final class InfectedRulesTest {
    public static void main(String[] args) {
        var rules = new InfectedRules();
        require(rules.winner(2, 1) == null, "match continues with both sides");
        for (int i = 0; i < 5; i++) require(rules.infectedSurvivor() == 600, "first five conversions extend match");
        require(rules.infectedSurvivor() == 0 && rules.remaining() == 6000, "match caps at five minutes");
        require(rules.winner(0, 8) == InfectedRules.Side.INFECTED, "all survivors converted");
        require(rules.winner(1, 0) == InfectedRules.Side.SURVIVORS, "infected side forfeited");
        for (int i = 0; i < 6000; i++) rules.tick();
        require(rules.remaining() == 0 && rules.winner(1, 7) == InfectedRules.Side.SURVIVORS, "survivor wins at time limit");
        require(InfectedRules.REVEAL_TICKS == 240 && InfectedRules.INITIAL_TICKS == 3000
                && InfectedRules.RESPAWN_TICKS == 60, "phase durations");
        InfectedMinimapTest.run();
        System.out.println("PASS InfectedRulesTest and InfectedMinimapTest");
    }

    private static void require(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
    }
}
