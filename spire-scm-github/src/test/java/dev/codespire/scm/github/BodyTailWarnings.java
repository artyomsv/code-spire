package dev.codespire.scm.github;

import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

final class BodyTailWarnings extends Handler implements BeforeEachCallback, AfterEachCallback {
    private final Logger logger = Logger.getLogger(BodyTail.class.getName());
    private final List<LogRecord> records = new CopyOnWriteArrayList<>();

    @Override public void beforeEach(ExtensionContext context) {
        logger.addHandler(this);
    }

    @Override public void afterEach(ExtensionContext context) {
        logger.removeHandler(this);
    }

    @Override public void publish(LogRecord record) {
        if (record.getLevel() == Level.WARNING) records.add(record);
    }

    @Override public void flush() {}
    @Override public void close() {}

    int size() {
        return records.size();
    }

    String message(int index) {
        LogRecord record = records.get(index);
        assertNull(record.getThrown());
        assertEquals(5, record.getParameters().length);
        return new SimpleFormatter().formatMessage(record);
    }
}
