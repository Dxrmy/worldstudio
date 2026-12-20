package com.worldstudio.ui;

import com.mojang.blaze3d.platform.NativeImage;
import com.worldstudio.WorldStudioClient;
import com.worldstudio.data.SaveDataManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.SnbtPrinterTagVisitor;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.TagParser;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.Container;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.level.storage.TagValueInput;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public class SaveEditorScreen extends Screen {
    private final Screen parent;
    private final Path worldDir;
    private final String worldTitle;
    private final boolean inGame;

    private int activeTab = 0; // 0=World, 1=Player, 2=Inventory, 3=Map, 4=MCEdit
    private String statusMsg = "";

    // World tab state
    private CompoundTag levelRoot;
    private String editWorldName;
    private int editGameType = 0;
    private int editDifficulty = 2;
    private boolean editCheats = true;
    private boolean editHardcore = false;
    private EditBox worldNameBox, spawnXBox, spawnYBox, spawnZBox, timeBox;
    private int editWeather = 0; // 0=Clear, 1=Rain, 2=Thunder
    private long seedValue = 0L;
    private CompoundTag gameRulesTag = new CompoundTag();
    private boolean ruleKeepInv = false;
    private boolean ruleDaylight = true;
    private boolean ruleWeather = true;
    private boolean ruleMobSpawn = true;
    private boolean ruleMobGrief = true;

    // Player tab state
    private final List<Path> playerFiles = new ArrayList<>();
    private int playerFileIdx = 0; // -1 = Data.Player in level.dat, >=0 = playerFiles.get(idx)
    private CompoundTag activePlayerRoot = null;
    private boolean playerFromLevelDat = true;
    private double pPosX = 0, pPosY = 64, pPosZ = 0;
    private int pDimIdx = 0; // 0=Overworld, 1=Nether, 2=End
    private float pHealth = 20f;
    private int pFood = 20;
    private float pSat = 5f;
    private int pXpLevel = 0;
    private short pAir = 300;
    private short pFire = 0;
    private int pGameMode = 0;
    private boolean pMayfly = false, pFlying = false, pInvuln = false, pInstabuild = false;
    private float pWalkSpeed = 0.1f, pFlySpeed = 0.05f;
    private EditBox pXBox, pYBox, pZBox, pHealthBox, pFoodBox, pSatBox, pXpBox, pAirBox, pFireBox, pWalkBox, pFlyBox;

    // Inventory tab state (0..35 main/hotbar, 36..39 armor, 40 offhand, 41..67 ender chest)
    private final ItemStack[] slots = new ItemStack[68];
    private final CompoundTag[] slotTags = new CompoundTag[68];
    private int selectedSlot = 0;
    private int dragFromSlot = -1;
    private EditBox itemIdBox, itemCountBox, customNameBox, damageBox, enchIdBox, enchLvlBox, snbtBox;

    // Map & Chunk state
    private final Map<Long, Integer> chunkSectors = new HashMap<>();
    private int mapDim = 0; // 0=Overworld, -1=Nether, 1=End
    private boolean mapTerrainMode = true;
    private double mapCenterX = 0.0;
    private double mapCenterZ = 0.0;
    private double mapZoom = 4.0;
    private int selChunkX = Integer.MIN_VALUE;
    private int selChunkZ = Integer.MIN_VALUE;
    private boolean confirmChunkDelete = false;
    private Button deleteChunkBtn;
    private double mapPressX = 0, mapPressY = 0;
    private double mapDragDist = 0;
    private boolean mapDragging = false;
    private int spawnX = 0, spawnY = 64, spawnZ = 0;

    // Map texture caches (LRU / chunk tiles + baked density)
    private Identifier densityTexId = null;
    private int densityMinX = 0, densityMinZ = 0, densityW = 1, densityH = 1;
    private final Map<Long, Identifier> mapTileCache = new LinkedHashMap<>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, Identifier> eldest) {
            if (size() > 384) {
                Identifier tid = eldest.getValue();
                if (tid != null) Minecraft.getInstance().execute(() -> Minecraft.getInstance().getTextureManager().release(tid));
                return true;
            }
            return false;
        }
    };
    private final java.util.Set<Long> pendingTiles = java.util.Collections.synchronizedSet(new java.util.HashSet<>());
    private final BlockPos.MutableBlockPos liveSamplePos = new BlockPos.MutableBlockPos();

    // Per-world MCEdit state
    private static final class MCEditWorldState {
        BlockPos pos1 = null;
        BlockPos pos2 = null;
        final List<ClipboardEntry> clipboard = new ArrayList<>();
        final Deque<List<ClipboardEntry>> undoStack = new ArrayDeque<>();
    }
    private static final Map<String, MCEditWorldState> WORLD_MCEDIT_STATES = new HashMap<>();
    private EditBox blockIdBox, replaceFromBox;
    private Button undoBtn;

    private record ClipboardEntry(int dx, int dy, int dz, BlockState state, CompoundTag blockEntityNbt) {}

    public SaveEditorScreen(Screen parent, Path worldDir, String worldTitle, boolean inGame) {
        super(Component.literal("WorldStudio — " + worldTitle));
        this.parent = parent;
        this.worldDir = worldDir;
        this.worldTitle = worldTitle;
        this.editWorldName = worldTitle;
        this.inGame = inGame;
        for (int i = 0; i < slots.length; i++) {
            slots[i] = ItemStack.EMPTY;
            slotTags[i] = null;
        }
        loadInitialData();
    }

    public static void openInGame(Minecraft mc) {
        mc.setScreenAndShow(new SaveEditorScreen(null, null, "Live World", true));
    }

    private MCEditWorldState mcedit() {
        String key = inGame ? ("live:" + (Minecraft.getInstance().getSingleplayerServer() != null
                ? Minecraft.getInstance().getSingleplayerServer().getWorldData().getLevelName() : "default"))
                : (worldDir != null ? worldDir.toAbsolutePath().toString() : "none");
        return WORLD_MCEDIT_STATES.computeIfAbsent(key, k -> new MCEditWorldState());
    }

    private void loadInitialData() {
        Minecraft mc = Minecraft.getInstance();
        if (inGame) {
            IntegratedServer srv = mc.getSingleplayerServer();
            if (srv != null && mc.player != null) {
                var wd = srv.getWorldData();
                editWorldName = wd.getLevelName();
                editDifficulty = wd.getDifficulty().getId();
                editHardcore = wd.isHardcore();
                editGameType = mc.gameMode != null ? mc.gameMode.getPlayerMode().getId() : wd.getGameType().getId();
                ServerLevel overworld = srv.overworld();
                if (overworld != null) {
                    LevelData.RespawnData rd = overworld.getRespawnData();
                    spawnX = rd.pos().getX();
                    spawnY = rd.pos().getY();
                    spawnZ = rd.pos().getZ();
                    editWeather = overworld.isThundering() ? 2 : (overworld.isRaining() ? 1 : 0);
                    seedValue = overworld.getSeed();
                }
                pPosX = mc.player.getX();
                pPosY = mc.player.getY();
                pPosZ = mc.player.getZ();
                pHealth = mc.player.getHealth();
                pFood = mc.player.getFoodData().getFoodLevel();
                pSat = mc.player.getFoodData().getSaturationLevel();
                pXpLevel = mc.player.experienceLevel;
                pAir = (short) mc.player.getAirSupply();
                pFire = (short) mc.player.getRemainingFireTicks();
                pGameMode = editGameType;
                pMayfly = mc.player.getAbilities().mayfly;
                pFlying = mc.player.getAbilities().flying;
                pInvuln = mc.player.getAbilities().invulnerable;
                pInstabuild = mc.player.getAbilities().instabuild;
                pWalkSpeed = mc.player.getAbilities().getWalkingSpeed();
                pFlySpeed = mc.player.getAbilities().getFlyingSpeed();
                ResourceKey<Level> dim = mc.player.level().dimension();
                pDimIdx = dim == Level.NETHER ? 1 : (dim == Level.END ? 2 : 0);

                for (int i = 0; i < 41; i++) slots[i] = mc.player.getInventory().getItem(i).copy();
                UUID uuid = mc.player.getUUID();
                ServerPlayer sp = srv.getPlayerList().getPlayer(uuid);
                if (sp != null) {
                    Container ec = sp.getEnderChestInventory();
                    for (int i = 0; i < 27; i++) slots[41 + i] = ec.getItem(i).copy();
                }
                mapCenterX = pPosX;
                mapCenterZ = pPosZ;
            }
            return;
        }
        if (worldDir != null) {
            levelRoot = SaveDataManager.readLevelDat(worldDir);
            if (levelRoot != null && levelRoot.contains("Data")) {
                CompoundTag data = levelRoot.getCompoundOrEmpty("Data");
                editWorldName = data.getStringOr("LevelName", worldTitle);
                editGameType = data.getIntOr("GameType", 0);
                editCheats = data.getByteOr("allowCommands", (byte) 1) != 0;
                if (data.contains("difficulty_settings")) {
                    CompoundTag ds = data.getCompoundOrEmpty("difficulty_settings");
                    String dStr = ds.getStringOr("difficulty", "normal").toLowerCase(Locale.ROOT);
                    editDifficulty = switch (dStr) {
                        case "peaceful" -> 0;
                        case "easy" -> 1;
                        case "hard" -> 3;
                        default -> 2;
                    };
                    editHardcore = ds.getByteOr("hardcore", (byte) 0) != 0;
                } else {
                    editDifficulty = data.getByteOr("Difficulty", (byte) 2);
                    editHardcore = data.getByteOr("hardcore", (byte) 0) != 0;
                }
                if (data.contains("spawn")) {
                    int[] pos = data.getCompoundOrEmpty("spawn").getIntArray("pos").orElse(new int[]{0, 64, 0});
                    if (pos.length >= 3) {
                        spawnX = pos[0]; spawnY = pos[1]; spawnZ = pos[2];
                    }
                } else {
                    spawnX = data.getIntOr("SpawnX", 0);
                    spawnY = data.getIntOr("SpawnY", 64);
                    spawnZ = data.getIntOr("SpawnZ", 0);
                }
            }
            seedValue = SaveDataManager.readSeed(worldDir, levelRoot);
            editWeather = SaveDataManager.readWeather(worldDir, levelRoot);
            gameRulesTag = SaveDataManager.readGameRules(worldDir, levelRoot);
            ruleKeepInv = readRuleBool("minecraft:keep_inventory", "keepInventory", false);
            ruleDaylight = readRuleBool("minecraft:advance_time", "doDaylightCycle", true);
            ruleWeather = readRuleBool("minecraft:advance_weather", "doWeatherCycle", true);
            ruleMobSpawn = readRuleBool("minecraft:spawn_mobs", "doMobSpawning", true);
            ruleMobGrief = readRuleBool("minecraft:mob_griefing", "mobGriefing", true);

            playerFiles.clear();
            playerFiles.addAll(SaveDataManager.scanPlayerDataFiles(worldDir));
            if (!playerFiles.isEmpty()) {
                playerFileIdx = 0;
            } else {
                playerFileIdx = -1;
            }
            loadSelectedPlayerData();
            reloadRegionChunks();
            mapCenterX = (pPosX != 0 || pPosZ != 0) ? pPosX / 16.0 : spawnX / 16.0;
            mapCenterZ = (pPosX != 0 || pPosZ != 0) ? pPosZ / 16.0 : spawnZ / 16.0;
        }
    }

    private boolean readRuleBool(String modernKey, String legacyKey, boolean def) {
        if (gameRulesTag.contains(modernKey)) {
            Tag t = gameRulesTag.get(modernKey);
            if (t instanceof net.minecraft.nbt.ByteTag bt) return bt.byteValue() != 0;
            return Boolean.parseBoolean(gameRulesTag.getStringOr(modernKey, String.valueOf(def)));
        }
        if (gameRulesTag.contains(legacyKey)) {
            return Boolean.parseBoolean(gameRulesTag.getStringOr(legacyKey, String.valueOf(def)));
        }
        return def;
    }

    private void writeRuleBool(String modernKey, String legacyKey, boolean val) {
        if (gameRulesTag.contains(modernKey) || !gameRulesTag.contains(legacyKey)) {
            gameRulesTag.putByte(modernKey, (byte) (val ? 1 : 0));
        } else {
            gameRulesTag.putString(legacyKey, String.valueOf(val));
        }
    }

    private void loadSelectedPlayerData() {
        for (int i = 0; i < slots.length; i++) {
            slots[i] = ItemStack.EMPTY;
            slotTags[i] = null;
        }
        CompoundTag playerTag = null;
        if (playerFileIdx >= 0 && playerFileIdx < playerFiles.size()) {
            activePlayerRoot = SaveDataManager.readNbtFile(playerFiles.get(playerFileIdx));
            playerTag = activePlayerRoot;
            playerFromLevelDat = false;
        } else if (levelRoot != null && levelRoot.contains("Data")) {
            CompoundTag data = levelRoot.getCompoundOrEmpty("Data");
            if (data.contains("Player")) {
                activePlayerRoot = data.getCompoundOrEmpty("Player").copy();
                playerTag = activePlayerRoot;
                playerFromLevelDat = true;
            }
        }
        if (playerTag == null) {
            activePlayerRoot = new CompoundTag();
            return;
        }
        ListTag posList = playerTag.getListOrEmpty("Pos");
        if (posList.size() >= 3) {
            pPosX = posList.getDoubleOr(0, 0.0);
            pPosY = posList.getDoubleOr(1, 64.0);
            pPosZ = posList.getDoubleOr(2, 0.0);
        }
        String dimStr = playerTag.getStringOr("Dimension", "minecraft:overworld");
        pDimIdx = dimStr.contains("nether") ? 1 : (dimStr.contains("end") ? 2 : 0);
        pHealth = playerTag.getFloatOr("Health", 20f);
        pFood = playerTag.getIntOr("foodLevel", 20);
        pSat = playerTag.getFloatOr("foodSaturationLevel", 5f);
        pXpLevel = playerTag.getIntOr("XpLevel", 0);
        pAir = playerTag.getShortOr("Air", (short) 300);
        pFire = playerTag.getShortOr("Fire", (short) 0);
        pGameMode = playerTag.getIntOr("playerGameType", editGameType);
        CompoundTag ab = playerTag.getCompoundOrEmpty("abilities");
        pMayfly = ab.getByteOr("mayfly", (byte) 0) != 0;
        pFlying = ab.getByteOr("flying", (byte) 0) != 0;
        pInvuln = ab.getByteOr("invulnerable", (byte) 0) != 0;
        pInstabuild = ab.getByteOr("instabuild", (byte) 0) != 0;
        pWalkSpeed = ab.getFloatOr("walkSpeed", 0.1f);
        pFlySpeed = ab.getFloatOr("flySpeed", 0.05f);

        loadSlotList(playerTag.getListOrEmpty("Inventory"), 0);
        loadSlotList(playerTag.getListOrEmpty("EnderItems"), 41);
        if (playerTag.contains("equipment")) {
            CompoundTag eq = playerTag.getCompoundOrEmpty("equipment");
            loadEquipTag(eq.getCompoundOrEmpty("feet"), 36);
            loadEquipTag(eq.getCompoundOrEmpty("legs"), 37);
            loadEquipTag(eq.getCompoundOrEmpty("chest"), 38);
            loadEquipTag(eq.getCompoundOrEmpty("head"), 39);
            loadEquipTag(eq.getCompoundOrEmpty("offhand"), 40);
        }
    }

    private void loadSlotList(ListTag list, int baseOffset) {
        for (Tag t : list) {
            if (!(t instanceof CompoundTag ct)) continue;
            int rawSlot = ct.getByteOr("Slot", (byte) -1) & 0xFF;
            int targetIdx = -1;
            if (baseOffset == 41 && rawSlot < 27) {
                targetIdx = 41 + rawSlot;
            } else if (baseOffset == 0) {
                if (rawSlot < 36) targetIdx = rawSlot;
                else if (rawSlot >= 100 && rawSlot <= 103) targetIdx = 36 + (rawSlot - 100);
                else if (rawSlot == 150) targetIdx = 40;
            }
            if (targetIdx >= 0 && targetIdx < slots.length) {
                loadEquipTag(ct, targetIdx);
            }
        }
    }

    private void loadEquipTag(CompoundTag ct, int targetIdx) {
        if (ct == null || ct.isEmpty()) return;
        String idStr = ct.getStringOr("id", "minecraft:air");
        int count = Math.max(1, ct.getIntOr("count", ct.getByteOr("Count", (byte) 1)));
        Identifier id = Identifier.tryParse(idStr);
        Item item = id != null ? BuiltInRegistries.ITEM.getValue(id) : Items.AIR;
        if (item != Items.AIR) {
            slots[targetIdx] = new ItemStack(item, Math.min(99, count));
            slotTags[targetIdx] = ct.copy();
        }
    }

    private Path resolveRegionDir() {
        if (worldDir == null) return null;
        String dimFolder = mapDim == -1 ? "the_nether" : (mapDim == 1 ? "the_end" : "overworld");
        Path modern = worldDir.resolve("dimensions").resolve("minecraft").resolve(dimFolder).resolve("region");
        Path legacy = mapDim == -1 ? worldDir.resolve("DIM-1").resolve("region")
                : (mapDim == 1 ? worldDir.resolve("DIM1").resolve("region") : worldDir.resolve("region"));
        if (hasMcaFiles(modern)) return modern;
        if (hasMcaFiles(legacy)) return legacy;
        return Files.isDirectory(modern) ? modern : legacy;
    }

    private static boolean hasMcaFiles(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) return false;
        try (var s = Files.list(dir)) {
            return s.anyMatch(p -> p.getFileName().toString().endsWith(".mca"));
        } catch (Exception e) {
            return false;
        }
    }

    private void reloadRegionChunks() {
        chunkSectors.clear();
        clearMapTextures();
        Path regDir = resolveRegionDir();
        if (regDir != null) {
            chunkSectors.putAll(SaveDataManager.scanRegionChunks(regDir));
            bakeDensityTexture();
        }
    }

    private void clearMapTextures() {
        Minecraft mc = Minecraft.getInstance();
        if (densityTexId != null) {
            mc.getTextureManager().release(densityTexId);
            densityTexId = null;
        }
        for (Identifier tid : mapTileCache.values()) {
            if (tid != null) mc.getTextureManager().release(tid);
        }
        mapTileCache.clear();
        pendingTiles.clear();
    }

    private void bakeDensityTexture() {
        if (chunkSectors.isEmpty()) return;
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE;
        int minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
        for (long key : chunkSectors.keySet()) {
            int cx = (int) (key >> 32);
            int cz = (int) key;
            if (cx < minX) minX = cx;
            if (cx > maxX) maxX = cx;
            if (cz < minZ) minZ = cz;
            if (cz > maxZ) maxZ = cz;
        }
        densityMinX = minX;
        densityMinZ = minZ;
        densityW = Math.min(2048, Math.max(1, maxX - minX + 1));
        densityH = Math.min(2048, Math.max(1, maxZ - minZ + 1));
        NativeImage img = new NativeImage(densityW, densityH, true);
        for (Map.Entry<Long, Integer> en : chunkSectors.entrySet()) {
            int cx = (int) (en.getKey() >> 32) - densityMinX;
            int cz = (int) (long) en.getKey() - densityMinZ;
            if (cx >= 0 && cx < densityW && cz >= 0 && cz < densityH) {
                int sec = Math.min(255, en.getValue() * 8);
                int abgr = 0xFF000000 | (40 << 16) | (Math.max(90, sec) << 8) | 30;
                img.setPixelABGR(cx, cz, abgr);
            }
        }
        densityTexId = Identifier.fromNamespaceAndPath(WorldStudioClient.MOD_ID, "map_density_" + System.nanoTime());
        Minecraft.getInstance().getTextureManager().register(densityTexId, new DynamicTexture(() -> "worldstudio_density", img));
    }

    @Override
    public void removed() {
        clearMapTextures();
        super.removed();
    }

    @Override
    protected void init() {
        super.init();
        int tabW = Math.min(82, (this.width - 100) / 5);
        String[] names = {"World", "Player", "Inventory", "Map", "MCEdit"};
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            Button tb = Button.builder(Component.literal(names[i]), b -> {
                activeTab = idx;
                statusMsg = "";
                rebuildWidgets();
            }).bounds(14 + i * (tabW + 3), 20, tabW, 18).build();
            tb.active = (activeTab != i);
            this.addRenderableWidget(tb);
        }

        this.addRenderableWidget(Button.builder(Component.literal("Back"), b ->
                Minecraft.getInstance().setScreenAndShow(parent)
        ).bounds(this.width - 74, 20, 60, 18).build());

        if (activeTab == 0) initWorldTab();
        else if (activeTab == 1) initPlayerTab();
        else if (activeTab == 2) initInventoryTab();
        else if (activeTab == 3) initMapTab();
        else initMCEditTab();
    }

    private void initWorldTab() {
        int col1 = 24;
        int col2 = Math.max(col1 + 210, this.width / 2 + 10);
        int fieldW = Math.min(180, this.width / 2 - 44);
        int y = 56;

        worldNameBox = new EditBox(this.font, col1, y, fieldW, 18, Component.literal("World Name"));
        worldNameBox.setValue(editWorldName);
        this.addRenderableWidget(worldNameBox);

        this.addRenderableWidget(Button.builder(Component.literal("Mode: " + GameType.byId(editGameType).getShortDisplayName().getString()), b -> {
            editGameType = (editGameType + 1) % 4;
            b.setMessage(Component.literal("Mode: " + GameType.byId(editGameType).getShortDisplayName().getString()));
        }).bounds(col2, y, 130, 18).build());

        this.addRenderableWidget(Button.builder(Component.literal("Diff: " + Difficulty.byId(editDifficulty).getDisplayName().getString()), b -> {
            editDifficulty = (editDifficulty + 1) % 4;
            b.setMessage(Component.literal("Diff: " + Difficulty.byId(editDifficulty).getDisplayName().getString()));
        }).bounds(col2 + 136, y, 118, 18).build());

        y += 34;
        int sW = Math.max(48, (fieldW - 12) / 3);
        spawnXBox = new EditBox(this.font, col1, y, sW, 18, Component.literal("Spawn X"));
        spawnYBox = new EditBox(this.font, col1 + sW + 6, y, sW, 18, Component.literal("Spawn Y"));
        spawnZBox = new EditBox(this.font, col1 + (sW + 6) * 2, y, sW, 18, Component.literal("Spawn Z"));
        spawnXBox.setValue(String.valueOf(spawnX));
        spawnYBox.setValue(String.valueOf(spawnY));
        spawnZBox.setValue(String.valueOf(spawnZ));
        this.addRenderableWidget(spawnXBox);
        this.addRenderableWidget(spawnYBox);
        this.addRenderableWidget(spawnZBox);

        this.addRenderableWidget(Button.builder(Component.literal("Cheats: " + (editCheats ? "ON" : "OFF")), b -> {
            editCheats = !editCheats;
            b.setMessage(Component.literal("Cheats: " + (editCheats ? "ON" : "OFF")));
        }).bounds(col2, y, 94, 18).build());

        this.addRenderableWidget(Button.builder(Component.literal("Hardcore: " + (editHardcore ? "ON" : "OFF")), b -> {
            editHardcore = !editHardcore;
            b.setMessage(Component.literal("Hardcore: " + (editHardcore ? "ON" : "OFF")));
        }).bounds(col2 + 100, y, 100, 18).build());

        y += 34;
        timeBox = new EditBox(this.font, col1, y, 110, 18, Component.literal("DayTime"));
        long curTime = inGame && Minecraft.getInstance().level != null
                ? Minecraft.getInstance().level.getOverworldClockTime()
                : SaveDataManager.readDayTime(worldDir, levelRoot);
        timeBox.setValue(String.valueOf(curTime));
        this.addRenderableWidget(timeBox);

        this.addRenderableWidget(Button.builder(Component.literal("Weather: " + (editWeather == 0 ? "Clear" : (editWeather == 1 ? "Rain" : "Thunder"))), b -> {
            editWeather = (editWeather + 1) % 3;
            b.setMessage(Component.literal("Weather: " + (editWeather == 0 ? "Clear" : (editWeather == 1 ? "Rain" : "Thunder"))));
        }).bounds(col2, y, 130, 18).build());

        this.addRenderableWidget(Button.builder(Component.literal("Copy Seed (" + seedValue + ")"), b -> {
            Minecraft.getInstance().keyboardHandler.setClipboard(String.valueOf(seedValue));
            statusMsg = "Copied seed to clipboard!";
        }).bounds(col2 + 136, y, Math.min(180, this.width - col2 - 148), 18).build());

        y += 34;
        this.addRenderableWidget(Button.builder(Component.literal("keepInventory: " + (ruleKeepInv ? "ON" : "OFF")), b -> {
            ruleKeepInv = !ruleKeepInv;
            b.setMessage(Component.literal("keepInventory: " + (ruleKeepInv ? "ON" : "OFF")));
        }).bounds(col1, y, 138, 18).build());
        this.addRenderableWidget(Button.builder(Component.literal("Daylight: " + (ruleDaylight ? "ON" : "OFF")), b -> {
            ruleDaylight = !ruleDaylight;
            b.setMessage(Component.literal("Daylight: " + (ruleDaylight ? "ON" : "OFF")));
        }).bounds(col1 + 144, y, 108, 18).build());
        this.addRenderableWidget(Button.builder(Component.literal("WeatherCycle: " + (ruleWeather ? "ON" : "OFF")), b -> {
            ruleWeather = !ruleWeather;
            b.setMessage(Component.literal("WeatherCycle: " + (ruleWeather ? "ON" : "OFF")));
        }).bounds(col2, y, 126, 18).build());

        y += 24;
        this.addRenderableWidget(Button.builder(Component.literal("MobSpawn: " + (ruleMobSpawn ? "ON" : "OFF")), b -> {
            ruleMobSpawn = !ruleMobSpawn;
            b.setMessage(Component.literal("MobSpawn: " + (ruleMobSpawn ? "ON" : "OFF")));
        }).bounds(col1, y, 120, 18).build());
        this.addRenderableWidget(Button.builder(Component.literal("MobGrief: " + (ruleMobGrief ? "ON" : "OFF")), b -> {
            ruleMobGrief = !ruleMobGrief;
            b.setMessage(Component.literal("MobGrief: " + (ruleMobGrief ? "ON" : "OFF")));
        }).bounds(col1 + 126, y, 120, 18).build());

        this.addRenderableWidget(Button.builder(Component.literal("Apply & Save World"), b -> applyWorldSettings())
                .bounds(col1, y + 28, 160, 20).build());
    }

    private void initPlayerTab() {
        int col1 = 24;
        int col2 = Math.max(col1 + 210, this.width / 2 + 10);
        int y = 52;

        if (!inGame && !playerFiles.isEmpty()) {
            String curLabel = playerFileIdx >= 0
                    ? playerFiles.get(playerFileIdx).getFileName().toString()
                    : "level.dat (Data.Player)";
            this.addRenderableWidget(Button.builder(Component.literal("Player: " + curLabel), b -> {
                playerFileIdx = (playerFileIdx + 1 >= playerFiles.size()) ? 0 : playerFileIdx + 1;
                loadSelectedPlayerData();
                rebuildWidgets();
            }).bounds(col1, y, Math.min(280, this.width - 48), 18).build());
            y += 26;
        }

        int pW = 62;
        pXBox = new EditBox(this.font, col1, y + 10, pW, 18, Component.literal("X"));
        pYBox = new EditBox(this.font, col1 + pW + 6, y + 10, pW, 18, Component.literal("Y"));
        pZBox = new EditBox(this.font, col1 + (pW + 6) * 2, y + 10, pW, 18, Component.literal("Z"));
        pXBox.setValue(String.format(Locale.ROOT, "%.1f", pPosX));
        pYBox.setValue(String.format(Locale.ROOT, "%.1f", pPosY));
        pZBox.setValue(String.format(Locale.ROOT, "%.1f", pPosZ));
        this.addRenderableWidget(pXBox);
        this.addRenderableWidget(pYBox);
        this.addRenderableWidget(pZBox);

        this.addRenderableWidget(Button.builder(Component.literal("Dim: " + (pDimIdx == 0 ? "Overworld" : (pDimIdx == 1 ? "Nether" : "End"))), b -> {
            pDimIdx = (pDimIdx + 1) % 3;
            b.setMessage(Component.literal("Dim: " + (pDimIdx == 0 ? "Overworld" : (pDimIdx == 1 ? "Nether" : "End"))));
        }).bounds(col2, y + 10, 118, 18).build());

        this.addRenderableWidget(Button.builder(Component.literal("Move to Spawn"), b -> {
            pPosX = spawnX + 0.5; pPosY = spawnY; pPosZ = spawnZ + 0.5; pDimIdx = 0;
            pXBox.setValue(String.format(Locale.ROOT, "%.1f", pPosX));
            pYBox.setValue(String.format(Locale.ROOT, "%.1f", pPosY));
            pZBox.setValue(String.format(Locale.ROOT, "%.1f", pPosZ));
            statusMsg = "Position set to world spawn.";
        }).bounds(col2 + 124, y + 10, 110, 18).build());

        y += 38;
        pHealthBox = new EditBox(this.font, col1, y + 10, 56, 18, Component.literal("Health"));
        pFoodBox = new EditBox(this.font, col1 + 62, y + 10, 50, 18, Component.literal("Food"));
        pSatBox = new EditBox(this.font, col1 + 118, y + 10, 50, 18, Component.literal("Sat"));
        pXpBox = new EditBox(this.font, col1 + 174, y + 10, 54, 18, Component.literal("XP Lvl"));
        pHealthBox.setValue(String.format(Locale.ROOT, "%.1f", pHealth));
        pFoodBox.setValue(String.valueOf(pFood));
        pSatBox.setValue(String.format(Locale.ROOT, "%.1f", pSat));
        pXpBox.setValue(String.valueOf(pXpLevel));
        this.addRenderableWidget(pHealthBox);
        this.addRenderableWidget(pFoodBox);
        this.addRenderableWidget(pSatBox);
        this.addRenderableWidget(pXpBox);

        pAirBox = new EditBox(this.font, col2, y + 10, 56, 18, Component.literal("Air"));
        pFireBox = new EditBox(this.font, col2 + 62, y + 10, 56, 18, Component.literal("Fire"));
        pAirBox.setValue(String.valueOf(pAir));
        pFireBox.setValue(String.valueOf(pFire));
        this.addRenderableWidget(pAirBox);
        this.addRenderableWidget(pFireBox);

        this.addRenderableWidget(Button.builder(Component.literal("Mode: " + GameType.byId(pGameMode).getShortDisplayName().getString()), b -> {
            pGameMode = (pGameMode + 1) % 4;
            b.setMessage(Component.literal("Mode: " + GameType.byId(pGameMode).getShortDisplayName().getString()));
        }).bounds(col2 + 124, y + 10, 110, 18).build());

        y += 38;
        this.addRenderableWidget(Button.builder(Component.literal("MayFly: " + (pMayfly ? "ON" : "OFF")), b -> {
            pMayfly = !pMayfly; b.setMessage(Component.literal("MayFly: " + (pMayfly ? "ON" : "OFF")));
        }).bounds(col1, y, 88, 18).build());
        this.addRenderableWidget(Button.builder(Component.literal("Flying: " + (pFlying ? "ON" : "OFF")), b -> {
            pFlying = !pFlying; b.setMessage(Component.literal("Flying: " + (pFlying ? "ON" : "OFF")));
        }).bounds(col1 + 94, y, 88, 18).build());
        this.addRenderableWidget(Button.builder(Component.literal("Invuln: " + (pInvuln ? "ON" : "OFF")), b -> {
            pInvuln = !pInvuln; b.setMessage(Component.literal("Invuln: " + (pInvuln ? "ON" : "OFF")));
        }).bounds(col2, y, 88, 18).build());
        this.addRenderableWidget(Button.builder(Component.literal("Instabuild: " + (pInstabuild ? "ON" : "OFF")), b -> {
            pInstabuild = !pInstabuild; b.setMessage(Component.literal("Instabuild: " + (pInstabuild ? "ON" : "OFF")));
        }).bounds(col2 + 94, y, 102, 18).build());

        y += 28;
        pWalkBox = new EditBox(this.font, col1 + 78, y, 64, 18, Component.literal("WalkSpd"));
        pFlyBox = new EditBox(this.font, col2 + 78, y, 64, 18, Component.literal("FlySpd"));
        pWalkBox.setValue(String.format(Locale.ROOT, "%.3f", pWalkSpeed));
        pFlyBox.setValue(String.format(Locale.ROOT, "%.3f", pFlySpeed));
        this.addRenderableWidget(pWalkBox);
        this.addRenderableWidget(pFlyBox);

        this.addRenderableWidget(Button.builder(Component.literal("Save Player"), b -> applyPlayerSettings())
                .bounds(col1, y + 28, 140, 20).build());
    }

    private void initInventoryTab() {
        int rightX = invRightX();
        int panelW = invPanelWidth();
        int y = invGridY() + 14;

        itemIdBox = new EditBox(this.font, rightX, y, panelW, 18, Component.literal("Item ID"));
        int cntW = Math.max(40, panelW / 4);
        itemCountBox = new EditBox(this.font, rightX, y + 22, cntW, 18, Component.literal("Count"));
        damageBox = new EditBox(this.font, rightX + cntW + 4, y + 22, cntW, 18, Component.literal("Damage"));
        customNameBox = new EditBox(this.font, rightX, y + 44, panelW, 18, Component.literal("Custom Name"));
        customNameBox.setHint(Component.literal("Custom Name..."));

        int halfW = (panelW - 4) / 2;
        enchIdBox = new EditBox(this.font, rightX, y + 66, halfW + 18, 18, Component.literal("Enchant ID"));
        enchIdBox.setHint(Component.literal("minecraft:sharpness"));
        enchLvlBox = new EditBox(this.font, rightX + halfW + 22, y + 66, panelW - halfW - 22, 18, Component.literal("Lvl"));
        enchLvlBox.setValue("1");

        snbtBox = new EditBox(this.font, rightX, y + 88, panelW, 18, Component.literal("SNBT"));
        snbtBox.setMaxLength(32767);
        snbtBox.setHint(Component.literal("Raw Item NBT / Components SNBT..."));

        this.addRenderableWidget(itemIdBox);
        this.addRenderableWidget(itemCountBox);
        this.addRenderableWidget(damageBox);
        this.addRenderableWidget(customNameBox);
        this.addRenderableWidget(enchIdBox);
        this.addRenderableWidget(enchLvlBox);
        this.addRenderableWidget(snbtBox);
        syncSlotBoxes();

        this.addRenderableWidget(Button.builder(Component.literal("Set Slot"), b -> {
            String rawId = itemIdBox.getValue().trim();
            Identifier id = Identifier.tryParse(rawId);
            if (id == null || (!rawId.equals("minecraft:air") && !rawId.equals("air") && !BuiltInRegistries.ITEM.containsKey(id))) {
                statusMsg = "Unknown item ID: " + rawId;
                return;
            }
            Item item = BuiltInRegistries.ITEM.getValue(id);
            int cnt = 1;
            try { cnt = Math.clamp(Integer.parseInt(itemCountBox.getValue().trim()), 1, 99); } catch (NumberFormatException ignored) {}
            ItemStack prev = slots[selectedSlot];
            slots[selectedSlot] = item == Items.AIR ? ItemStack.EMPTY : new ItemStack(item, cnt);
            if (item == Items.AIR || prev == null || prev.getItem() != item) {
                slotTags[selectedSlot] = null;
            }
            if (!slots[selectedSlot].isEmpty()) {
                try {
                    int dmg = Math.max(0, Integer.parseInt(damageBox.getValue().trim()));
                    if (slots[selectedSlot].isDamageableItem()) slots[selectedSlot].setDamageValue(dmg);
                } catch (NumberFormatException ignored) {}
                String cname = customNameBox.getValue().trim();
                if (!cname.isEmpty()) {
                    slots[selectedSlot].set(net.minecraft.core.component.DataComponents.CUSTOM_NAME, Component.literal(cname));
                    ensureCompTag(selectedSlot).putString("minecraft:custom_name", cname);
                }
            }
            syncSlotBoxes();
            statusMsg = "Updated slot #" + selectedSlot;
        }).bounds(rightX + cntW * 2 + 8, y + 22, Math.max(46, panelW - cntW * 2 - 8), 18).build());

        int bY = y + 110;
        this.addRenderableWidget(Button.builder(Component.literal("Clear"), b -> {
            slots[selectedSlot] = ItemStack.EMPTY;
            slotTags[selectedSlot] = null;
            syncSlotBoxes();
        }).bounds(rightX, bY, halfW, 18).build());

        this.addRenderableWidget(Button.builder(Component.literal("Repair"), b -> {
            if (!slots[selectedSlot].isEmpty() && slots[selectedSlot].isDamageableItem()) {
                slots[selectedSlot].setDamageValue(0);
                if (slotTags[selectedSlot] != null && slotTags[selectedSlot].contains("components")) {
                    CompoundTag comps = slotTags[selectedSlot].getCompoundOrEmpty("components");
                    comps.remove("minecraft:damage");
                    slotTags[selectedSlot].put("components", comps);
                }
                syncSlotBoxes();
                statusMsg = "Repaired item!";
            }
        }).bounds(rightX + halfW + 4, bY, panelW - halfW - 4, 18).build());

        this.addRenderableWidget(Button.builder(Component.literal("+ Enchant"), b -> addEnchantToSelected())
                .bounds(rightX, bY + 22, halfW, 18).build());

        this.addRenderableWidget(Button.builder(Component.literal("Apply SNBT"), b -> applySnbtToSelected())
                .bounds(rightX + halfW + 4, bY + 22, panelW - halfW - 4, 18).build());

        this.addRenderableWidget(Button.builder(Component.literal("Save Inventory"), b -> saveInventory())
                .bounds(rightX, bY + 46, panelW, 20).build());
    }

    private CompoundTag ensureCompTag(int idx) {
        if (slotTags[idx] == null) slotTags[idx] = new CompoundTag();
        CompoundTag comps = slotTags[idx].getCompoundOrEmpty("components");
        slotTags[idx].put("components", comps);
        return comps;
    }

    private void addEnchantToSelected() {
        if (slots[selectedSlot].isEmpty()) { statusMsg = "Select a non-empty slot."; return; }
        String eRaw = enchIdBox.getValue().trim();
        if (!eRaw.contains(":")) eRaw = "minecraft:" + eRaw;
        int lvl = 1;
        try { lvl = Math.clamp(Integer.parseInt(enchLvlBox.getValue().trim()), 1, 255); } catch (NumberFormatException ignored) {}
        CompoundTag comps = ensureCompTag(selectedSlot);
        CompoundTag enchs = comps.getCompoundOrEmpty("minecraft:enchantments");
        enchs.putInt(eRaw, lvl);
        comps.put("minecraft:enchantments", enchs);
        syncSlotBoxes();
        statusMsg = "Added " + eRaw + " " + lvl;
    }

    private void applySnbtToSelected() {
        String txt = snbtBox.getValue().trim();
        if (txt.isEmpty()) return;
        try {
            CompoundTag parsed = TagParser.parseCompoundFully(txt);
            if (inGame && Minecraft.getInstance().level != null) {
                var ops = Minecraft.getInstance().level.registryAccess().createSerializationContext(NbtOps.INSTANCE);
                var res = ItemStack.CODEC.parse(ops, parsed);
                if (res.result().isPresent()) {
                    slots[selectedSlot] = res.result().get();
                    slotTags[selectedSlot] = parsed;
                    syncSlotBoxes();
                    statusMsg = "Applied SNBT!";
                } else {
                    statusMsg = "SNBT parse error: invalid ItemStack";
                }
            } else {
                loadEquipTag(parsed, selectedSlot);
                syncSlotBoxes();
                statusMsg = "Applied offline SNBT!";
            }
        } catch (Exception e) {
            statusMsg = "SNBT error: " + e.getMessage();
        }
    }

    private void syncSlotBoxes() {
        if (itemIdBox == null || itemCountBox == null) return;
        ItemStack st = slots[selectedSlot];
        if (st == null || st.isEmpty()) {
            itemIdBox.setValue("minecraft:air");
            itemCountBox.setValue("1");
            if (damageBox != null) damageBox.setValue("0");
            if (customNameBox != null) customNameBox.setValue("");
            if (snbtBox != null) snbtBox.setValue("{}");
        } else {
            itemIdBox.setValue(BuiltInRegistries.ITEM.getKey(st.getItem()).toString());
            itemCountBox.setValue(String.valueOf(st.getCount()));
            if (damageBox != null) damageBox.setValue(String.valueOf(st.getDamageValue()));
            if (customNameBox != null) {
                Component cn = st.get(net.minecraft.core.component.DataComponents.CUSTOM_NAME);
                customNameBox.setValue(cn != null ? cn.getString() : "");
            }
            if (snbtBox != null) {
                if (inGame && Minecraft.getInstance().level != null) {
                    var ops = Minecraft.getInstance().level.registryAccess().createSerializationContext(NbtOps.INSTANCE);
                    Tag encoded = ItemStack.CODEC.encodeStart(ops, st).result().orElse(new CompoundTag());
                    snbtBox.setValue(new SnbtPrinterTagVisitor().visit(encoded));
                } else if (slotTags[selectedSlot] != null) {
                    snbtBox.setValue(new SnbtPrinterTagVisitor().visit(slotTags[selectedSlot]));
                } else {
                    snbtBox.setValue("{}");
                }
            }
        }
    }

    private void initMapTab() {
        int y = this.height - 26;
        if (!inGame) {
            this.addRenderableWidget(Button.builder(Component.literal("Dim: " + (mapDim == 0 ? "Overworld" : (mapDim == -1 ? "Nether" : "End"))), b -> {
                mapDim = mapDim == 0 ? -1 : (mapDim == -1 ? 1 : 0);
                b.setMessage(Component.literal("Dim: " + (mapDim == 0 ? "Overworld" : (mapDim == -1 ? "Nether" : "End"))));
                confirmChunkDelete = false;
                reloadRegionChunks();
            }).bounds(14, y, 108, 20).build());

            this.addRenderableWidget(Button.builder(Component.literal(mapTerrainMode ? "View: Terrain" : "View: Density"), b -> {
                mapTerrainMode = !mapTerrainMode;
                b.setMessage(Component.literal(mapTerrainMode ? "View: Terrain" : "View: Density"));
            }).bounds(126, y, 98, 20).build());

            this.addRenderableWidget(Button.builder(Component.literal("Center"), b -> {
                mapCenterX = (pPosX != 0 || pPosZ != 0) ? pPosX / 16.0 : spawnX / 16.0;
                mapCenterZ = (pPosX != 0 || pPosZ != 0) ? pPosZ / 16.0 : spawnZ / 16.0;
            }).bounds(228, y, 56, 20).build());

            deleteChunkBtn = Button.builder(Component.literal(confirmChunkDelete ? "Confirm Del!" : "Del Chunk"), b -> {
                if (selChunkX == Integer.MIN_VALUE || worldDir == null) return;
                if (!confirmChunkDelete) {
                    confirmChunkDelete = true;
                    b.setMessage(Component.literal("Confirm Del!"));
                    return;
                }
                Path regDir = resolveRegionDir();
                if (regDir != null && SaveDataManager.deleteRegionChunk(regDir, selChunkX, selChunkZ)) {
                    long key = (((long) selChunkX) << 32) | (selChunkZ & 0xFFFFFFFFL);
                    chunkSectors.remove(key);
                    mapTileCache.remove(key);
                    confirmChunkDelete = false;
                    statusMsg = "Deleted chunk (" + selChunkX + ", " + selChunkZ + ")";
                    selChunkX = Integer.MIN_VALUE;
                    b.setMessage(Component.literal("Del Chunk"));
                }
            }).bounds(288, y, 92, 20).build();
            this.addRenderableWidget(deleteChunkBtn);
        } else {
            this.addRenderableWidget(Button.builder(Component.literal("Center on Player"), b -> {
                Minecraft mc = Minecraft.getInstance();
                if (mc.player != null) {
                    mapCenterX = mc.player.getX();
                    mapCenterZ = mc.player.getZ();
                }
            }).bounds(14, y, 130, 20).build());
        }
    }

    private void initMCEditTab() {
        int col1 = 24;
        int y = 52;
        if (!inGame) {
            statusMsg = "MCEdit Region tools require an active singleplayer world (press F7 in-game).";
            return;
        }
        MCEditWorldState st = mcedit();
        this.addRenderableWidget(Button.builder(Component.literal("Set Pos1 (Player)"), b -> {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player != null) {
                st.pos1 = mc.player.blockPosition();
                statusMsg = "Pos1 = " + st.pos1.toShortString();
            }
        }).bounds(col1, y, 130, 18).build());

        this.addRenderableWidget(Button.builder(Component.literal("Set Pos2 (Player)"), b -> {
            Minecraft mc = Minecraft.getInstance();
            if (mc.player != null) {
                st.pos2 = mc.player.blockPosition();
                statusMsg = "Pos2 = " + st.pos2.toShortString();
            }
        }).bounds(col1 + 138, y, 130, 18).build());

        y += 36;
        blockIdBox = new EditBox(this.font, col1, y, 170, 18, Component.literal("Block ID"));
        blockIdBox.setValue("minecraft:stone");
        this.addRenderableWidget(blockIdBox);

        replaceFromBox = new EditBox(this.font, col1 + 178, y, 170, 18, Component.literal("Replace From"));
        replaceFromBox.setValue("minecraft:dirt");
        this.addRenderableWidget(replaceFromBox);

        y += 28;
        this.addRenderableWidget(Button.builder(Component.literal("Fill"), b -> runRegionOp(0)).bounds(col1, y, 68, 18).build());
        this.addRenderableWidget(Button.builder(Component.literal("Walls"), b -> runRegionOp(1)).bounds(col1 + 74, y, 68, 18).build());
        this.addRenderableWidget(Button.builder(Component.literal("Replace"), b -> runRegionOp(2)).bounds(col1 + 148, y, 78, 18).build());
        this.addRenderableWidget(Button.builder(Component.literal("Clear (Air)"), b -> runRegionOp(3)).bounds(col1 + 232, y, 86, 18).build());

        y += 26;
        this.addRenderableWidget(Button.builder(Component.literal("Copy"), b -> runCopy()).bounds(col1, y, 68, 18).build());
        this.addRenderableWidget(Button.builder(Component.literal("Paste @ Player"), b -> runPaste()).bounds(col1 + 74, y, 110, 18).build());
        undoBtn = Button.builder(Component.literal("Undo (" + st.undoStack.size() + ")"), b -> runUndo())
                .bounds(col1 + 190, y, 96, 18).build();
        this.addRenderableWidget(undoBtn);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor gfx, int mouseX, int mouseY, float delta) {
        this.extractBackground(gfx, mouseX, mouseY, delta);
        super.extractRenderState(gfx, mouseX, mouseY, delta);

        String header = (inGame ? "WorldStudio [LIVE]" : "WorldStudio") + " — " + worldTitle
                + (worldDir != null ? " [" + worldDir.getFileName() + "]" : "");
        gfx.centeredText(this.font, header, this.width / 2, 6, 0xFFFFFFFF);

        if (activeTab == 0) {
            int col1 = 24;
            int col2 = Math.max(col1 + 210, this.width / 2 + 10);
            gfx.text(this.font, "World Name:", col1, 44, 0xFFCCCCCC);
            gfx.text(this.font, "Spawn X / Y / Z:", col1, 78, 0xFFCCCCCC);
            gfx.text(this.font, "DayTime (ticks):", col1, 112, 0xFFCCCCCC);
            gfx.text(this.font, "GameRules:", col1, 146, 0xFFCCCCCC);
            gfx.text(this.font, "Settings:", col2, 44, 0xFFCCCCCC);
        } else if (activeTab == 1) {
            int col1 = 24;
            int col2 = Math.max(col1 + 210, this.width / 2 + 10);
            int y = (!inGame && !playerFiles.isEmpty()) ? 78 : 52;
            gfx.text(this.font, "Position X / Y / Z:", col1, y, 0xFFCCCCCC);
            gfx.text(this.font, "Dimension & Quick Move:", col2, y, 0xFFCCCCCC);
            gfx.text(this.font, "Health / Food / Sat / XP:", col1, y + 38, 0xFFCCCCCC);
            gfx.text(this.font, "Air / Fire / GameMode:", col2, y + 38, 0xFFCCCCCC);
            gfx.text(this.font, "Walk Speed:", col1, y + 108, 0xFFCCCCCC);
            gfx.text(this.font, "Fly Speed:", col2, y + 108, 0xFFCCCCCC);
        } else if (activeTab == 2) {
            renderInventoryGrid(gfx, mouseX, mouseY);
        } else if (activeTab == 3) {
            renderMapPanel(gfx, mouseX, mouseY);
        } else if (activeTab == 4 && inGame) {
            MCEditWorldState st = mcedit();
            int col1 = 24;
            gfx.text(this.font, "Pos1: " + (st.pos1 != null ? st.pos1.toShortString() : "unset")
                    + "   Pos2: " + (st.pos2 != null ? st.pos2.toShortString() : "unset"), col1, 41, 0xFFA0E0FF);
            gfx.text(this.font, "Target Block ID:", col1, 76, 0xFFCCCCCC);
            gfx.text(this.font, "Replace From ID:", col1 + 178, 76, 0xFFCCCCCC);
            gfx.text(this.font, "Clipboard: " + st.clipboard.size() + " blocks | Undo stack: " + st.undoStack.size(), col1, 168, 0xFFCCCCCC);
        }

        if (!statusMsg.isEmpty()) {
            gfx.text(this.font, statusMsg, 14, this.height - 40, 0xFF88FF88);
        }
    }

    private int invGridX() { return 18; }
    private int invGridY() { return 48; }
    private int invRightX() { return invGridX() + 9 * 20 + 14; }
    private int invPanelWidth() { return Math.max(120, this.width - invRightX() - 16); }

    private void renderInventoryGrid(GuiGraphicsExtractor gfx, int mouseX, int mouseY) {
        int gx = invGridX();
        int gy = invGridY();
        gfx.text(this.font, "Armor/Off | Main (0-35) | Ender (41-67)", gx, gy - 10, 0xFFCCCCCC);

        ItemStack hoveredStack = ItemStack.EMPTY;
        String[] armHints = {"B", "L", "C", "H", "O"};
        for (int i = 0; i < 5; i++) {
            int idx = 36 + i;
            int sx = gx + i * 20;
            drawSlot(gfx, sx, gy, idx, mouseX, mouseY, armHints[i]);
            if (isHoverSlot(sx, gy, mouseX, mouseY) && !slots[idx].isEmpty()) hoveredStack = slots[idx];
        }
        int mainY = gy + 24;
        for (int i = 0; i < 36; i++) {
            int col = i % 9;
            int row = i / 9;
            int drawRow = (i < 9) ? 3 : (row - 1);
            int sx = gx + col * 20;
            int sy = mainY + drawRow * 20 + (drawRow == 3 ? 4 : 0);
            drawSlot(gfx, sx, sy, i, mouseX, mouseY, null);
            if (isHoverSlot(sx, sy, mouseX, mouseY) && !slots[i].isEmpty()) hoveredStack = slots[i];
        }
        int endY = mainY + 4 * 20 + 12;
        for (int i = 0; i < 27; i++) {
            int col = i % 9;
            int row = i / 9;
            int sx = gx + col * 20;
            int sy = endY + row * 20;
            drawSlot(gfx, sx, sy, 41 + i, mouseX, mouseY, null);
            if (isHoverSlot(sx, sy, mouseX, mouseY) && !slots[41 + i].isEmpty()) hoveredStack = slots[41 + i];
        }

        int rx = invRightX();
        gfx.text(this.font, "Slot #" + selectedSlot + " (Click=Sel, Drag=Swap)", rx, gy, 0xFFA0E0FF);
        if (!hoveredStack.isEmpty()) {
            gfx.setTooltipForNextFrame(this.font, hoveredStack, mouseX, mouseY);
        }
    }

    private static boolean isHoverSlot(int sx, int sy, int mx, int my) {
        return mx >= sx && mx < sx + 18 && my >= sy && my < sy + 18;
    }

    private void drawSlot(GuiGraphicsExtractor gfx, int x, int y, int idx, int mx, int my, String hint) {
        boolean sel = (idx == selectedSlot);
        boolean hov = isHoverSlot(x, y, mx, my);
        // Minecraft recessed 3D bevel slot
        gfx.fill(x, y, x + 18, y + 18, 0xFF8B8B8B);
        gfx.fill(x, y, x + 18, y + 1, sel ? 0xFF66FF66 : 0xFF373737);
        gfx.fill(x, y, x + 1, y + 18, sel ? 0xFF66FF66 : 0xFF373737);
        gfx.fill(x, y + 17, x + 18, y + 18, sel ? 0xFF66FF66 : 0xFFFFFFFF);
        gfx.fill(x + 17, y, x + 18, y + 18, sel ? 0xFF66FF66 : 0xFFFFFFFF);
        if (hov) gfx.fill(x + 1, y + 1, x + 17, y + 17, 0x55FFFFFF);

        ItemStack st = slots[idx];
        if (st != null && !st.isEmpty()) {
            gfx.item(st, x + 1, y + 1);
            gfx.itemDecorations(this.font, st, x + 1, y + 1);
        } else if (hint != null) {
            gfx.centeredText(this.font, hint, x + 9, y + 5, 0x55FFFFFF);
        }
    }

    private void requestOfflineChunkTile(long key, int cx, int cz) {
        if (mapTileCache.containsKey(key) || !pendingTiles.add(key)) return;
        Path regDir = resolveRegionDir();
        CompletableFuture.runAsync(() -> {
            int[][] surf = SaveDataManager.decodeMcaChunkSurface(regDir, cx, cz);
            Minecraft.getInstance().execute(() -> {
                pendingTiles.remove(key);
                if (surf == null) return;
                int[] cols = surf[0];
                int[] hs = surf[1];
                NativeImage img = new NativeImage(16, 16, true);
                for (int lz = 0; lz < 16; lz++) {
                    for (int lx = 0; lx < 16; lx++) {
                        int idx = (lz << 4) | lx;
                        int rgb = cols[idx];
                        if (hs[idx] == Integer.MIN_VALUE) {
                            img.setPixelABGR(lx, lz, 0xFF101218);
                            continue;
                        }
                        int nY = lz > 0 ? hs[idx - 16] : hs[idx];
                        int shade = (nY != Integer.MIN_VALUE && hs[idx] < nY) ? -22 : ((nY != Integer.MIN_VALUE && hs[idx] > nY) ? 18 : 0);
                        int r = Math.clamp(((rgb >> 16) & 0xFF) + shade, 0, 255);
                        int g = Math.clamp(((rgb >> 8) & 0xFF) + shade, 0, 255);
                        int b = Math.clamp((rgb & 0xFF) + shade, 0, 255);
                        img.setPixelABGR(lx, lz, 0xFF000000 | (b << 16) | (g << 8) | r);
                    }
                }
                Identifier tid = Identifier.fromNamespaceAndPath(WorldStudioClient.MOD_ID, "map_tile_" + cx + "_" + cz + "_" + System.nanoTime());
                Minecraft.getInstance().getTextureManager().register(tid, new DynamicTexture(() -> "worldstudio_tile", img));
                mapTileCache.put(key, tid);
            });
        });
    }

    private void renderMapPanel(GuiGraphicsExtractor gfx, int mouseX, int mouseY) {
        int mx = 14, my = 44, mw = this.width - 28, mh = this.height - 96;
        gfx.fill(mx, my, mx + mw, my + mh, 0xFF0C1018);
        gfx.enableScissor(mx, my, mx + mw, my + mh);

        int halfW = mw / 2;
        int halfH = mh / 2;

        if (!inGame) {
            double pxPerChunk = Math.max(3.0, mapZoom * 3.0);
            int cMinX = (int) Math.floor(mapCenterX - halfW / pxPerChunk) - 1;
            int cMaxX = (int) Math.ceil(mapCenterX + halfW / pxPerChunk) + 1;
            int cMinZ = (int) Math.floor(mapCenterZ - halfH / pxPerChunk) - 1;
            int cMaxZ = (int) Math.ceil(mapCenterZ + halfH / pxPerChunk) + 1;

            if (!mapTerrainMode && densityTexId != null) {
                int dx0 = (int) Math.round(mx + halfW + (densityMinX - mapCenterX) * pxPerChunk);
                int dz0 = (int) Math.round(my + halfH + (densityMinZ - mapCenterZ) * pxPerChunk);
                int dw = Math.max(1, (int) Math.round(densityW * pxPerChunk));
                int dh = Math.max(1, (int) Math.round(densityH * pxPerChunk));
                gfx.blit(RenderPipelines.GUI_TEXTURED, densityTexId, dx0, dz0, 0, 0, dw, dh, dw, dh);
            } else {
                for (int cz = cMinZ; cz <= cMaxZ; cz++) {
                    for (int cx = cMinX; cx <= cMaxX; cx++) {
                        long key = (((long) cx) << 32) | (cz & 0xFFFFFFFFL);
                        if (!chunkSectors.containsKey(key)) continue;
                        int sx = (int) Math.round(mx + halfW + (cx - mapCenterX) * pxPerChunk);
                        int sy = (int) Math.round(my + halfH + (cz - mapCenterZ) * pxPerChunk);
                        int sw = Math.max(1, (int) Math.ceil(pxPerChunk));
                        Identifier tid = mapTileCache.get(key);
                        if (tid != null) {
                            gfx.blit(RenderPipelines.GUI_TEXTURED, tid, sx, sy, 0, 0, sw, sw, sw, sw);
                        } else {
                            gfx.fill(sx, sy, sx + sw, sy + sw, 0xFF1F3828);
                            if (pxPerChunk >= 6.0) requestOfflineChunkTile(key, cx, cz);
                        }
                    }
                }
            }

            if (selChunkX != Integer.MIN_VALUE) {
                int sx = (int) Math.round(mx + halfW + (selChunkX - mapCenterX) * pxPerChunk);
                int sy = (int) Math.round(my + halfH + (selChunkZ - mapCenterZ) * pxPerChunk);
                int sw = Math.max(2, (int) Math.ceil(pxPerChunk));
                gfx.fill(sx, sy, sx + sw, sy + 1, 0xFFFFFFFF);
                gfx.fill(sx, sy + sw - 1, sx + sw, sy + sw, 0xFFFFFFFF);
                gfx.fill(sx, sy, sx + 1, sy + sw, 0xFFFFFFFF);
                gfx.fill(sx + sw - 1, sy, sx + sw, sy + sw, 0xFFFFFFFF);
            }

            // Spawn & Player markers
            int spx = (int) Math.round(mx + halfW + (spawnX / 16.0 - mapCenterX) * pxPerChunk);
            int spz = (int) Math.round(my + halfH + (spawnZ / 16.0 - mapCenterZ) * pxPerChunk);
            gfx.fill(spx - 2, spz - 2, spx + 3, spz + 3, 0xFFFFCC00);
            int ppx = (int) Math.round(mx + halfW + (pPosX / 16.0 - mapCenterX) * pxPerChunk);
            int ppz = (int) Math.round(my + halfH + (pPosZ / 16.0 - mapCenterZ) * pxPerChunk);
            gfx.fill(ppx - 2, ppz - 2, ppx + 3, ppz + 3, 0xFF55FF55);
        } else {
            Minecraft mc = Minecraft.getInstance();
            if (mc.level != null && mc.player != null) {
                int step = Math.max(1, (int) Math.round(mapZoom));
                int blocksX = mw / step;
                int blocksZ = mh / step;
                double startX = mapCenterX - blocksX / 2.0;
                double startZ = mapCenterZ - blocksZ / 2.0;
                int cMinX = Math.floorDiv((int) Math.floor(startX), 16);
                int cMaxX = Math.floorDiv((int) Math.ceil(startX + blocksX), 16);
                int cMinZ = Math.floorDiv((int) Math.floor(startZ), 16);
                int cMaxZ = Math.floorDiv((int) Math.ceil(startZ + blocksZ), 16);
                for (int cz = cMinZ; cz <= cMaxZ; cz++) {
                    for (int cx = cMinX; cx <= cMaxX; cx++) {
                        long key = (((long) cx) << 32) | (cz & 0xFFFFFFFFL);
                        Identifier tid = mapTileCache.get(key);
                        if (tid == null) {
                            LevelChunk ch = mc.level.getChunkSource().getChunkNow(cx, cz);
                            if (ch != null) {
                                NativeImage img = new NativeImage(16, 16, true);
                                for (int lz = 0; lz < 16; lz++) {
                                    for (int lx = 0; lx < 16; lx++) {
                                        int wx = (cx << 4) + lx;
                                        int wz = (cz << 4) + lz;
                                        int topY = ch.getHeight(Heightmap.Types.WORLD_SURFACE, lx, lz);
                                        liveSamplePos.set(wx, topY, wz);
                                        BlockState bs = ch.getBlockState(liveSamplePos);
                                        if (bs.isAir() && topY > mc.level.getMinY()) {
                                            liveSamplePos.set(wx, topY - 1, wz);
                                            bs = ch.getBlockState(liveSamplePos);
                                        }
                                        int col = bs.getBlock().defaultMapColor().col;
                                        if (col == 0) col = 0x334455;
                                        int abgr = 0xFF000000 | ((col & 0xFF) << 16) | (col & 0xFF00) | ((col >> 16) & 0xFF);
                                        img.setPixelABGR(lx, lz, abgr);
                                    }
                                }
                                tid = Identifier.fromNamespaceAndPath(WorldStudioClient.MOD_ID, "live_tile_" + cx + "_" + cz + "_" + System.nanoTime());
                                mc.getTextureManager().register(tid, new DynamicTexture(() -> "worldstudio_live", img));
                                mapTileCache.put(key, tid);
                            }
                        }
                        if (tid != null) {
                            int sx = (int) Math.round(mx + ((cx << 4) - startX) * step);
                            int sy = (int) Math.round(my + ((cz << 4) - startZ) * step);
                            gfx.blit(RenderPipelines.GUI_TEXTURED, tid, sx, sy, 0, 0, 16 * step, 16 * step, 16 * step, 16 * step);
                        }
                    }
                }
                int px = (int) Math.round(mx + (mc.player.getX() - startX) * step);
                int pz = (int) Math.round(my + (mc.player.getZ() - startZ) * step);
                gfx.fill(px - 3, pz - 3, px + 4, pz + 4, 0xFFFF3333);
            }
        }
        gfx.disableScissor();

        String info = inGame
                ? String.format("Live Terrain | Center: %.0f, %.0f | Drag to pan, Scroll=zoom, Click=teleport", mapCenterX, mapCenterZ)
                : String.format("Chunks: %d | Drag to pan, Scroll=zoom, Click=select chunk", chunkSectors.size());
        gfx.text(this.font, info, mx + 2, my + mh + 4, 0xFFCCCCCC);

        if (mouseX >= mx && mouseX < mx + mw && mouseY >= my && mouseY < my + mh) {
            if (!inGame) {
                double pxPerChunk = Math.max(3.0, mapZoom * 3.0);
                int hcx = (int) Math.floor(mapCenterX + (mouseX - (mx + halfW)) / pxPerChunk);
                int hcz = (int) Math.floor(mapCenterZ + (mouseY - (my + halfH)) / pxPerChunk);
                int hrx = Math.floorDiv(hcx, 32);
                int hrz = Math.floorDiv(hcz, 32);
                gfx.setTooltipForNextFrame(this.font, Component.literal(
                        String.format("Chunk (%d, %d) | Block (%d, %d) | r.%d.%d.mca", hcx, hcz, hcx << 4, hcz << 4, hrx, hrz)), mouseX, mouseY);
            } else {
                int step = Math.max(1, (int) Math.round(mapZoom));
                double startX = mapCenterX - (mw / (double) step) / 2.0;
                double startZ = mapCenterZ - (mh / (double) step) / 2.0;
                int wx = (int) Math.floor(startX + (mouseX - mx) / (double) step);
                int wz = (int) Math.floor(startZ + (mouseY - my) / (double) step);
                gfx.setTooltipForNextFrame(this.font, Component.literal("Block (" + wx + ", " + wz + ")"), mouseX, mouseY);
            }
        }
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (activeTab == 2 && event.button() == 0) {
            int clickedSlot = findSlotAt(event);
            if (clickedSlot >= 0) {
                dragFromSlot = clickedSlot;
                selectedSlot = clickedSlot;
                syncSlotBoxes();
                return true;
            }
        } else if (activeTab == 3 && event.button() == 0) {
            int mx = 14, my = 44, mw = this.width - 28, mh = this.height - 96;
            if (event.x() >= mx && event.x() < mx + mw && event.y() >= my && event.y() < my + mh) {
                mapDragging = true;
                mapPressX = event.x();
                mapPressY = event.y();
                mapDragDist = 0;
                return true;
            }
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        if (activeTab == 3 && mapDragging) {
            mapDragDist += Math.hypot(dx, dy);
            double scale = inGame ? Math.max(1.0, Math.round(mapZoom)) : Math.max(3.0, mapZoom * 3.0);
            mapCenterX -= dx / scale;
            mapCenterZ -= dy / scale;
            return true;
        }
        return super.mouseDragged(event, dx, dy);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (activeTab == 2 && dragFromSlot >= 0 && event.button() == 0) {
            int dropSlot = findSlotAt(event);
            if (dropSlot >= 0 && dropSlot != dragFromSlot) {
                ItemStack tmp = slots[dragFromSlot];
                slots[dragFromSlot] = slots[dropSlot];
                slots[dropSlot] = tmp;
                CompoundTag tmpTag = slotTags[dragFromSlot];
                slotTags[dragFromSlot] = slotTags[dropSlot];
                slotTags[dropSlot] = tmpTag;
                selectedSlot = dropSlot;
                syncSlotBoxes();
                statusMsg = "Swapped slots #" + dragFromSlot + " <-> #" + dropSlot;
            }
            dragFromSlot = -1;
            return true;
        }
        if (activeTab == 3 && mapDragging && event.button() == 0) {
            mapDragging = false;
            if (mapDragDist < 4.0 && Math.hypot(event.x() - mapPressX, event.y() - mapPressY) < 4.0) {
                int mx = 14, my = 44, mw = this.width - 28, mh = this.height - 96;
                if (!inGame) {
                    double pxPerChunk = Math.max(3.0, mapZoom * 3.0);
                    selChunkX = (int) Math.floor(mapCenterX + (event.x() - (mx + mw / 2.0)) / pxPerChunk);
                    selChunkZ = (int) Math.floor(mapCenterZ + (event.y() - (my + mh / 2.0)) / pxPerChunk);
                    confirmChunkDelete = false;
                    if (deleteChunkBtn != null) deleteChunkBtn.setMessage(Component.literal("Del Chunk"));
                    statusMsg = "Selected chunk (" + selChunkX + ", " + selChunkZ + ")";
                } else {
                    Minecraft mc = Minecraft.getInstance();
                    IntegratedServer srv = mc.getSingleplayerServer();
                    if (srv != null && mc.player != null) {
                        int step = Math.max(1, (int) Math.round(mapZoom));
                        double wx = mapCenterX - (mw / (double) step) / 2.0 + (event.x() - mx) / (double) step;
                        double wz = mapCenterZ - (mh / (double) step) / 2.0 + (event.y() - my) / (double) step;
                        UUID uuid = mc.player.getUUID();
                        srv.execute(() -> {
                            ServerPlayer sp = srv.getPlayerList().getPlayer(uuid);
                            if (sp != null) {
                                int ty = sp.level().getHeight(Heightmap.Types.MOTION_BLOCKING, (int) Math.floor(wx), (int) Math.floor(wz));
                                sp.teleportTo(wx, Math.max(ty + 1, sp.level().getMinY() + 1), wz);
                            }
                        });
                        statusMsg = String.format("Teleported to (%.0f, %.0f)", wx, wz);
                    }
                }
            }
            return true;
        }
        return super.mouseReleased(event);
    }

    private int findSlotAt(MouseButtonEvent e) {
        int gx = invGridX(), gy = invGridY();
        for (int i = 0; i < 5; i++) {
            if (isHoverSlot(gx + i * 20, gy, (int) e.x(), (int) e.y())) return 36 + i;
        }
        int mainY = gy + 24;
        for (int i = 0; i < 36; i++) {
            int col = i % 9, row = i / 9;
            int drawRow = (i < 9) ? 3 : (row - 1);
            int sy = mainY + drawRow * 20 + (drawRow == 3 ? 4 : 0);
            if (isHoverSlot(gx + col * 20, sy, (int) e.x(), (int) e.y())) return i;
        }
        int endY = mainY + 4 * 20 + 12;
        for (int i = 0; i < 27; i++) {
            if (isHoverSlot(gx + (i % 9) * 20, endY + (i / 9) * 20, (int) e.x(), (int) e.y())) return 41 + i;
        }
        return -1;
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double h, double v) {
        if (activeTab == 3) {
            mapZoom = Math.clamp(mapZoom * (v > 0 ? 1.25 : 0.8), 0.25, 24.0);
            return true;
        }
        return super.mouseScrolled(mx, my, h, v);
    }

    private void applyWorldSettings() {
        editWorldName = worldNameBox.getValue().trim();
        if (editWorldName.isEmpty()) editWorldName = worldTitle;
        if (inGame) {
            IntegratedServer srv = Minecraft.getInstance().getSingleplayerServer();
            if (srv != null && Minecraft.getInstance().player != null) {
                long timeVal = 6000L;
                try { timeVal = Long.parseLong(timeBox.getValue().trim()); } catch (NumberFormatException ignored) {}
                int sx = spawnX, sy = spawnY, sz = spawnZ;
                try {
                    sx = Integer.parseInt(spawnXBox.getValue().trim());
                    sy = Integer.parseInt(spawnYBox.getValue().trim());
                    sz = Integer.parseInt(spawnZBox.getValue().trim());
                } catch (NumberFormatException ignored) {}
                final long fTime = timeVal;
                final BlockPos fSpawn = new BlockPos(sx, sy, sz);
                final UUID uuid = Minecraft.getInstance().player.getUUID();
                srv.execute(() -> {
                    srv.setDifficulty(Difficulty.byId(editDifficulty), true);
                    srv.setDefaultGameType(GameType.byId(editGameType));
                    ServerPlayer sp = srv.getPlayerList().getPlayer(uuid);
                    if (sp != null) sp.setGameMode(GameType.byId(editGameType));
                    ServerLevel ow = srv.overworld();
                    if (ow != null) {
                        ow.setRespawnData(LevelData.RespawnData.of(Level.OVERWORLD, fSpawn, 0f, 0f));
                        var wd2 = ow.getWeatherData();
                        wd2.setClearWeatherTime(editWeather == 0 ? 6000 : 0);
                        wd2.setRainTime(editWeather > 0 ? 6000 : 0);
                        wd2.setThunderTime(editWeather == 2 ? 6000 : 0);
                        wd2.setRaining(editWeather > 0);
                        wd2.setThundering(editWeather == 2);
                        ow.getServer().overworld();
                        // Time update via clock if supported
                        var gr = ow.getGameRules();
                        gr.set(net.minecraft.world.level.gamerules.GameRules.KEEP_INVENTORY, ruleKeepInv, srv);
                        gr.set(net.minecraft.world.level.gamerules.GameRules.ADVANCE_TIME, ruleDaylight, srv);
                        gr.set(net.minecraft.world.level.gamerules.GameRules.ADVANCE_WEATHER, ruleWeather, srv);
                        gr.set(net.minecraft.world.level.gamerules.GameRules.SPAWN_MOBS, ruleMobSpawn, srv);
                        gr.set(net.minecraft.world.level.gamerules.GameRules.MOB_GRIEFING, ruleMobGrief, srv);
                    }
                });
                statusMsg = "Applied live world settings! (Time target: " + fTime + ")";
            }
            return;
        }
        if (levelRoot != null && worldDir != null) {
            CompoundTag data = levelRoot.getCompoundOrEmpty("Data");
            data.putString("LevelName", editWorldName);
            data.putInt("GameType", editGameType);
            data.putByte("allowCommands", (byte) (editCheats ? 1 : 0));
            CompoundTag ds = data.getCompoundOrEmpty("difficulty_settings");
            ds.putString("difficulty", Difficulty.byId(editDifficulty).getSerializedName());
            ds.putByte("hardcore", (byte) (editHardcore ? 1 : 0));
            data.put("difficulty_settings", ds);
            data.putByte("Difficulty", (byte) editDifficulty);
            data.putByte("hardcore", (byte) (editHardcore ? 1 : 0));

            try {
                spawnX = Integer.parseInt(spawnXBox.getValue().trim());
                spawnY = Integer.parseInt(spawnYBox.getValue().trim());
                spawnZ = Integer.parseInt(spawnZBox.getValue().trim());
                CompoundTag spTag = data.getCompoundOrEmpty("spawn");
                spTag.put("pos", new IntArrayTag(new int[]{spawnX, spawnY, spawnZ}));
                spTag.putString("dimension", spTag.getStringOr("dimension", "minecraft:overworld"));
                data.put("spawn", spTag);
                data.putInt("SpawnX", spawnX);
                data.putInt("SpawnY", spawnY);
                data.putInt("SpawnZ", spawnZ);
            } catch (NumberFormatException ignored) {}

            long ticks = 6000L;
            try { ticks = Long.parseLong(timeBox.getValue().trim()); } catch (NumberFormatException ignored) {}
            levelRoot.put("Data", data);
            SaveDataManager.writeDayTime(worldDir, levelRoot, ticks);
            SaveDataManager.writeWeather(worldDir, levelRoot, editWeather);
            writeRuleBool("minecraft:keep_inventory", "keepInventory", ruleKeepInv);
            writeRuleBool("minecraft:advance_time", "doDaylightCycle", ruleDaylight);
            writeRuleBool("minecraft:advance_weather", "doWeatherCycle", ruleWeather);
            writeRuleBool("minecraft:spawn_mobs", "doMobSpawning", ruleMobSpawn);
            writeRuleBool("minecraft:mob_griefing", "mobGriefing", ruleMobGrief);
            SaveDataManager.writeGameRules(worldDir, levelRoot, gameRulesTag);
            if (SaveDataManager.writeLevelDat(worldDir, levelRoot)) {
                statusMsg = "Saved world settings (26.3 + level.dat)!";
            }
        }
    }

    private void applyPlayerSettings() {
        try {
            pPosX = Double.parseDouble(pXBox.getValue().trim());
            pPosY = Double.parseDouble(pYBox.getValue().trim());
            pPosZ = Double.parseDouble(pZBox.getValue().trim());
            pHealth = Float.parseFloat(pHealthBox.getValue().trim());
            pFood = Integer.parseInt(pFoodBox.getValue().trim());
            pSat = Float.parseFloat(pSatBox.getValue().trim());
            pXpLevel = Integer.parseInt(pXpBox.getValue().trim());
            pAir = Short.parseShort(pAirBox.getValue().trim());
            pFire = Short.parseShort(pFireBox.getValue().trim());
            pWalkSpeed = Float.parseFloat(pWalkBox.getValue().trim());
            pFlySpeed = Float.parseFloat(pFlyBox.getValue().trim());
        } catch (NumberFormatException e) {
            statusMsg = "Invalid number in Player fields.";
            return;
        }
        if (inGame) {
            IntegratedServer srv = Minecraft.getInstance().getSingleplayerServer();
            if (srv != null && Minecraft.getInstance().player != null) {
                UUID uuid = Minecraft.getInstance().player.getUUID();
                srv.execute(() -> {
                    ServerPlayer sp = srv.getPlayerList().getPlayer(uuid);
                    if (sp == null) return;
                    ResourceKey<Level> targetDim = pDimIdx == 1 ? Level.NETHER : (pDimIdx == 2 ? Level.END : Level.OVERWORLD);
                    ServerLevel dest = srv.getLevel(targetDim);
                    if (dest != null) {
                        sp.teleportTo(dest, pPosX, pPosY, pPosZ, Set.of(), sp.getYRot(), sp.getXRot(), false);
                    } else {
                        sp.teleportTo(pPosX, pPosY, pPosZ);
                    }
                    sp.setHealth(pHealth);
                    sp.getFoodData().setFoodLevel(pFood);
                    sp.getFoodData().setSaturation(pSat);
                    sp.experienceLevel = pXpLevel;
                    sp.setAirSupply(pAir);
                    sp.setRemainingFireTicks(pFire);
                    sp.setGameMode(GameType.byId(pGameMode));
                    var ab = sp.getAbilities();
                    ab.mayfly = pMayfly; ab.flying = pFlying; ab.invulnerable = pInvuln; ab.instabuild = pInstabuild;
                    ab.setWalkingSpeed(pWalkSpeed); ab.setFlyingSpeed(pFlySpeed);
                    sp.onUpdateAbilities();
                });
                statusMsg = "Applied live player settings!";
            }
            return;
        }
        if (activePlayerRoot != null && worldDir != null) {
            ListTag pos = new ListTag();
            pos.add(DoubleTag.valueOf(pPosX));
            pos.add(DoubleTag.valueOf(pPosY));
            pos.add(DoubleTag.valueOf(pPosZ));
            activePlayerRoot.put("Pos", pos);
            activePlayerRoot.putString("Dimension", pDimIdx == 1 ? "minecraft:the_nether" : (pDimIdx == 2 ? "minecraft:the_end" : "minecraft:overworld"));
            activePlayerRoot.putFloat("Health", pHealth);
            activePlayerRoot.putInt("foodLevel", pFood);
            activePlayerRoot.putFloat("foodSaturationLevel", pSat);
            activePlayerRoot.putInt("XpLevel", pXpLevel);
            activePlayerRoot.putShort("Air", pAir);
            activePlayerRoot.putShort("Fire", pFire);
            activePlayerRoot.putInt("playerGameType", pGameMode);
            CompoundTag ab = activePlayerRoot.getCompoundOrEmpty("abilities");
            ab.putByte("mayfly", (byte) (pMayfly ? 1 : 0));
            ab.putByte("flying", (byte) (pFlying ? 1 : 0));
            ab.putByte("invulnerable", (byte) (pInvuln ? 1 : 0));
            ab.putByte("instabuild", (byte) (pInstabuild ? 1 : 0));
            ab.putFloat("walkSpeed", pWalkSpeed);
            ab.putFloat("flySpeed", pFlySpeed);
            activePlayerRoot.put("abilities", ab);

            if (!playerFromLevelDat && playerFileIdx >= 0 && playerFileIdx < playerFiles.size()) {
                if (SaveDataManager.writeNbtAtomic(playerFiles.get(playerFileIdx), activePlayerRoot)) {
                    statusMsg = "Saved " + playerFiles.get(playerFileIdx).getFileName() + "!";
                }
            } else if (levelRoot != null) {
                CompoundTag data = levelRoot.getCompoundOrEmpty("Data");
                data.put("Player", activePlayerRoot);
                levelRoot.put("Data", data);
                if (SaveDataManager.writeLevelDat(worldDir, levelRoot)) {
                    statusMsg = "Saved Data.Player to level.dat!";
                }
            }
        }
    }

    private void saveInventory() {
        if (inGame) {
            IntegratedServer srv = Minecraft.getInstance().getSingleplayerServer();
            if (srv != null && Minecraft.getInstance().player != null) {
                UUID uuid = Minecraft.getInstance().player.getUUID();
                ItemStack[] snap = new ItemStack[68];
                for (int i = 0; i < 68; i++) snap[i] = slots[i].copy();
                srv.execute(() -> {
                    ServerPlayer sp = srv.getPlayerList().getPlayer(uuid);
                    if (sp == null) return;
                    for (int i = 0; i < 41; i++) sp.getInventory().setItem(i, snap[i]);
                    Container ec = sp.getEnderChestInventory();
                    for (int i = 0; i < 27; i++) ec.setItem(i, snap[41 + i]);
                });
                statusMsg = "Saved live inventory!";
            }
            return;
        }
        if (activePlayerRoot != null && worldDir != null) {
            ListTag invList = new ListTag();
            for (int i = 0; i < 36; i++) addSlotTag(invList, i, slots[i], slotTags[i]);
            if (activePlayerRoot.contains("equipment")) {
                CompoundTag eq = new CompoundTag();
                putEquipTag(eq, "feet", slots[36], slotTags[36]);
                putEquipTag(eq, "legs", slots[37], slotTags[37]);
                putEquipTag(eq, "chest", slots[38], slotTags[38]);
                putEquipTag(eq, "head", slots[39], slotTags[39]);
                putEquipTag(eq, "offhand", slots[40], slotTags[40]);
                activePlayerRoot.put("equipment", eq);
            } else {
                for (int i = 0; i < 4; i++) addSlotTag(invList, 100 + i, slots[36 + i], slotTags[36 + i]);
                addSlotTag(invList, 150, slots[40], slotTags[40]);
            }
            activePlayerRoot.put("Inventory", invList);

            ListTag enderList = new ListTag();
            for (int i = 0; i < 27; i++) addSlotTag(enderList, i, slots[41 + i], slotTags[41 + i]);
            activePlayerRoot.put("EnderItems", enderList);

            if (!playerFromLevelDat && playerFileIdx >= 0 && playerFileIdx < playerFiles.size()) {
                if (SaveDataManager.writeNbtAtomic(playerFiles.get(playerFileIdx), activePlayerRoot)) {
                    statusMsg = "Saved inventory to " + playerFiles.get(playerFileIdx).getFileName() + "!";
                }
            } else if (levelRoot != null) {
                CompoundTag data = levelRoot.getCompoundOrEmpty("Data");
                data.put("Player", activePlayerRoot);
                levelRoot.put("Data", data);
                if (SaveDataManager.writeLevelDat(worldDir, levelRoot)) {
                    statusMsg = "Saved inventory to level.dat!";
                }
            }
        }
    }

    private static void putEquipTag(CompoundTag eq, String key, ItemStack st, CompoundTag origTag) {
        if (st == null || st.isEmpty()) return;
        String itemKey = BuiltInRegistries.ITEM.getKey(st.getItem()).toString();
        CompoundTag ct = (origTag != null && itemKey.equals(origTag.getStringOr("id", "")))
                ? origTag.copy() : new CompoundTag();
        ct.remove("Slot");
        ct.putString("id", itemKey);
        ct.putInt("count", st.getCount());
        eq.put(key, ct);
    }

    private static void addSlotTag(ListTag list, int slotNum, ItemStack st, CompoundTag origTag) {
        if (st == null || st.isEmpty()) return;
        String itemKey = BuiltInRegistries.ITEM.getKey(st.getItem()).toString();
        CompoundTag ct = (origTag != null && itemKey.equals(origTag.getStringOr("id", "")))
                ? origTag.copy() : new CompoundTag();
        ct.putByte("Slot", (byte) slotNum);
        ct.putString("id", itemKey);
        ct.putInt("count", st.getCount());
        list.add(ct);
    }

    private void refreshUndoLabel(MCEditWorldState st) {
        if (undoBtn != null) {
            synchronized (st) {
                undoBtn.setMessage(Component.literal("Undo (" + st.undoStack.size() + ")"));
            }
        }
    }

    private void runRegionOp(int mode) {
        MCEditWorldState st = mcedit();
        if (st.pos1 == null || st.pos2 == null) { statusMsg = "Set Pos1 & Pos2 first!"; return; }
        Minecraft mc = Minecraft.getInstance();
        IntegratedServer srv = mc.getSingleplayerServer();
        if (srv == null || mc.player == null) return;

        String rawTarget = blockIdBox.getValue().trim();
        Identifier targetId = Identifier.tryParse(rawTarget);
        if (mode != 3 && (targetId == null || (!rawTarget.equals("minecraft:air") && !rawTarget.equals("air") && !BuiltInRegistries.BLOCK.containsKey(targetId)))) {
            statusMsg = "Unknown target block: " + rawTarget;
            return;
        }
        Block targetBlock = mode == 3 ? Blocks.AIR : BuiltInRegistries.BLOCK.getValue(targetId);

        String rawFrom = replaceFromBox.getValue().trim();
        Identifier fromId = Identifier.tryParse(rawFrom);
        if (mode == 2 && (fromId == null || (!rawFrom.equals("minecraft:air") && !rawFrom.equals("air") && !BuiltInRegistries.BLOCK.containsKey(fromId)))) {
            statusMsg = "Unknown replace-from block: " + rawFrom;
            return;
        }
        Block fromBlock = fromId != null ? BuiltInRegistries.BLOCK.getValue(fromId) : Blocks.DIRT;

        int minX = Math.min(st.pos1.getX(), st.pos2.getX()), maxX = Math.max(st.pos1.getX(), st.pos2.getX());
        int minY = Math.min(st.pos1.getY(), st.pos2.getY()), maxY = Math.max(st.pos1.getY(), st.pos2.getY());
        int minZ = Math.min(st.pos1.getZ(), st.pos2.getZ()), maxZ = Math.max(st.pos1.getZ(), st.pos2.getZ());
        if ((long) (maxX - minX + 1) * (maxY - minY + 1) * (maxZ - minZ + 1) > 65536) {
            statusMsg = "Selection too large (>65,536 blocks)";
            return;
        }
        ResourceKey<Level> dim = mc.player.level().dimension();
        BlockState placeState = targetBlock.defaultBlockState();
        srv.execute(() -> {
            ServerLevel lvl = srv.getLevel(dim);
            if (lvl == null) return;
            List<ClipboardEntry> undo = new ArrayList<>();
            BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
            for (int x = minX; x <= maxX; x++) {
                for (int y = minY; y <= maxY; y++) {
                    for (int z = minZ; z <= maxZ; z++) {
                        if (mode == 1 && x != minX && x != maxX && z != minZ && z != maxZ) continue;
                        mp.set(x, y, z);
                        BlockState old = lvl.getBlockState(mp);
                        if (mode == 2 && old.getBlock() != fromBlock) continue;
                        BlockEntity be = lvl.getBlockEntity(mp);
                        CompoundTag beNbt = be != null ? be.saveWithFullMetadata(lvl.registryAccess()) : null;
                        undo.add(new ClipboardEntry(x, y, z, old, beNbt));
                        lvl.setBlock(mp, placeState, 3);
                    }
                }
            }
            synchronized (st) {
                if (st.undoStack.size() >= 10) st.undoStack.removeLast();
                st.undoStack.push(undo);
            }
            mc.execute(() -> refreshUndoLabel(st));
        });
        statusMsg = "Applied region operation!";
    }

    private void runCopy() {
        MCEditWorldState st = mcedit();
        if (st.pos1 == null || st.pos2 == null) { statusMsg = "Set Pos1 & Pos2 first!"; return; }
        Minecraft mc = Minecraft.getInstance();
        IntegratedServer srv = mc.getSingleplayerServer();
        if (srv == null || mc.player == null) return;
        int minX = Math.min(st.pos1.getX(), st.pos2.getX()), maxX = Math.max(st.pos1.getX(), st.pos2.getX());
        int minY = Math.min(st.pos1.getY(), st.pos2.getY()), maxY = Math.max(st.pos1.getY(), st.pos2.getY());
        int minZ = Math.min(st.pos1.getZ(), st.pos2.getZ()), maxZ = Math.max(st.pos1.getZ(), st.pos2.getZ());
        if ((long) (maxX - minX + 1) * (maxY - minY + 1) * (maxZ - minZ + 1) > 65536) {
            statusMsg = "Selection too large (>65,536 blocks)";
            return;
        }
        ResourceKey<Level> dim = mc.player.level().dimension();
        srv.execute(() -> {
            ServerLevel lvl = srv.getLevel(dim);
            if (lvl == null) return;
            List<ClipboardEntry> copied = new ArrayList<>();
            BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
            for (int x = minX; x <= maxX; x++) {
                for (int y = minY; y <= maxY; y++) {
                    for (int z = minZ; z <= maxZ; z++) {
                        mp.set(x, y, z);
                        BlockEntity be = lvl.getBlockEntity(mp);
                        CompoundTag beNbt = be != null ? be.saveWithFullMetadata(lvl.registryAccess()) : null;
                        copied.add(new ClipboardEntry(x - minX, y - minY, z - minZ, lvl.getBlockState(mp), beNbt));
                    }
                }
            }
            synchronized (st) {
                st.clipboard.clear();
                st.clipboard.addAll(copied);
            }
        });
        statusMsg = "Copied selection to clipboard!";
    }

    private void runPaste() {
        MCEditWorldState st = mcedit();
        List<ClipboardEntry> snap;
        synchronized (st) {
            if (st.clipboard.isEmpty()) { statusMsg = "Clipboard empty!"; return; }
            snap = new ArrayList<>(st.clipboard);
        }
        Minecraft mc = Minecraft.getInstance();
        IntegratedServer srv = mc.getSingleplayerServer();
        if (srv == null || mc.player == null) return;
        BlockPos origin = mc.player.blockPosition();
        ResourceKey<Level> dim = mc.player.level().dimension();
        srv.execute(() -> {
            ServerLevel lvl = srv.getLevel(dim);
            if (lvl == null) return;
            List<ClipboardEntry> undo = new ArrayList<>(snap.size());
            BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
            for (ClipboardEntry ce : snap) {
                mp.set(origin.getX() + ce.dx(), origin.getY() + ce.dy(), origin.getZ() + ce.dz());
                BlockEntity oldBe = lvl.getBlockEntity(mp);
                CompoundTag oldNbt = oldBe != null ? oldBe.saveWithFullMetadata(lvl.registryAccess()) : null;
                undo.add(new ClipboardEntry(mp.getX(), mp.getY(), mp.getZ(), lvl.getBlockState(mp), oldNbt));
                lvl.setBlock(mp, ce.state(), 3);
                if (ce.blockEntityNbt() != null) {
                    BlockEntity newBe = lvl.getBlockEntity(mp);
                    if (newBe != null) {
                        newBe.loadWithComponents(TagValueInput.create(ProblemReporter.DISCARDING, lvl.registryAccess(), ce.blockEntityNbt()));
                    }
                }
            }
            synchronized (st) {
                if (st.undoStack.size() >= 10) st.undoStack.removeLast();
                st.undoStack.push(undo);
            }
            mc.execute(() -> refreshUndoLabel(st));
        });
        statusMsg = "Pasted " + snap.size() + " blocks!";
    }

    private void runUndo() {
        MCEditWorldState st = mcedit();
        List<ClipboardEntry> undo;
        synchronized (st) {
            if (st.undoStack.isEmpty()) { statusMsg = "Nothing to undo."; return; }
            undo = st.undoStack.pop();
        }
        Minecraft mc = Minecraft.getInstance();
        IntegratedServer srv = mc.getSingleplayerServer();
        if (srv == null || mc.player == null) return;
        ResourceKey<Level> dim = mc.player.level().dimension();
        srv.execute(() -> {
            ServerLevel lvl = srv.getLevel(dim);
            if (lvl == null) return;
            BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
            for (int i = undo.size() - 1; i >= 0; i--) {
                ClipboardEntry ce = undo.get(i);
                mp.set(ce.dx(), ce.dy(), ce.dz());
                lvl.setBlock(mp, ce.state(), 3);
                if (ce.blockEntityNbt() != null) {
                    BlockEntity be = lvl.getBlockEntity(mp);
                    if (be != null) {
                        be.loadWithComponents(TagValueInput.create(ProblemReporter.DISCARDING, lvl.registryAccess(), ce.blockEntityNbt()));
                    }
                }
            }
            mc.execute(() -> refreshUndoLabel(st));
        });
        statusMsg = "Undid " + undo.size() + " block changes.";
    }
}
