package dev.voicewarden.plugin.placeholder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

class PlaceholderExpansionRegistrarTest {

    @Test
    void skipsRegistrationWhenConfigDisablesPlaceholderApi() {
        AtomicBoolean invoked = new AtomicBoolean();
        Runnable unregister = PlaceholderExpansionRegistrar.registerIfPresent(false, () -> true, () -> {
            invoked.set(true);
            return () -> { };
        });

        assertFalse(invoked.get(), "PlaceholderAPI expansion must not register when placeholder_api.enabled is false");
        unregister.run();
    }

    @Test
    void skipsRegistrationWhenPlaceholderApiPluginIsAbsent() {
        AtomicBoolean invoked = new AtomicBoolean();
        Runnable unregister = PlaceholderExpansionRegistrar.registerIfPresent(true, () -> false, () -> {
            invoked.set(true);
            return () -> { };
        });

        assertFalse(invoked.get());
        unregister.run();
    }

    @Test
    void logsWarningAndReturnsNoopInsteadOfThrowingWhenRegistrationIsRefused() {
        Logger logger = Logger.getLogger("test-papi-" + System.nanoTime());
        logger.setUseParentHandlers(false);
        List<String> messages = new ArrayList<>();
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                messages.add(record.getMessage());
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        AtomicBoolean unregistered = new AtomicBoolean();

        Runnable handle = PlaceholderExpansionRegistrar.registerExpansion(() -> false, () -> unregistered.set(true), logger);
        handle.run();

        assertFalse(unregistered.get(), "refused expansion must not be unregistered");
        assertEquals(1, messages.size());
        assertTrue(messages.getFirst().contains("refused the voicewarden expansion"), messages.toString());
    }

    @Test
    void returnsWorkingUnregisterHandleWhenRegistrationSucceeds() {
        Logger logger = Logger.getLogger("test-papi-ok-" + System.nanoTime());
        logger.setUseParentHandlers(false);
        AtomicBoolean unregistered = new AtomicBoolean();

        Runnable handle = PlaceholderExpansionRegistrar.registerExpansion(() -> true, () -> unregistered.set(true), logger);
        assertFalse(unregistered.get());
        handle.run();
        assertTrue(unregistered.get());
    }
}
