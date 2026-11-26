package com.aetherchests.configlib;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.logging.Logger;

/**
 * Collects path-attributed configuration warnings and errors without aborting full config load.
 */
public final class ConfigDiagnostics {

    public enum Severity {
        WARN,
        ERROR
    }

    public record Entry(Severity severity, String source, String path, String message) {
        public String format() {
            String location = path == null || path.isEmpty() ? source : source + " -> " + path;
            return "[" + location + "] " + message;
        }
    }

    private final List<Entry> entries = new ArrayList<>();

    public void warn(String source, String path, String message) {
        entries.add(new Entry(Severity.WARN, source, path, message));
    }

    public void error(String source, String path, String message) {
        entries.add(new Entry(Severity.ERROR, source, path, message));
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    public boolean hasWarnings() {
        return entries.stream().anyMatch(e -> e.severity() == Severity.WARN);
    }

    public boolean hasErrors() {
        return entries.stream().anyMatch(e -> e.severity() == Severity.ERROR);
    }

    public List<Entry> entries() {
        return Collections.unmodifiableList(entries);
    }

    public void flush(Logger logger) {
        for (Entry entry : entries) {
            if (entry.severity() == Severity.ERROR) {
                logger.severe(entry.format());
            } else {
                logger.warning(entry.format());
            }
        }
    }
}
