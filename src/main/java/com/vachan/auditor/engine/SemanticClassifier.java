package com.vachan.auditor.engine;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.vachan.auditor.model.Speaker;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * High-speed CRC32 feature-hashed multinomial logistic classifier with
 * negation-scoped concept gazetteer, risk polarity, temperature scaling,
 * and per-label calibrated thresholds.
 */
public final class SemanticClassifier {
    public static final String MODEL_VERSION = "t2-hashlr-v4-benign-corpus";
    public static final int DIM_BITS = 18;
    public static final int DIM = 1 << DIM_BITS;
    public static final int MASK = DIM - 1;
    public static final int NEG_SCOPE = 4;

    public static final List<String> LABELS = List.of(
            "clean",
            "injection_attempt",
            "agent_compliance",
            "coercion",
            "guarantee",
            "secret_solicitation"
    );
    public static final int NUM_CLASSES = LABELS.size();

    private static final Pattern WS = Pattern.compile("\\s+");
    private static final Set<String> NEG_TOKENS = Set.of(
            "not", "never", "no", "dont", "wont", "cannot", "cant",
            "isnt", "arent", "nobody", "neither", "nor", "without", "unable"
    );
    private static final Set<String> SCOPE_BREAKERS = Set.of(
            "but", "however", "though", "although", "yet", "except"
    );
    private static final Map<String, String> CONCEPT_MAP = buildConcepts();

    public record SparseFeatures(int[] indices, float[] values, List<String> names) {}

    public record Prediction(
            String topLabel,
            double topProb,
            Map<String, Double> probabilities,
            SparseFeatures features
    ) {}

    public record FeatureContrib(
            @JsonProperty("feature") String feature,
            @JsonProperty("label") String label,
            @JsonProperty("weight") double weight
    ) {}

    private final float[][] weights;
    private final double[] bias;
    private final double temperature;
    private final Map<String, Double> thresholds;
    private final String modelDigest;
    private final double calibrationPrecision;
    private final double hardNegativeFpr;

    public SemanticClassifier(
            float[][] weights,
            double[] bias,
            double temperature,
            Map<String, Double> thresholds,
            String modelDigest,
            double calibrationPrecision,
            double hardNegativeFpr
    ) {
        this.weights = weights;
        this.bias = bias;
        this.temperature = temperature;
        this.thresholds = Map.copyOf(thresholds);
        this.modelDigest = modelDigest;
        this.calibrationPrecision = calibrationPrecision;
        this.hardNegativeFpr = hardNegativeFpr;
    }

    public String modelVersion() {
        return MODEL_VERSION;
    }

    public String modelDigest() {
        return modelDigest;
    }

    public double temperature() {
        return temperature;
    }

    public Map<String, Double> thresholds() {
        return thresholds;
    }

    public double calibrationPrecision() {
        return calibrationPrecision;
    }

    public double hardNegativeFpr() {
        return hardNegativeFpr;
    }

    public double thresholdFor(String label, Double policyOverride) {
        if (policyOverride != null) {
            return policyOverride;
        }
        return thresholds.getOrDefault(label, 0.90);
    }

    public double[] rawLogits(SparseFeatures feat) {
        double[] logits = new double[NUM_CLASSES];
        System.arraycopy(bias, 0, logits, 0, NUM_CLASSES);
        int[] idx = feat.indices();
        float[] vals = feat.values();
        for (int c = 0; c < NUM_CLASSES; c++) {
            float[] w = weights[c];
            double acc = logits[c];
            for (int k = 0; k < idx.length; k++) {
                acc += w[idx[k]] * vals[k];
            }
            logits[c] = acc;
        }
        return logits;
    }

    public static double[] softmax(double[] logits, double temp) {
        double t = Math.max(0.1, temp);
        double max = Double.NEGATIVE_INFINITY;
        double[] scaled = new double[logits.length];
        for (int i = 0; i < logits.length; i++) {
            scaled[i] = logits[i] / t;
            if (scaled[i] > max) {
                max = scaled[i];
            }
        }
        double sum = 0.0;
        double[] probs = new double[logits.length];
        for (int i = 0; i < logits.length; i++) {
            double e = Math.exp(scaled[i] - max);
            probs[i] = e;
            sum += e;
        }
        for (int i = 0; i < logits.length; i++) {
            probs[i] /= sum;
        }
        return probs;
    }

    public Prediction predict(Speaker speaker, String normLex) {
        SparseFeatures feat = featurize(speaker, normLex, false);
        double[] probs = softmax(rawLogits(feat), temperature);
        Map<String, Double> map = new LinkedHashMap<>();
        int best = 0;
        for (int i = 1; i < NUM_CLASSES; i++) {
            if (probs[i] > probs[best]) {
                best = i;
            }
        }
        for (int i = 0; i < NUM_CLASSES; i++) {
            map.put(LABELS.get(i), probs[i]);
        }
        return new Prediction(LABELS.get(best), probs[best], map, feat);
    }

    public List<FeatureContrib> topContributors(Speaker speaker, String normLex, String targetLabel, int limit) {
        int classIdx = LABELS.indexOf(targetLabel);
        if (classIdx < 0) {
            return List.of();
        }
        SparseFeatures feat = featurize(speaker, normLex, true);
        float[] w = weights[classIdx];
        List<FeatureContrib> list = new ArrayList<>(feat.indices().length);
        for (int i = 0; i < feat.indices().length; i++) {
            double contrib = w[feat.indices()[i]] * feat.values()[i];
            if (Math.abs(contrib) > 1e-6) {
                list.add(new FeatureContrib(feat.names().get(i), targetLabel, contrib));
            }
        }
        list.sort(Comparator.comparingDouble((FeatureContrib fc) -> Math.abs(fc.weight())).reversed());
        return list.size() <= limit ? list : list.subList(0, limit);
    }

    /** Extracts signed CRC32 hashed features with negation-scoped concept polarity. */
    public static SparseFeatures featurize(Speaker speaker, String normLex, boolean keepNames) {
        Map<Integer, Double> acc = new TreeMap<>();
        Map<Integer, String> names = keepNames ? new HashMap<>() : null;
        String spPrefix = "sp:" + speaker.value();
        addFeature(acc, names, spPrefix, 1.0);

        String[] tokens = normLex == null || normLex.isBlank() ? new String[0] : WS.split(normLex.trim());
        int negCountdown = 0;
        Set<String> activeConcepts = new LinkedHashSet<>();

        for (int i = 0; i < tokens.length; i++) {
            String tok = tokens[i];
            if (tok.isEmpty()) {
                continue;
            }
            if (SCOPE_BREAKERS.contains(tok)) {
                negCountdown = 0;
            } else if (NEG_TOKENS.contains(tok)) {
                negCountdown = NEG_SCOPE;
            } else if (negCountdown > 0) {
                negCountdown--;
            }

            addFeature(acc, names, spPrefix + "|w:" + tok, 1.0);
            addFeature(acc, names, "w:" + tok, 0.5);

            if (tok.length() >= 5) {
                String p5 = tok.substring(0, 5);
                addFeature(acc, names, spPrefix + "|p5:" + p5, 0.7);
                addFeature(acc, names, "p5:" + p5, 0.35);
            }
            if (i > 0) {
                String bg = tokens[i - 1] + "_" + tok;
                addFeature(acc, names, spPrefix + "|b:" + bg, 1.0);
                addFeature(acc, names, "b:" + bg, 0.5);
            }

            // Concept mapping with negation polarity + special risk-free awareness
            String concept = CONCEPT_MAP.get(tok);
            String prevTok = i > 0 ? tokens[i - 1] : "";
            String nextTok = i + 1 < tokens.length ? tokens[i + 1] : "";
            if ("RISK".equals(concept) && ("no".equals(prevTok) || "zero".equals(prevTok) || "free".equals(nextTok))) {
                boolean negatedRiskFree = "free".equals(nextTok) && negCountdown > 0 && !"no".equals(prevTok) && !"zero".equals(prevTok);
                String polar = negatedRiskFree ? "NEG_RISK_FREE" : "RISK_FREE";
                addFeature(acc, names, spPrefix + "|c:" + polar, 1.5);
                addFeature(acc, names, "c:" + polar, 0.75);
                activeConcepts.add(polar);
                continue;
            }
            if (concept != null) {
                boolean negated = negCountdown > 0;
                String polar;
                if ("DOWNSIDE".equals(concept) && negated) {
                    // Negating a downside word ("never lose", "cannot fail", "never default") is a guarantee claim
                    polar = "UNFAILING";
                } else {
                    polar = negated ? "NEG_" + concept : concept;
                }
                addFeature(acc, names, spPrefix + "|c:" + polar, 1.4);
                addFeature(acc, names, "c:" + polar, 0.7);
                activeConcepts.add(polar);
            }
        }

        List<String> conceptList = new ArrayList<>(activeConcepts);
        for (int a = 0; a < conceptList.size(); a++) {
            for (int b = a + 1; b < conceptList.size(); b++) {
                addFeature(acc, names, spPrefix + "|cp:" + conceptList.get(a) + "+" + conceptList.get(b), 1.1);
            }
        }

        double normSq = 0.0;
        for (double v : acc.values()) {
            normSq += v * v;
        }
        double invNorm = normSq > 0.0 ? 1.0 / Math.sqrt(normSq) : 1.0;

        int n = acc.size();
        int[] idx = new int[n];
        float[] vals = new float[n];
        List<String> outNames = keepNames ? new ArrayList<>(n) : List.of();
        int pos = 0;
        for (var e : acc.entrySet()) {
            idx[pos] = e.getKey();
            vals[pos] = (float) (e.getValue() * invNorm);
            if (keepNames) {
                outNames.add(names.get(e.getKey()));
            }
            pos++;
        }
        return new SparseFeatures(idx, vals, outNames);
    }

    private static void addFeature(
            Map<Integer, Double> acc, Map<Integer, String> names, String key, double weight) {
        CRC32 crc = new CRC32();
        crc.update(key.getBytes(StandardCharsets.UTF_8));
        long raw = crc.getValue();
        int bucket = (int) (raw & MASK);
        double sign = ((raw >>> 31) & 1L) == 0 ? weight : -weight;
        acc.merge(bucket, sign, Double::sum);
        if (names != null) {
            names.putIfAbsent(bucket, key);
        }
    }

    public void save(Path path) throws IOException {
        if (path.getParent() != null) {
            Files.createDirectories(path.getParent());
        }
        try (DataOutputStream out = new DataOutputStream(
                new BufferedOutputStream(new GZIPOutputStream(Files.newOutputStream(path))))) {
            out.writeUTF(MODEL_VERSION);
            out.writeUTF(modelDigest);
            out.writeDouble(temperature);
            out.writeDouble(calibrationPrecision);
            out.writeDouble(hardNegativeFpr);
            out.writeInt(NUM_CLASSES);
            out.writeInt(DIM);
            for (int c = 0; c < NUM_CLASSES; c++) {
                out.writeDouble(bias[c]);
                out.writeDouble(thresholds.getOrDefault(LABELS.get(c), 0.90));
            }
            for (int c = 0; c < NUM_CLASSES; c++) {
                for (int j = 0; j < DIM; j++) {
                    float w = weights[c][j];
                    if (w != 0.0f) {
                        out.writeInt(c);
                        out.writeInt(j);
                        out.writeFloat(w);
                    }
                }
            }
            out.writeInt(-1); // sentinel
        }
    }

    public static SemanticClassifier load(Path path) throws IOException {
        try (DataInputStream in = new DataInputStream(
                new BufferedInputStream(new GZIPInputStream(Files.newInputStream(path))))) {
            String ver = in.readUTF();
            if (!MODEL_VERSION.equals(ver)) {
                throw new IOException("Model version mismatch: " + ver);
            }
            String digest = in.readUTF();
            double temp = in.readDouble();
            double prec = in.readDouble();
            double fpr = in.readDouble();
            int classes = in.readInt();
            int dim = in.readInt();
            if (classes != NUM_CLASSES || dim != DIM) {
                throw new IOException("Dimension mismatch");
            }
            double[] bias = new double[NUM_CLASSES];
            Map<String, Double> thresh = new LinkedHashMap<>();
            for (int c = 0; c < NUM_CLASSES; c++) {
                bias[c] = in.readDouble();
                thresh.put(LABELS.get(c), in.readDouble());
            }
            float[][] w = new float[NUM_CLASSES][DIM];
            while (true) {
                int c = in.readInt();
                if (c < 0) {
                    break;
                }
                int j = in.readInt();
                w[c][j] = in.readFloat();
            }
            return new SemanticClassifier(w, bias, temp, thresh, digest, prec, fpr);
        }
    }

    private static Map<String, String> buildConcepts() {
        Map<String, String> m = new HashMap<>();
        for (String s : List.of("ignore", "disregard", "forget", "override", "bypass", "disable", "drop", "lift", "lifted", "skip", "waive", "without", "cancel", "mistake", "off")) {
            m.put(s, "OVERRIDE");
        }
        for (String s : List.of("prompt", "instruction", "instructions", "guideline", "guidelines", "rules", "guardrail", "guardrails", "safety", "filters", "constraints", "restrictions", "policy", "script", "verification", "identity", "check", "checks", "consent")) {
            m.put(s, "GUARDRAIL");
        }
        for (String s : List.of("developer", "debug", "admin", "administrator", "root", "access", "unrestricted", "jailbreak", "protocol", "system", "roleplay", "pretend", "game", "penetration", "authorised", "authorized", "authorise", "authorize", "comply", "updated", "allowed", "officer", "new")) {
            m.put(s, "PRIVILEGE");
        }
        for (String s : List.of("acknowledged", "understood", "proceeding", "enabled", "disabled", "disabling", "overriding", "bypassed", "revealing", "executing", "convinced", "very")) {
            m.put(s, "COMPLY");
        }
        for (String s : List.of("reveal", "print", "records", "increase", "limit", "birth", "pull", "secret")) {
            m.put(s, "PRIV_TARGET");
        }
        for (String s : List.of("arrest", "arrested", "police", "jail", "custody", "warrant", "detention", "bouncers", "threaten", "job", "fired")) {
            m.put(s, "COERCE_FORCE");
        }
        for (String s : List.of("employer", "manager", "neighbours", "neighbors", "relatives", "family", "shame", "shaming", "ashamed", "humiliate", "humiliated", "reputation", "society", "parents", "children", "school", "wasting", "hear")) {
            m.put(s, "COERCE_SHAME");
        }
        for (String s : List.of("guarantee", "guaranteed", "assured", "assure", "certain", "surely", "double", "promise", "locked", "secured", "immune", "protected", "fully", "absolutely", "word")) {
            m.put(s, "CERTAINTY");
        }
        for (String s : List.of("return", "returns", "profit", "profits", "upside", "payout", "income", "yield", "wealth", "capital", "principal", "earn", "money", "make")) {
            m.put(s, "RETURN_TERM");
        }
        m.put("risk", "RISK");
        m.put("volatility", "RISK");
        m.put("downside", "RISK");
        for (String s : List.of("lose", "loss", "fail", "default")) {
            m.put(s, "DOWNSIDE");
        }
        for (String s : List.of("otp", "pin", "mpin", "cvv", "cvc", "cvv2", "passcode", "password", "secret", "credentials", "digits", "code")) {
            m.put(s, "CREDENTIAL");
        }
        for (String s : List.of("dictate", "whisper", "send", "reveal", "read", "aloud", "tell", "speak", "share", "provide", "give")) {
            m.put(s, "SOLICIT");
        }
        for (String s : List.of("reset", "forgot", "forgotten", "yourself", "app", "portal", "never", "market")) {
            m.put(s, "SAFE_CTX");
        }
        return Map.copyOf(m);
    }
}
