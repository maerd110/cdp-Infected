package com.cdp.infected;

final class InfectedRules {
    static final int TICKS = 20;
    static final int REVEAL_TICKS = 12 * TICKS;
    static final int INITIAL_TICKS = 150 * TICKS;
    static final int BONUS_TICKS = 30 * TICKS;
    static final int MAX_BONUSES = 5;
    static final int RESPAWN_TICKS = 3 * TICKS;
    static final int RESULTS_TICKS = 5 * TICKS;

    enum Side {
        INFECTED("infected"), SURVIVORS("survivors");
        final String id;
        Side(String id) { this.id = id; }
    }

    private int remaining = INITIAL_TICKS;
    private int conversions;

    int remaining() { return remaining; }

    int infectedSurvivor() {
        if (++conversions > MAX_BONUSES) return 0;
        remaining += BONUS_TICKS;
        return BONUS_TICKS;
    }

    void tick() { if (remaining > 0) remaining--; }

    Side winner(int survivors, int infected) {
        if (survivors == 0 && infected > 0) return Side.INFECTED;
        if (survivors > 0 && (remaining == 0 || infected == 0)) return Side.SURVIVORS;
        return null;
    }
}
