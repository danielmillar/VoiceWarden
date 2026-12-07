package dev.voicewarden.plugin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.plugin.InvalidDescriptionException;
import org.bukkit.plugin.PluginDescriptionFile;
import org.junit.jupiter.api.Test;

class PluginYamlTest {

    @Test
    void pluginYamlParsesWithExpandedVersionAndOptInBypass() throws IOException, InvalidDescriptionException {
        PluginDescriptionFile description;
        try (InputStream in = PluginYamlTest.class.getClassLoader().getResourceAsStream("plugin.yml")) {
            assertNotNull(in, "plugin.yml must be on the classpath");
            description = new PluginDescriptionFile(new ByteArrayInputStream(in.readAllBytes()));
        }
        assertFalse(description.getVersion().isBlank() || description.getVersion().contains("${"),
                "the build must expand the version, got " + description.getVersion());
        Permission bypass = permission(description, "voicewarden.bypass");
        assertEquals(PermissionDefault.FALSE, bypass.getDefault());
        Permission admin = permission(description, "voicewarden.admin");
        assertFalse(admin.getChildren().containsKey("voicewarden.bypass"));
    }

    private static Permission permission(PluginDescriptionFile description, String name) {
        return description.getPermissions().stream().filter(permission -> permission.getName().equals(name)).findFirst()
                .orElseThrow(() -> new AssertionError(name + " is not declared"));
    }
}
