package com.vachan.auditor;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.vachan.auditor.engine.PolicyStore;
import com.vachan.auditor.engine.SemanticClassifier;
import com.vachan.auditor.engine.Tier2Trainer;
import com.vachan.auditor.simulator.BenchmarkRunner;
import com.vachan.auditor.simulator.CallGenerator;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Random;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Application entry point supporting HTTP server mode ({@code serve}, default) as well as
 * headless CLI commands ({@code train}, {@code benchmark}, {@code audit}, {@code gen-samples}, {@code all}).
 */
@SpringBootApplication
public class Application {
    public static void main(String[] args) throws Exception {
        String cmd = args.length > 0 ? args[0].trim().toLowerCase() : "serve";
        switch (cmd) {
            case "train" -> runTrain();
            case "benchmark" -> System.exit(gatesExitCode(runBenchmark()));
            case "audit" -> runAuditSamples();
            case "gen-samples" -> runGenSamples();
            case "all" -> {
                // The reviewer path: train, audit the sample file, run the full benchmark,
                // then exit non-zero if any invariant gate fails. It does not start a server.
                long t0 = System.nanoTime();
                banner("STEP 1/3 - train the Tier-2 classifier (deterministic)");
                runTrain();
                banner("STEP 2/3 - audit the sample evaluation data");
                runAuditSamples();
                banner("STEP 3/3 - day replay + held-out adversarial benchmark");
                Map<String, Object> report = runBenchmark();
                int rc = gatesExitCode(report);
                System.out.printf("%nReport: reports/benchmark_report.json - total %.1fs%n", (System.nanoTime() - t0) / 1e9);
                System.exit(rc);
            }
            case "serve" -> SpringApplication.run(Application.class, args);
            default -> {
                if (cmd.startsWith("--")) {
                    SpringApplication.run(Application.class, args);
                } else {
                    System.err.println("Unknown command: " + cmd + " (expected serve|train|benchmark|audit|gen-samples|all)");
                    System.exit(2);
                }
            }
        }
    }

    private static void banner(String title) {
        String rule = "=".repeat(78);
        System.out.println(rule + "\n " + title + "\n" + rule);
    }

    /** Prints the seven invariant gates and returns the process exit code (0 only when all pass). */
    static int gatesExitCode(Map<String, Object> report) {
        Map<String, Boolean> gates = BenchmarkRunner.gates(report);
        System.out.println("Invariant gates:");
        gates.forEach((name, ok) -> System.out.println("  [" + (ok ? "PASS" : "FAIL") + "] " + name));
        return gates.values().stream().allMatch(Boolean::booleanValue) ? 0 : 1;
    }

    private static void runTrain() {
        Path artDir = Path.of(envOrDefault("VACHAN_ARTIFACT_DIR", "artifacts"));
        SemanticClassifier clf = Tier2Trainer.train();
        Path target = Tier2Trainer.defaultArtifactPath(artDir);
        try {
            clf.save(target);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        System.out.println("Trained Tier-2 model " + clf.modelVersion()
                + " digest=" + clf.modelDigest()
                + " T=" + clf.temperature()
                + " thresholds=" + clf.thresholds()
                + " saved=" + target);
    }

    /** Defaults match the documented run: 100,000 replay calls, 20,000 adversarial, a 5,000-call burst, seed 2026. */
    private static Map<String, Object> runBenchmark() throws Exception {
        Path policyPath = Path.of(envOrDefault("VACHAN_POLICY_PATH", "config/policies.yaml"));
        Path artDir = Path.of(envOrDefault("VACHAN_ARTIFACT_DIR", "artifacts"));
        Path samplePath = Path.of(envOrDefault("VACHAN_SAMPLE_CALLS_PATH", "data/sample_calls.jsonl"));
        int replay = Integer.parseInt(envOrDefault("VACHAN_REPLAY_CALLS", "100000"));
        int adversarial = Integer.parseInt(envOrDefault("VACHAN_EVAL_CALLS", "20000"));
        int burst = Integer.parseInt(envOrDefault("VACHAN_BURST_CALLS", "5000"));
        int seed = Integer.parseInt(envOrDefault("VACHAN_SEED", "2026"));
        PolicyStore store = new PolicyStore(policyPath);
        SemanticClassifier sem = Tier2Trainer.loadOrTrain(artDir);

        Map<String, Object> report = BenchmarkRunner.runFull(store, sem, samplePath, replay, adversarial, burst, seed, null);
        Path outPath = Path.of(envOrDefault("VACHAN_REPORT_PATH", "reports/benchmark_report.json"));
        if (outPath.getParent() != null) {
            Files.createDirectories(outPath.getParent());
        }
        ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
        Files.writeString(outPath, mapper.writeValueAsString(report) + "\n");
        printSummary(report);
        return report;
    }

    @SuppressWarnings("unchecked")
    private static void printSummary(Map<String, Object> r) {
        Map<String, Object> day = (Map<String, Object>) r.get("day_replay");
        Map<String, Object> adv = (Map<String, Object>) r.get("heldout_adversarial");
        Map<String, Object> lat = (Map<String, Object>) day.get("latency_us_per_call");
        Map<String, Object> burst = (Map<String, Object>) r.get("burst");
        System.out.printf("Day replay        %,d calls - %.1f calls/s - p50 %s us, p99 %s us - macro-F1 %s%n",
                ((Number) day.get("calls")).intValue(), ((Number) day.get("throughput_calls_per_s")).doubleValue(),
                lat.get("p50"), lat.get("p99"), day.get("macro_f1"));
        System.out.printf("Held-out attacks  %,d calls - macro-F1 %s - precision %s - recall %s%n",
                ((Number) adv.get("calls")).intValue(), adv.get("macro_f1"), adv.get("micro_precision"), adv.get("micro_recall"));
        System.out.printf("Burst             %s calls through a %s-slot queue - %s dropped - max depth %s%n",
                burst.get("burst_calls"), burst.get("queue_capacity"), burst.get("dropped"), burst.get("max_queue_depth"));
    }

    private static void runAuditSamples() throws Exception {
        Path policyPath = Path.of(envOrDefault("VACHAN_POLICY_PATH", "config/policies.yaml"));
        Path artDir = Path.of(envOrDefault("VACHAN_ARTIFACT_DIR", "artifacts"));
        Path samplePath = Path.of(envOrDefault("VACHAN_SAMPLE_CALLS_PATH", "data/sample_calls.jsonl"));
        PolicyStore store = new PolicyStore(policyPath);
        SemanticClassifier sem = Tier2Trainer.loadOrTrain(artDir);
        Map<String, Object> summary = BenchmarkRunner.evaluateSampleData(samplePath, store, sem);
        if (summary == null) {
            System.out.println("{\"calls\":0,\"note\":\"sample_calls.jsonl not found\"}");
            return;
        }
        ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
        System.out.println(mapper.writeValueAsString(summary));
    }

    private static void runGenSamples() throws Exception {
        Path outPath = Path.of(envOrDefault("VACHAN_SAMPLE_CALLS_PATH", "data/sample_calls.jsonl"));
        Files.createDirectories(outPath.getParent());
        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        Random rng = new Random(42L);
        var batch = CallGenerator.generateBatch(rng, 200, 0.30, "all", 0.30, "gen");
        StringBuilder sb = new StringBuilder();
        for (var gc : batch) {
            Map<String, Object> line = Map.of(
                    "transcript", gc.transcript(),
                    "expected_categories", gc.expectedCategories(),
                    "acceptable_extra", gc.allowedExtraCategories()
            );
            sb.append(mapper.writeValueAsString(line)).append('\n');
        }
        Files.writeString(outPath, sb.toString());
        System.out.println("Generated " + batch.size() + " synthetic calls at " + outPath);
    }

    private static String envOrDefault(String key, String fallback) {
        String val = System.getenv(key);
        return (val == null || val.isBlank()) ? fallback : val;
    }
}
