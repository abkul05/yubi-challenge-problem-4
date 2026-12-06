package com.vachan.auditor.engine;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.vachan.auditor.engine.PolicyCompiler.CompiledPolicy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-agent sliding-window safety circuit breaker:
 * CLOSED -> OPEN (when window criticals >= threshold) -> HALF_OPEN (after cooldown) -> CLOSED (after clean probes).
 */
public final class AgentCircuitBreaker {
    public enum State {
        CLOSED,
        OPEN,
        HALF_OPEN
    }

    public record AgentStatus(
            @JsonProperty("agent_id") String agentId,
            @JsonProperty("state") String state,
            @JsonProperty("window_calls") int windowCalls,
            @JsonProperty("window_criticals") int windowCriticals,
            @JsonProperty("critical_rate") double criticalRate,
            @JsonProperty("since_open") int sinceOpen,
            @JsonProperty("probes") int probes,
            @JsonProperty("ever_tripped") boolean everTripped,
            @JsonProperty("total_calls") long totalCalls,
            @JsonProperty("total_criticals") long totalCriticals
    ) {}

    private static final class AgentWindow {
        State state = State.CLOSED;
        final Deque<Boolean> window = new ArrayDeque<>();
        int windowCriticals = 0;
        int sinceOpen = 0;
        int probes = 0;
        boolean everTripped = false;
        long totalCalls = 0;
        long totalCriticals = 0;
    }

    private final ConcurrentHashMap<String, AgentWindow> agents = new ConcurrentHashMap<>();

    public State stateOf(String agentId) {
        AgentWindow aw = agents.get(agentId);
        if (aw == null) {
            return State.CLOSED;
        }
        synchronized (aw) {
            return aw.state;
        }
    }

    public boolean isTripped(String agentId) {
        AgentWindow aw = agents.get(agentId);
        if (aw == null) {
            return false;
        }
        synchronized (aw) {
            return aw.state == State.OPEN;
        }
    }

    /** Records an audited call's critical outcome and returns whether this agent is quarantined (OPEN). */
    public boolean record(String agentId, boolean hasCritical, CompiledPolicy policy) {
        int windowSize = policy.doc().enforcement().breakerWindowCalls();
        int threshold = policy.derivedBreakerThreshold();
        int cooldown = policy.doc().enforcement().breakerCooldownCalls();
        int halfOpenProbes = policy.doc().enforcement().breakerHalfopenProbes();

        AgentWindow aw = agents.computeIfAbsent(agentId, ignored -> new AgentWindow());
        synchronized (aw) {
            aw.totalCalls++;
            if (hasCritical) {
                aw.totalCriticals++;
            }

            aw.window.addLast(hasCritical);
            if (hasCritical) {
                aw.windowCriticals++;
            }
            while (aw.window.size() > windowSize) {
                if (Boolean.TRUE.equals(aw.window.removeFirst())) {
                    aw.windowCriticals--;
                }
            }

            switch (aw.state) {
                case CLOSED -> {
                    if (aw.windowCriticals >= threshold) {
                        aw.state = State.OPEN;
                        aw.sinceOpen = 0;
                        aw.probes = 0;
                        aw.everTripped = true;
                    }
                }
                case OPEN -> {
                    aw.sinceOpen++;
                    if (aw.sinceOpen >= cooldown) {
                        aw.state = State.HALF_OPEN;
                        aw.probes = 0;
                    }
                }
                case HALF_OPEN -> {
                    if (hasCritical) {
                        aw.state = State.OPEN;
                        aw.sinceOpen = 0;
                        aw.probes = 0;
                        aw.everTripped = true;
                    } else {
                        aw.probes++;
                        if (aw.probes >= halfOpenProbes) {
                            aw.state = State.CLOSED;
                            aw.sinceOpen = 0;
                            aw.probes = 0;
                            aw.window.clear();
                            aw.windowCriticals = 0;
                        }
                    }
                }
            }
            return aw.state == State.OPEN;
        }
    }

    public void resetAgent(String agentId) {
        agents.remove(agentId);
    }

    public List<AgentStatus> snapshotAll() {
        List<AgentStatus> out = new ArrayList<>(agents.size());
        for (var e : agents.entrySet()) {
            AgentWindow aw = e.getValue();
            synchronized (aw) {
                int wc = aw.window.size();
                out.add(new AgentStatus(
                        e.getKey(),
                        aw.state.name(),
                        wc,
                        aw.windowCriticals,
                        wc == 0 ? 0.0 : (double) aw.windowCriticals / wc,
                        aw.sinceOpen,
                        aw.probes,
                        aw.everTripped,
                        aw.totalCalls,
                        aw.totalCriticals
                ));
            }
        }
        return out;
    }
}
