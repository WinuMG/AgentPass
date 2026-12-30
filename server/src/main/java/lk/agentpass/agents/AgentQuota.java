package lk.agentpass.agents;

/**
 * How many tool calls an agent may try in a minute.
 *
 * @param enabled   false means that this agent has no limit
 * @param perMinute the limit; kept while it is switched off
 * @param version   goes up with each change; 0 is the default limit of the settings, never changed for this agent
 */
public record AgentQuota(boolean enabled, int perMinute, long version) {

    public static final int MIN = 1;
    public static final int MAX = 10_000;

    public static boolean isValid(int perMinute) {
        return perMinute >= MIN && perMinute <= MAX;
    }

    /** @param calls the calls tried in this minute, this one included */
    public boolean allows(long calls) {
        return !enabled || calls <= perMinute;
    }
}
