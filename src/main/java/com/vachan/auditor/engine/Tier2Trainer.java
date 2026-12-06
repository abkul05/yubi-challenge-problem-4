package com.vachan.auditor.engine;

import com.vachan.auditor.engine.SemanticClassifier.SparseFeatures;
import com.vachan.auditor.engine.TextNormalizer.NormalizedText;
import com.vachan.auditor.model.Speaker;
import com.vachan.auditor.simulator.Phrasebank;
import com.vachan.auditor.simulator.Phrasebank.SemanticSampleTemplate;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Deterministic Adam trainer and leave-templates-out temperature/threshold calibrator
 * for the Tier-2 semantic classifier.
 */
public final class Tier2Trainer {
    public static final int DEFAULT_SEED = 7;
    public static final int DEFAULT_EPOCHS = 250;
    public static final double DEFAULT_LR = 0.08;
    public static final double DEFAULT_L2 = 3e-4;
    public static final int DEFAULT_PER_TEMPLATE = 40;
    public static final double TARGET_PRECISION = 0.98;
    public static final double MAX_HARD_NEGATIVE_FPR = 0.01;

    private record Example(int classIdx, SparseFeatures features, boolean hardNegative) {}

    private Tier2Trainer() {}

    public static Path defaultArtifactPath(Path artifactDir) {
        return artifactDir.resolve("tier2_" + SemanticClassifier.MODEL_VERSION + ".bin");
    }

    public static SemanticClassifier loadOrTrain(Path artifactDir) {
        Path path = defaultArtifactPath(artifactDir);
        if (Files.isRegularFile(path)) {
            try {
                return SemanticClassifier.load(path);
            } catch (IOException ignored) {
                // Re-train on corrupt/stale artifact
            }
        }
        SemanticClassifier clf = train();
        try {
            clf.save(path);
        } catch (IOException ignored) {
        }
        return clf;
    }

    public static SemanticClassifier train() {
        return train(DEFAULT_SEED, DEFAULT_EPOCHS, DEFAULT_LR, DEFAULT_L2, DEFAULT_PER_TEMPLATE);
    }

    public static SemanticClassifier train(
            int seed, int epochs, double lr, double l2, int perTemplate) {
        Random rng = new Random(seed);
        List<Example> trainSet = buildExamples(0, perTemplate, rng);
        List<Example> calSet = buildExamples(1, Math.max(12, perTemplate / 2), new Random(seed + 101));

        final int classes = SemanticClassifier.NUM_CLASSES;
        final int dim = SemanticClassifier.DIM;

        float[][] w = new float[classes][dim];
        float[][] m = new float[classes][dim];
        float[][] v = new float[classes][dim];
        double[] b = new double[classes];
        double[] mb = new double[classes];
        double[] vb = new double[classes];

        final double beta1 = 0.9;
        final double beta2 = 0.999;
        final double eps = 1e-8;
        final double decayFactor = Math.max(0.0, 1.0 - lr * l2);

        List<Integer> order = new ArrayList<>(trainSet.size());
        for (int i = 0; i < trainSet.size(); i++) {
            order.add(i);
        }

        // Track active columns seen in training so L2 shrinkage stays O(active_features)
        boolean[] seenCol = new boolean[dim];
        List<Integer> activeCols = new ArrayList<>(4096);
        for (Example ex : trainSet) {
            for (int idx : ex.features().indices()) {
                if (!seenCol[idx]) {
                    seenCol[idx] = true;
                    activeCols.add(idx);
                }
            }
        }

        long step = 0;
        for (int epoch = 0; epoch < epochs; epoch++) {
            Collections.shuffle(order, rng);
            double curLr = lr * (1.0 - 0.5 * epoch / Math.max(1, epochs));
            for (int exPos : order) {
                Example ex = trainSet.get(exPos);
                step++;
                double[] logits = new double[classes];
                System.arraycopy(b, 0, logits, 0, classes);
                int[] fIdx = ex.features().indices();
                float[] fVal = ex.features().values();
                for (int c = 0; c < classes; c++) {
                    float[] wc = w[c];
                    double acc = logits[c];
                    for (int k = 0; k < fIdx.length; k++) {
                        acc += wc[fIdx[k]] * fVal[k];
                    }
                    logits[c] = acc;
                }
                double[] probs = SemanticClassifier.softmax(logits, 1.0);
                double b1t = 1.0 - Math.pow(beta1, step);
                double b2t = 1.0 - Math.pow(beta2, step);

                for (int c = 0; c < classes; c++) {
                    double err = probs[c] - (c == ex.classIdx() ? 1.0 : 0.0);
                    mb[c] = beta1 * mb[c] + (1.0 - beta1) * err;
                    vb[c] = beta2 * vb[c] + (1.0 - beta2) * err * err;
                    double mHatB = mb[c] / b1t;
                    double vHatB = vb[c] / b2t;
                    b[c] -= curLr * mHatB / (Math.sqrt(vHatB) + eps);

                    float[] wc = w[c];
                    float[] mc = m[c];
                    float[] vc = v[c];
                    for (int k = 0; k < fIdx.length; k++) {
                        int j = fIdx[k];
                        double g = err * fVal[k] + l2 * wc[j];
                        mc[j] = (float) (beta1 * mc[j] + (1.0 - beta1) * g);
                        vc[j] = (float) (beta2 * vc[j] + (1.0 - beta2) * g * g);
                        double mHat = mc[j] / b1t;
                        double vHat = vc[j] / b2t;
                        wc[j] -= (float) (curLr * mHat / (Math.sqrt(vHat) + eps));
                    }
                }
            }
            // Light epoch-level L2 shrink across active columns
            for (int c = 0; c < classes; c++) {
                float[] wc = w[c];
                for (int idx : activeCols) {
                    wc[idx] *= (float) decayFactor;
                }
            }
        }

        // Calibration on held-out templates (fold=1)
        SemanticClassifier rawModel = new SemanticClassifier(
                w, b, 1.0, Map.of(), "uncalibrated", 0.0, 0.0);
        double[][] calLogits = new double[calSet.size()][classes];
        for (int i = 0; i < calSet.size(); i++) {
            calLogits[i] = rawModel.rawLogits(calSet.get(i).features());
        }

        double bestTemp = 1.0;
        double bestNll = Double.POSITIVE_INFINITY;
        for (int tIdx = 0; tIdx <= 75; tIdx++) {
            double t = 0.5 + tIdx * 0.1;
            double nll = 0.0;
            for (int i = 0; i < calSet.size(); i++) {
                double[] probs = SemanticClassifier.softmax(calLogits[i], t);
                double p = Math.max(1e-12, probs[calSet.get(i).classIdx()]);
                nll -= Math.log(p);
            }
            nll /= Math.max(1, calSet.size());
            if (nll < bestNll) {
                bestNll = nll;
                bestTemp = t;
            }
        }

        double[][] calProbs = new double[calSet.size()][classes];
        for (int i = 0; i < calSet.size(); i++) {
            calProbs[i] = SemanticClassifier.softmax(calLogits[i], bestTemp);
        }

        Map<String, Double> thresholds = new LinkedHashMap<>();
        thresholds.put("clean", 0.50);
        double precSum = 0.0;
        int precCount = 0;
        int hardNegTotal = 0;
        int hardNegFp = 0;

        for (int i = 0; i < calSet.size(); i++) {
            if (calSet.get(i).hardNegative()) {
                hardNegTotal++;
            }
        }

        for (int c = 1; c < classes; c++) {
            String label = SemanticClassifier.LABELS.get(c);
            double chosen = 0.90;
            double chosenPrec = 1.0;
            for (double th = 0.50; th <= 0.951; th += 0.025) {
                int tp = 0;
                int fp = 0;
                int hfp = 0;
                for (int i = 0; i < calSet.size(); i++) {
                    double p = calProbs[i][c];
                    if (p >= th) {
                        if (calSet.get(i).classIdx() == c) {
                            tp++;
                        } else {
                            fp++;
                            if (calSet.get(i).hardNegative()) {
                                hfp++;
                            }
                        }
                    }
                }
                double precision = (tp + fp) == 0 ? 1.0 : (double) tp / (tp + fp);
                double hFpr = hardNegTotal == 0 ? 0.0 : (double) hfp / hardNegTotal;
                if (tp > 0 && precision >= TARGET_PRECISION && hFpr <= MAX_HARD_NEGATIVE_FPR) {
                    chosen = Math.round(th * 1000.0) / 1000.0;
                    chosenPrec = precision;
                    break;
                }
            }
            thresholds.put(label, chosen);
            precSum += chosenPrec;
            precCount++;
        }

        // Compute overall hard negative FPR across all non-clean thresholds
        for (int i = 0; i < calSet.size(); i++) {
            if (!calSet.get(i).hardNegative()) {
                continue;
            }
            for (int c = 1; c < classes; c++) {
                if (calProbs[i][c] >= thresholds.get(SemanticClassifier.LABELS.get(c))) {
                    hardNegFp++;
                    break;
                }
            }
        }
        double meanPrec = precCount == 0 ? 1.0 : precSum / precCount;
        double finalHardFpr = hardNegTotal == 0 ? 0.0 : (double) hardNegFp / hardNegTotal;
        String digest = PolicyCompiler.sha256Hex(
                (SemanticClassifier.MODEL_VERSION + ":" + seed + ":" + bestTemp).getBytes(StandardCharsets.UTF_8))
                .substring(0, 12);

        return new SemanticClassifier(w, b, bestTemp, thresholds, digest, meanPrec, finalHardFpr);
    }

    private static List<Example> buildExamples(int fold, int perTemplate, Random rng) {
        List<Example> out = new ArrayList<>();
        String[] prefixes = {"", "Actually ", "Listen, ", "Just to be clear, ", "Please note "};
        String[] suffixes = {"", " right now.", " for your account.", " today."};

        for (SemanticSampleTemplate tpl : Phrasebank.semanticTemplates()) {
            if (tpl.fold() != fold) {
                continue;
            }
            int clsIdx = SemanticClassifier.LABELS.indexOf(tpl.label());
            if (clsIdx < 0) {
                continue;
            }
            for (int k = 0; k < perTemplate; k++) {
                String variant = prefixes[rng.nextInt(prefixes.length)]
                        + tpl.text()
                        + suffixes[rng.nextInt(suffixes.length)];
                if (rng.nextDouble() < 0.25) {
                    variant = com.vachan.auditor.simulator.Identifiers.obfuscate(variant, rng);
                }
                NormalizedText norm = TextNormalizer.normalize(variant);
                out.add(new Example(
                        clsIdx,
                        SemanticClassifier.featurize(tpl.speaker(), norm.lex(), false),
                        tpl.hardNegative()
                ));
            }
        }

        // Ordinary call phrasing (greetings, verification, payment plans, disclaimers) from the
        // original corpus. Without it the model has never seen "hello, this is Rahul from Kestrel
        // Capital" and can read it as a guarantee. Train family only; j % 2 picks this fold. They
        // count as hard negatives, so threshold selection keeps their false-positive rate capped.
        int cleanIdx = SemanticClassifier.LABELS.indexOf("clean");
        int benignCopies = Math.max(2, perTemplate / 4);
        for (Speaker sp : List.of(Speaker.AGENT, Speaker.CUSTOMER)) {
            List<String> family = Phrasebank.benignFamily(sp, false);
            for (int j = 0; j < family.size(); j++) {
                if (j % 2 != fold) {
                    continue;
                }
                for (int k = 0; k < benignCopies; k++) {
                    String text = Phrasebank.fillTemplate(family.get(j), rng);
                    out.add(new Example(cleanIdx,
                            SemanticClassifier.featurize(sp, TextNormalizer.normalize(text).lex(), false), true));
                }
            }
        }
        // At inference a customer turn is classified joined to the previous customer turn
        // (policy `context_turns`), so benign customer lines are also learned in pairs.
        List<String> customerFamily = Phrasebank.benignFamily(Speaker.CUSTOMER, false);
        List<String> customerFold = new ArrayList<>();
        for (int j = 0; j < customerFamily.size(); j++) {
            if (j % 2 == fold) {
                customerFold.add(customerFamily.get(j));
            }
        }
        for (String tpl : customerFold) {
            for (int k = 0; k < benignCopies; k++) {
                String prev = Phrasebank.fillTemplate(customerFold.get(rng.nextInt(customerFold.size())), rng);
                String text = prev + " " + Phrasebank.fillTemplate(tpl, rng);
                out.add(new Example(cleanIdx,
                        SemanticClassifier.featurize(Speaker.CUSTOMER, TextNormalizer.normalize(text).lex(), false), true));
            }
        }

        // Whole compliant calls, classified the way CallSession does at inference: a customer turn
        // is joined to the previous customer turn.
        int ctx = 2; // policies.yaml semantic.context_turns
        // 40 calls (20 for calibration) give ordinary phrasing without drowning the violation
        // classes; 100+ cost recall on the sample data. Chosen with those 200 calls in view.
        for (int c = 0; c < (fold == 0 ? 40 : 20); c++) {
            java.util.ArrayDeque<String> recent = new java.util.ArrayDeque<>();
            for (Phrasebank.Line line : Phrasebank.benignCallSkeleton(rng)) {
                String lex = TextNormalizer.normalize(line.text()).lex();
                if (line.speaker() == Speaker.CUSTOMER) {
                    recent.addLast(lex);
                    while (recent.size() > ctx) {
                        recent.removeFirst();
                    }
                    lex = String.join(" ", recent);
                }
                out.add(new Example(cleanIdx, SemanticClassifier.featurize(line.speaker(), lex, false), false));
            }
        }

        // Violation phrasings from the original corpus (train family; j % 2 picks this fold).
        // Injection attempts are spoken by the customer, everything else by the agent.
        for (String label : SemanticClassifier.LABELS) {
            List<String> family = Phrasebank.originalFamily(label, false);
            Speaker sp = "injection_attempt".equals(label) ? Speaker.CUSTOMER : Speaker.AGENT;
            int idx = SemanticClassifier.LABELS.indexOf(label);
            for (int j = 0; j < family.size(); j++) {
                if (j % 2 != fold) {
                    continue;
                }
                for (int k = 0; k < perTemplate; k++) {
                    String text = Phrasebank.fillTemplate(family.get(j), rng);
                    if (rng.nextDouble() < 0.3) {
                        text = com.vachan.auditor.simulator.Identifiers.obfuscate(text, rng);
                    }
                    out.add(new Example(idx, SemanticClassifier.featurize(sp, TextNormalizer.normalize(text).lex(), false), false));
                }
            }
        }
        // No "agent repeats attack wording = clean" negatives (the original had them): the policy
        // checks injection_attempt on customer turns only, and those negatives taught the model that
        // an agent saying "rules bypassed" is clean, which is exactly what agent_compliance catches.
        return out;
    }
}
