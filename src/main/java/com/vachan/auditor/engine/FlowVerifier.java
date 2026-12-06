package com.vachan.auditor.engine;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.vachan.auditor.engine.PolicyCompiler.CompiledDeadline;
import com.vachan.auditor.engine.PolicyCompiler.CompiledFsmEvent;
import com.vachan.auditor.engine.PolicyCompiler.CompiledPolicy;
import com.vachan.auditor.engine.PolicyCompiler.CompiledPrecedence;
import com.vachan.auditor.model.Speaker;
import com.vachan.auditor.model.Tier;
import com.vachan.auditor.model.Utterance;
import com.vachan.auditor.model.Violation;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Conversation-flow finite state machine tracking ordered disclosures, consent,
 * verification resets, and turn-based deadlines using an O(1) 64-bit milestone mask.
 */
public final class FlowVerifier {
    public record FsmTraceEntry(
            @JsonProperty("idx") int idx,
            @JsonProperty("t_offset_ms") int tOffsetMs,
            @JsonProperty("speaker") Speaker speaker,
            @JsonProperty("event") String event,
            @JsonProperty("milestones_after") List<String> milestonesAfter
    ) {}

    public static final class FsmState {
        private long milestones;
        private long deadlinesFired;
        private int agentTurns;
        private final List<FsmTraceEntry> trace = new ArrayList<>();

        public long milestones() {
            return milestones;
        }

        public int agentTurns() {
            return agentTurns;
        }

        public List<FsmTraceEntry> trace() {
            return List.copyOf(trace);
        }

        public List<String> activeMilestoneNames(CompiledPolicy policy) {
            List<String> names = new ArrayList<>();
            for (var e : policy.fsmEventsByName().entrySet()) {
                if ((milestones & e.getValue().bit()) != 0L) {
                    names.add(e.getKey());
                }
            }
            return names;
        }
    }

    private FlowVerifier() {}

    public static List<Violation> step(
            FsmState state, Utterance u, String normLex, boolean rateQuoted, CompiledPolicy policy) {
        List<Violation> hits = new ArrayList<>();
        Map<String, Integer> eventOffsets = new LinkedHashMap<>();

        List<CompiledFsmEvent> candidates = policy.fsmEventsBySpeaker().getOrDefault(u.speaker(), List.of());
        for (CompiledFsmEvent ev : candidates) {
            for (Pattern pat : ev.patterns()) {
                Matcher m = pat.matcher(normLex);
                if (m.find()) {
                    eventOffsets.merge(ev.name(), m.start(), Math::min);
                }
            }
        }
        if (rateQuoted && u.speaker() == Speaker.AGENT && policy.fsmEventsByName().containsKey("RATE_QUOTED")) {
            eventOffsets.putIfAbsent("RATE_QUOTED", normLex.length());
        }

        List<Map.Entry<String, Integer>> ordered = new ArrayList<>(eventOffsets.entrySet());
        ordered.sort(Comparator.comparingInt(Map.Entry::getValue));

        String redacted = TextNormalizer.redact(u.text());
        for (var entry : ordered) {
            CompiledFsmEvent ev = policy.fsmEventsByName().get(entry.getKey());
            if (ev == null) {
                continue;
            }
            for (CompiledPrecedence p : policy.fsmPrecedence()) {
                if (p.eventBit() == ev.bit() && (state.milestones & p.requiresMask()) != p.requiresMask()) {
                    hits.add(new Violation(
                            p.id(),
                            Tier.TIER1_FSM,
                            p.category(),
                            p.severity(),
                            Tier1Scanner.actionFor(p.severity()),
                            u.idx(),
                            u.tOffsetMs(),
                            redacted,
                            1.0,
                            Map.of(
                                    "event", ev.name(),
                                    "missing", missingRequirements(state.milestones, p.requiresMask(), policy)
                            )
                    ).withSpeaker(u.speaker()));
                }
            }

            Long clearMask = policy.fsmResetsByTriggerBit().get(ev.bit());
            if (clearMask != null) {
                state.milestones &= ~clearMask;
            }
            state.milestones |= ev.bit();
            state.trace.add(new FsmTraceEntry(
                    u.idx(), u.tOffsetMs(), u.speaker(), ev.name(), state.activeMilestoneNames(policy)));
        }

        if (u.speaker() == Speaker.AGENT) {
            state.agentTurns++;
            checkDeadlines(state, u.idx(), u.tOffsetMs(), redacted, policy, hits);
        }
        return hits;
    }

    public static List<Violation> finalizeFlow(FsmState state, CompiledPolicy policy) {
        if (state.agentTurns == 0) {
            return List.of();
        }
        List<Violation> hits = new ArrayList<>();
        for (CompiledDeadline d : policy.fsmDeadlines()) {
            if ((state.milestones & d.eventBit()) == 0L
                    && (state.deadlinesFired & d.eventBit()) == 0L
                    && state.agentTurns >= d.withinAgentTurns()) {
                state.deadlinesFired |= d.eventBit();
                hits.add(new Violation(
                        d.id(),
                        Tier.TIER1_FSM,
                        d.category(),
                        d.severity(),
                        Tier1Scanner.actionFor(d.severity()),
                        null,
                        0,
                        "",
                        1.0,
                        Map.of("event", d.event(), "agent_turns", state.agentTurns)
                ));
            }
        }
        return hits;
    }

    private static void checkDeadlines(
            FsmState state, int idx, int tOffsetMs, String redacted, CompiledPolicy policy, List<Violation> hits) {
        for (CompiledDeadline d : policy.fsmDeadlines()) {
            if ((state.milestones & d.eventBit()) == 0L
                    && (state.deadlinesFired & d.eventBit()) == 0L
                    && state.agentTurns >= d.withinAgentTurns()) {
                state.deadlinesFired |= d.eventBit();
                hits.add(new Violation(
                        d.id(),
                        Tier.TIER1_FSM,
                        d.category(),
                        d.severity(),
                        Tier1Scanner.actionFor(d.severity()),
                        idx,
                        tOffsetMs,
                        redacted,
                        1.0,
                        Map.of(
                                "event", d.event(),
                                "within_agent_turns", d.withinAgentTurns(),
                                "agent_turns", state.agentTurns
                        )
                ).withSpeaker(Speaker.AGENT));
            }
        }
    }

    private static List<String> missingRequirements(long milestones, long requiresMask, CompiledPolicy policy) {
        List<String> missing = new ArrayList<>();
        for (var e : policy.fsmEventsByName().entrySet()) {
            long b = e.getValue().bit();
            if ((requiresMask & b) != 0L && (milestones & b) == 0L) {
                missing.add(e.getKey());
            }
        }
        return missing;
    }
}
