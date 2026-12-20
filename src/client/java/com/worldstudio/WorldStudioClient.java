package com.worldstudio;

import com.mojang.blaze3d.platform.InputConstants;
import com.worldstudio.ui.SaveEditorScreen;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class WorldStudioClient implements ClientModInitializer {
    public static final String MOD_ID = "worldstudio";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    public static boolean bypassGridOnce = false;
    private static KeyMapping openEditorKey;

    @Override
    public void onInitializeClient() {
        KeyMapping.Category cat = KeyMapping.Category.register(Identifier.fromNamespaceAndPath(MOD_ID, "main"));
        openEditorKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.worldstudio.open_editor",
                InputConstants.Type.KEYBOARD,
                InputConstants.KEY_F7,
                cat
        ));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (client.player == null || client.level == null) return;
            while (openEditorKey.consumeClick()) {
                SaveEditorScreen.openInGame(client);
            }
        });
    }
}
