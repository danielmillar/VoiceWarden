package dev.voicewarden.plugin.placeholder;

import dev.voicewarden.api.VoiceWardenAPI;
import dev.voicewarden.plugin.consent.ConsentView;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import java.util.logging.Logger;
import org.bukkit.Bukkit;

public final class PlaceholderExpansionRegistrar {

    public static final String PLUGIN_NAME = "PlaceholderAPI";

    private static final Runnable NOOP = () -> {
    };

    private PlaceholderExpansionRegistrar() {
    }

    public static Runnable registerIfPresent(VoiceWardenAPI api, ConsentView consent, String version) {
        return registerIfPresent(true, api, consent, version, Logger.getLogger(PlaceholderExpansionRegistrar.class.getName()));
    }

    public static Runnable registerIfPresent(
            boolean enabled, VoiceWardenAPI api, ConsentView consent, String version, Logger logger) {
        return registerIfPresent(
                enabled,
                () -> Bukkit.getPluginManager().isPluginEnabled(PLUGIN_NAME),
                () -> ExpansionHandle.register(api, consent, version, logger));
    }

    static Runnable registerIfPresent(boolean enabled, BooleanSupplier pluginPresent, Supplier<Runnable> registrar) {
        if (!enabled || !pluginPresent.getAsBoolean()) {
            return NOOP;
        }
        return registrar.get();
    }

    static Runnable registerExpansion(BooleanSupplier register, Runnable unregister, Logger logger) {
        if (!register.getAsBoolean()) {
            logger.warning("PlaceholderAPI refused the voicewarden expansion; another expansion may already use that identifier.");
            return NOOP;
        }
        return unregister;
    }

    private static final class ExpansionHandle {

        private ExpansionHandle() {
        }

        static Runnable register(VoiceWardenAPI api, ConsentView consent, String version, Logger logger) {
            VoiceWardenExpansion expansion = new VoiceWardenExpansion(api, consent, version);
            return registerExpansion(expansion::register, expansion::unregister, logger);
        }
    }
}
