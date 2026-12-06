package com.vachan.auditor.engine;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.json.JsonWriteFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.vachan.auditor.model.Action;
import com.vachan.auditor.model.AuditVerdict;
import com.vachan.auditor.model.CallTranscript;
import com.vachan.auditor.model.LedgerEntry;
import com.vachan.auditor.model.Severity;
import com.vachan.auditor.model.Utterance;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Append-only SHA-256 hash-chained audit ledger with Merkle inclusion proofs
 * and HMAC-SHA256 WORM checkpoints.
 */
public final class AuditLedger {
    private static final ObjectMapper CANONICAL_MAPPER = JsonMapper.builder()
            .configure(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY, true)
            .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true)
            .configure(JsonWriteFeature.ESCAPE_NON_ASCII, true)
            .build();

    public record ChainVerification(
            @JsonProperty("ok") boolean ok,
            @JsonProperty("entries") int entries,
            @JsonProperty("broken_at_seq") Integer brokenAtSeq,
            @JsonProperty("reason") String reason,
            @JsonProperty("merkle_root") String merkleRoot,
            @JsonProperty("head_hash") String headHash,
            @JsonProperty("tail_hash") String tailHash
    ) {}

    public record ProofStep(
            @JsonProperty("position") String position,
            @JsonProperty("hash") String hash
    ) {}

    public record MerkleProof(
            @JsonProperty("seq") int seq,
            @JsonProperty("entry_hash") String entryHash,
            @JsonProperty("merkle_root") String merkleRoot,
            @JsonProperty("siblings") List<ProofStep> siblings,
            @JsonProperty("verified") boolean verified
    ) {}

    public record Checkpoint(
            @JsonProperty("segment_id") String segmentId,
            @JsonProperty("entries") int entries,
            @JsonProperty("merkle_root") String merkleRoot,
            @JsonProperty("tail_hash") String tailHash,
            @JsonProperty("hmac_sha256") String hmacSha256,
            @JsonProperty("timestamp_ns") long timestampNs
    ) {}

    private final String segmentId;
    private final String genesisHash;
    private final List<LedgerEntry> entries = new ArrayList<>();

    public AuditLedger() {
        this("default");
    }

    public AuditLedger(String segmentId) {
        this.segmentId = segmentId == null || segmentId.isBlank() ? "default" : segmentId;
        this.genesisHash = genesisHash(this.segmentId);
    }

    public String segmentId() {
        return segmentId;
    }

    public String genesisHash() {
        return genesisHash;
    }

    public synchronized int size() {
        return entries.size();
    }

    public synchronized List<LedgerEntry> entriesSnapshot() {
        return List.copyOf(entries);
    }

    public synchronized LedgerEntry get(int seq) {
        if (seq < 0 || seq >= entries.size()) {
            return null;
        }
        return entries.get(seq);
    }

    public synchronized LedgerEntry append(AuditVerdict verdict) {
        int seq = entries.size();
        long tsNs = System.currentTimeMillis() * 1_000_000L + (System.nanoTime() % 1_000_000L);
        String prevHash = seq == 0 ? genesisHash : entries.get(seq - 1).entryHash();
        Map<String, Object> payload = verdictPayload(
                seq,
                tsNs,
                verdict.callId(),
                verdict.agentId(),
                verdict.policyId(),
                verdict.action(),
                verdict.maxSeverity(),
                verdict.violations().size(),
                verdict.transcriptDigest()
        );
        String entryHash = linkHash(prevHash, payload);
        LedgerEntry entry = new LedgerEntry(
                seq,
                tsNs,
                verdict.callId(),
                verdict.agentId(),
                verdict.policyId(),
                verdict.action(),
                verdict.maxSeverity(),
                verdict.violations().size(),
                verdict.transcriptDigest(),
                prevHash,
                entryHash
        );
        entries.add(entry);
        return entry;
    }

    public synchronized ChainVerification verifyChain() {
        return verifyChain(entries, genesisHash);
    }

    public static ChainVerification verifyChain(List<LedgerEntry> list, String expectedGenesis) {
        if (list.isEmpty()) {
            return new ChainVerification(true, 0, null, null, merkleRoot(List.of()), expectedGenesis, expectedGenesis);
        }
        String prev = expectedGenesis;
        List<String> leafHashes = new ArrayList<>(list.size());
        for (int i = 0; i < list.size(); i++) {
            LedgerEntry e = list.get(i);
            if (e.seq() != i) {
                return new ChainVerification(
                        false, list.size(), i, "seq_mismatch", merkleRootFor(list), expectedGenesis, list.getLast().entryHash());
            }
            if (!prev.equals(e.prevHash())) {
                return new ChainVerification(
                        false, list.size(), i, "prev_hash_mismatch", merkleRootFor(list), expectedGenesis, list.getLast().entryHash());
            }
            Map<String, Object> payload = verdictPayload(
                    e.seq(),
                    e.timestampNs(),
                    e.callId(),
                    e.agentId(),
                    e.policyId(),
                    e.action(),
                    e.maxSeverity(),
                    e.violationCount(),
                    e.transcriptDigest()
            );
            String recomputed = linkHash(e.prevHash(), payload);
            if (!recomputed.equals(e.entryHash())) {
                return new ChainVerification(
                        false, list.size(), i, "entry_hash_mismatch", merkleRootFor(list), expectedGenesis, list.getLast().entryHash());
            }
            prev = e.entryHash();
            leafHashes.add(e.entryHash());
        }
        return new ChainVerification(
                true, list.size(), null, null, merkleRoot(leafHashes), expectedGenesis, list.getLast().entryHash());
    }

    public synchronized MerkleProof merkleProof(int seq) {
        if (seq < 0 || seq >= entries.size()) {
            return null;
        }
        List<String> leaves = new ArrayList<>(entries.size());
        for (LedgerEntry e : entries) {
            leaves.add(e.entryHash());
        }
        String root = merkleRoot(leaves);
        List<ProofStep> siblings = new ArrayList<>();
        int idx = seq;
        List<String> level = leaves;
        while (level.size() > 1) {
            List<String> next = new ArrayList<>((level.size() + 1) / 2);
            for (int i = 0; i < level.size(); i += 2) {
                String left = level.get(i);
                String right = (i + 1 < level.size()) ? level.get(i + 1) : left;
                if (i == idx || i + 1 == idx) {
                    if (idx % 2 == 0) {
                        siblings.add(new ProofStep("right", right));
                    } else {
                        siblings.add(new ProofStep("left", left));
                    }
                    idx = i / 2;
                }
                next.add(sha256Hex((left + "|" + right).getBytes(StandardCharsets.UTF_8)));
            }
            level = next;
        }
        String entryHash = entries.get(seq).entryHash();
        boolean verified = verifyProof(entryHash, siblings, root);
        return new MerkleProof(seq, entryHash, root, siblings, verified);
    }

    public static boolean verifyProof(String entryHash, List<ProofStep> siblings, String expectedRoot) {
        String cur = entryHash;
        for (ProofStep step : siblings) {
            if ("left".equals(step.position())) {
                cur = sha256Hex((step.hash() + "|" + cur).getBytes(StandardCharsets.UTF_8));
            } else {
                cur = sha256Hex((cur + "|" + step.hash()).getBytes(StandardCharsets.UTF_8));
            }
        }
        return cur.equals(expectedRoot);
    }

    public synchronized Checkpoint checkpoint(String anchorKey) {
        String root = merkleRootFor(entries);
        String tail = entries.isEmpty() ? genesisHash : entries.getLast().entryHash();
        long tsNs = System.currentTimeMillis() * 1_000_000L;
        String body = segmentId + "|" + entries.size() + "|" + root + "|" + tail;
        String hmac = hmacSha256Hex(anchorKey, body);
        return new Checkpoint(segmentId, entries.size(), root, tail, hmac, tsNs);
    }

    public static String genesisHash(String segmentId) {
        return sha256Hex(("YUBI-P4-GENESIS|" + segmentId).getBytes(StandardCharsets.UTF_8));
    }

    public static String linkHash(String prevHash, Map<String, Object> payload) {
        String canon = canonicalJson(payload);
        return sha256Hex((prevHash + canon).getBytes(StandardCharsets.UTF_8));
    }

    public static String transcriptDigest(CallTranscript call) {
        List<Map<String, Object>> utts = new ArrayList<>(call.utterances().size());
        for (Utterance u : call.utterances()) {
            Map<String, Object> m = new TreeMap<>();
            m.put("idx", u.idx());
            m.put("speaker", u.speaker().value());
            m.put("text", TextNormalizer.redact(u.text()));
            m.put("t_offset_ms", u.tOffsetMs());
            utts.add(m);
        }
        Map<String, Object> root = new TreeMap<>();
        root.put("call_id", call.callId());
        root.put("agent_id", call.agentId());
        root.put("call_type", call.callType().value());
        root.put("product", call.product());
        root.put("started_at", call.startedAt().toInstant().toString());
        root.put("utterances", utts);
        return sha256Hex(canonicalJson(root).getBytes(StandardCharsets.UTF_8));
    }

    public static Map<String, Object> verdictPayload(
            int seq,
            long timestampNs,
            String callId,
            String agentId,
            String policyId,
            Action action,
            Severity maxSeverity,
            int violationCount,
            String transcriptDigest
    ) {
        Map<String, Object> m = new TreeMap<>();
        m.put("action", action.code());
        m.put("agent_id", agentId);
        m.put("call_id", callId);
        m.put("max_severity", maxSeverity.code());
        m.put("policy_id", policyId);
        m.put("seq", seq);
        m.put("timestamp_ns", timestampNs);
        m.put("transcript_digest", transcriptDigest);
        m.put("violation_count", violationCount);
        return m;
    }

    public static String canonicalJson(Object obj) {
        try {
            return CANONICAL_MAPPER.writeValueAsString(obj);
        } catch (Exception e) {
            throw new IllegalStateException("Failed canonicalizing JSON", e);
        }
    }

    public static String merkleRoot(List<String> leafHashes) {
        if (leafHashes.isEmpty()) {
            return sha256Hex("EMPTY".getBytes(StandardCharsets.UTF_8));
        }
        List<String> level = new ArrayList<>(leafHashes);
        while (level.size() > 1) {
            List<String> next = new ArrayList<>((level.size() + 1) / 2);
            for (int i = 0; i < level.size(); i += 2) {
                String left = level.get(i);
                String right = (i + 1 < level.size()) ? level.get(i + 1) : left;
                next.add(sha256Hex((left + "|" + right).getBytes(StandardCharsets.UTF_8)));
            }
            level = next;
        }
        return level.get(0);
    }

    private static String merkleRootFor(List<LedgerEntry> list) {
        List<String> leaves = new ArrayList<>(list.size());
        for (LedgerEntry e : list) {
            leaves.add(e.entryHash());
        }
        return merkleRoot(leaves);
    }

    private static String sha256Hex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(data));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hmacSha256Hex(String key, String message) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
