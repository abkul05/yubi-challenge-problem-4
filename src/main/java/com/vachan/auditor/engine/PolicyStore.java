package com.vachan.auditor.engine;

import com.vachan.auditor.engine.PolicyCompiler.CompiledPolicy;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Thread-safe, hot-reloadable, fail-safe policy store.
 * Falls back to the last-known-good compiled policy if an edit is invalid.
 */
public final class PolicyStore {
    private final Path diskPath;
    private final String defaultYaml;
    private final AtomicReference<CompiledPolicy> current;
    private volatile long lastModifiedNs = -1L;
    private volatile String lastError;

    public PolicyStore(Path diskPath) {
        this.diskPath = diskPath;
        this.defaultYaml = readDefaultClasspathYaml();
        String initialYaml = loadInitialYaml(diskPath, this.defaultYaml);
        CompiledPolicy compiled = PolicyCompiler.compile(initialYaml);
        this.current = new AtomicReference<>(compiled);
        updateMtime();
    }

    public CompiledPolicy current() {
        return current.get();
    }

    public Path diskPath() {
        return diskPath;
    }

    public String lastError() {
        return lastError;
    }

    /** Checks disk modification time and hot-reloads atomically if modified. */
    public boolean maybeReload() {
        if (diskPath == null || !Files.isRegularFile(diskPath)) {
            return false;
        }
        try {
            long mtime = Files.getLastModifiedTime(diskPath).toInstant().toEpochMilli() * 1_000_000L
                    + Files.getLastModifiedTime(diskPath).toInstant().getNano();
            if (mtime == lastModifiedNs) {
                return false;
            }
            return reload();
        } catch (IOException e) {
            lastError = e.getMessage();
            return false;
        }
    }

    public synchronized boolean reload() {
        if (diskPath == null || !Files.isRegularFile(diskPath)) {
            return false;
        }
        try {
            String raw = Files.readString(diskPath, StandardCharsets.UTF_8);
            CompiledPolicy compiled = PolicyCompiler.compile(raw);
            current.set(compiled);
            lastError = null;
            updateMtime();
            return true;
        } catch (Exception e) {
            lastError = e.getMessage();
            return false;
        }
    }

    public synchronized CompiledPolicy publish(String yamlText, boolean persistToDisk) {
        CompiledPolicy compiled = PolicyCompiler.compile(yamlText);
        if (persistToDisk && diskPath != null) {
            try {
                if (diskPath.getParent() != null) {
                    Files.createDirectories(diskPath.getParent());
                }
                Files.writeString(diskPath, yamlText, StandardCharsets.UTF_8);
                updateMtime();
            } catch (IOException e) {
                throw new IllegalStateException("Failed writing policy to disk: " + e.getMessage(), e);
            }
        }
        current.set(compiled);
        lastError = null;
        return compiled;
    }

    public synchronized CompiledPolicy resetToDefault(boolean persistToDisk) {
        return publish(defaultYaml, persistToDisk);
    }

    private void updateMtime() {
        if (diskPath != null && Files.isRegularFile(diskPath)) {
            try {
                var ft = Files.getLastModifiedTime(diskPath).toInstant();
                lastModifiedNs = ft.toEpochMilli() * 1_000_000L + ft.getNano();
            } catch (IOException ignored) {
            }
        }
    }

    private static String loadInitialYaml(Path diskPath, String fallback) {
        if (diskPath != null && Files.isRegularFile(diskPath)) {
            try {
                return Files.readString(diskPath, StandardCharsets.UTF_8);
            } catch (IOException ignored) {
            }
        }
        return fallback;
    }

    private static String readDefaultClasspathYaml() {
        try (InputStream in = PolicyStore.class.getResourceAsStream("/policies.yaml")) {
            if (in == null) {
                throw new IllegalStateException("Missing bundled /policies.yaml classpath resource");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Unable to read /policies.yaml", e);
        }
    }
}
