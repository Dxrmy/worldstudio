package com.worldstudio.ui;

import com.mojang.blaze3d.platform.NativeImage;
import com.worldstudio.WorldStudioClient;
import com.worldstudio.data.SaveDataManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.client.input.InputWithModifiers;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.level.storage.LevelSummary;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

public class GridSelectWorldScreen extends Screen {
    private static final SimpleDateFormat DATE_FMT = new SimpleDateFormat("yyyy-MM-dd HH:mm");

    private final Screen lastScreen;
    private final List<WorldEntry> allEntries = new ArrayList<>();
    private final List<WorldEntry> filtered = new ArrayList<>();
    private final List<CardButton> cardButtons = new ArrayList<>();
    private final Map<String, Identifier> iconCache = new HashMap<>();

    private EditBox searchBox;
    private Button sortBtn;
    private Button sortDirBtn;
    private Button playBtn;
    private Button inspectBtn;
    private Button backupBtn;
    private Button dupBtn;
    private Button deleteBtn;

    private int sortMode = 0; // 0=Recent, 1=Name, 2=Size
    private boolean sortDescending = true;
    private int selectedIdx = -1;
    private String selectedLevelId = null;
    private int scrollY = 0;
    private boolean draggingScrollbar = false;
    private int dragStartY = 0;
    private int dragStartScroll = 0;
    private long lastClickTime = 0L;
    private int lastClickIdx = -1;
    private boolean confirmDelete = false;
    private volatile boolean busyIo = false;
    private String statusMsg = "";

    private static final class WorldEntry {
        final LevelSummary summary;
        final Path dir;
        volatile long sizeBytes;

        WorldEntry(LevelSummary summary, Path dir) {
            this.summary = summary;
            this.dir = dir;
            this.sizeBytes = -1L;
        }
    }

    public static void drawScrollingText(GuiGraphicsExtractor gfx, Font font, Component text, int x, int y, int maxWidth, int color) {
        int tw = font.width(text);
        if (tw <= maxWidth) {
            gfx.text(font, text, x, y, color);
            return;
        }
        int overflow = tw - maxWidth;
        double seconds = System.currentTimeMillis() / 1000.0;
        double cycle = Math.max(2.0, overflow * 0.045 + 1.4);
        double phase = (seconds % (cycle * 2.0)) / cycle;
        double pingPong = phase <= 1.0 ? phase : (2.0 - phase);
        // Smooth pause at both ends
        double eased = Math.clamp((pingPong - 0.15) / 0.70, 0.0, 1.0);
        eased = eased * eased * (3.0 - 2.0 * eased);
        int offset = (int) Math.round(eased * overflow);
        gfx.enableScissor(x, y - 1, x + maxWidth, y + font.lineHeight + 2);
        gfx.text(font, text, x - offset, y, color);
        gfx.disableScissor();
    }

    private final class CardButton extends AbstractButton {
        private final int index;
        private final WorldEntry entry;

        CardButton(int index, WorldEntry entry, int x, int y, int w, int h) {
            super(x, y, w, h, Component.literal(entry.summary.getLevelName()));
            this.index = index;
            this.entry = entry;
        }

        @Override
        public boolean isMouseOver(double mx, double my) {
            return my >= gridTop() && my < gridBottom() && super.isMouseOver(mx, my);
        }

        @Override
        public void onPress(InputWithModifiers input) {
            if (searchBox != null) searchBox.setFocused(false);
            long now = System.currentTimeMillis();
            boolean isDbl = (index == lastClickIdx && now - lastClickTime < 350L);
            selectedIdx = index;
            selectedLevelId = entry.summary.getLevelId();
            confirmDelete = false;
            lastClickIdx = index;
            lastClickTime = now;
            updateButtons();
            if (isDbl) {
                playSelected();
            }
        }

        @Override
        protected void extractContents(GuiGraphicsExtractor gfx, int mouseX, int mouseY, float delta) {
            int x = this.getX();
            int y = this.getY();
            int cw = this.getWidth();
            int ch = this.getHeight();
            int top = gridTop();
            int bottom = gridBottom();
            if (y + ch < top || y > bottom) return;

            boolean selected = (index == selectedIdx);
            boolean hovered = this.isHovered() && mouseY >= top && mouseY < bottom;

            int bg = selected ? 0xFF1F3321 : (hovered ? 0xFF282828 : 0xFF161616);
            int topLeft = selected ? 0xFF70FF70 : (hovered ? 0xFFA0A0A0 : 0xFF4A4A4A);
            int botRight = selected ? 0xFF2A7A2A : (hovered ? 0xFF555555 : 0xFF222222);

            gfx.enableScissor(0, top, GridSelectWorldScreen.this.width, bottom);
            // Minecraft beveled card frame
            gfx.fill(x, y, x + cw, y + ch, bg);
            gfx.fill(x, y, x + cw, y + 1, topLeft);
            gfx.fill(x, y, x + 1, y + ch, topLeft);
            gfx.fill(x, y + ch - 1, x + cw, y + ch, botRight);
            gfx.fill(x + cw - 1, y, x + cw, y + ch, botRight);
            if (selected) {
                gfx.fill(x + 1, y + 1, x + cw - 1, y + 2, 0xFFAAFFAA);
                gfx.fill(x + 1, y + ch - 2, x + cw - 1, y + ch - 1, 0xFFAAFFAA);
            }

            // Thumbnail with 1px beveled frame
            int ix = x + 8;
            int iy = y + 10;
            gfx.fill(ix - 1, iy - 1, ix + 61, iy + 61, 0xFF0A0A0A);
            gfx.fill(ix - 1, iy + 60, ix + 61, iy + 61, 0xFF555555);
            gfx.fill(ix + 60, iy - 1, ix + 61, iy + 61, 0xFF555555);
            Identifier iconId = getOrLoadIcon(entry);
            if (iconId != null) {
                gfx.blit(RenderPipelines.GUI_TEXTURED, iconId, ix, iy, 0, 0, 60, 60, 60, 60);
            } else {
                gfx.fill(ix, iy, ix + 60, iy + 60, 0xFF2B2B2B);
                gfx.centeredText(font, "?", ix + 30, iy + 26, 0xFF888888);
            }

            int tx = ix + 68;
            int maxTextW = Math.max(40, cw - 82);
            Component titleComp = Component.literal(entry.summary.getLevelName());
            drawScrollingText(gfx, font, titleComp, tx, y + 10, maxTextW, 0xFFFFFFFF);

            String mode = entry.summary.getGameMode().getShortDisplayName().getString();
            String cheats = entry.summary.hasCommands() ? " | Cheats" : "";
            String sizeStr = entry.sizeBytes >= 0 ? " | " + SaveDataManager.formatSize(entry.sizeBytes) : "";
            drawScrollingText(gfx, font, Component.literal(mode + cheats + sizeStr), tx, y + 25, maxTextW, 0xFFA0E0A0);

            long lp = entry.summary.getLastPlayed();
            String dateStr = lp > 0 ? DATE_FMT.format(new Date(lp)) : "Never";
            drawScrollingText(gfx, font, Component.literal(dateStr), tx, y + 39, maxTextW, 0xFFAAAAAA);
            drawScrollingText(gfx, font, Component.literal(entry.summary.getLevelId()), tx, y + 53, maxTextW, 0xFF777777);
            gfx.disableScissor();
        }

        @Override
        protected void updateWidgetNarration(NarrationElementOutput narration) {
            this.defaultButtonNarrationText(narration);
        }
    }

    public GridSelectWorldScreen(Screen lastScreen) {
        super(Component.literal("Select World — Grid Save Viewer"));
        this.lastScreen = lastScreen;
    }

    @Override
    protected void init() {
        super.init();
        cardButtons.clear();
        int topBarY = 26;
        int vanillaX = this.width - 122;
        int dirX = vanillaX - 24;
        int sortX = dirX - 104;
        int searchW = Math.max(60, sortX - 22);

        searchBox = new EditBox(this.font, 16, topBarY, searchW, 18, Component.literal("Search worlds..."));
        searchBox.setHint(Component.literal("Search worlds..."));
        searchBox.setResponder(s -> {
            selectedIdx = -1;
            selectedLevelId = null;
            confirmDelete = false;
            applyFilterAndSort();
        });
        this.addRenderableWidget(searchBox);

        sortBtn = Button.builder(Component.literal(sortLabel()), b -> {
            sortMode = (sortMode + 1) % 3;
            b.setMessage(Component.literal(sortLabel()));
            applyFilterAndSort();
        }).bounds(sortX, topBarY, 100, 18).build();
        this.addRenderableWidget(sortBtn);

        sortDirBtn = Button.builder(Component.literal(sortDescending ? "↓" : "↑"), b -> {
            sortDescending = !sortDescending;
            b.setMessage(Component.literal(sortDescending ? "↓" : "↑"));
            b.setTooltip(Tooltip.create(Component.literal(sortDescending ? "Order: Descending" : "Order: Ascending")));
            applyFilterAndSort();
        }).bounds(dirX, topBarY, 20, 18)
                .tooltip(Tooltip.create(Component.literal(sortDescending ? "Order: Descending" : "Order: Ascending")))
                .build();
        this.addRenderableWidget(sortDirBtn);

        this.addRenderableWidget(Button.builder(Component.literal("Vanilla List"), b -> {
            WorldStudioClient.bypassGridOnce = true;
            Minecraft.getInstance().setScreenAndShow(new SelectWorldScreen(lastScreen));
        }).bounds(vanillaX, topBarY, 106, 18).build());

        int btnY1 = this.height - 48;
        int btnY2 = this.height - 25;
        int gap = 4;
        int colW = Math.min(115, (this.width - 32 - gap * 4) / 5);
        int startX = (this.width - (colW * 5 + gap * 4)) / 2;

        playBtn = Button.builder(Component.literal("Play World"), b -> playSelected())
                .bounds(startX, btnY1, colW, 20).build();
        inspectBtn = Button.builder(Component.literal("Inspect / Edit"), b -> inspectSelected())
                .bounds(startX + (colW + gap), btnY1, colW, 20).build();
        backupBtn = Button.builder(Component.literal("Backup .zip"), b -> backupSelected())
                .bounds(startX + (colW + gap) * 2, btnY1, colW, 20).build();
        dupBtn = Button.builder(Component.literal("Duplicate"), b -> duplicateSelected())
                .bounds(startX + (colW + gap) * 3, btnY1, colW, 20).build();
        deleteBtn = Button.builder(Component.literal("Delete"), b -> deleteSelected())
                .bounds(startX + (colW + gap) * 4, btnY1, colW, 20).build();

        this.addRenderableWidget(playBtn);
        this.addRenderableWidget(inspectBtn);
        this.addRenderableWidget(backupBtn);
        this.addRenderableWidget(dupBtn);
        this.addRenderableWidget(deleteBtn);

        this.addRenderableWidget(Button.builder(Component.literal("Create New World"), b ->
                CreateWorldScreen.openFresh(Minecraft.getInstance(), () -> Minecraft.getInstance().setScreenAndShow(new GridSelectWorldScreen(lastScreen)))
        ).bounds(startX, btnY2, colW * 2 + gap, 20).build());

        this.addRenderableWidget(Button.builder(Component.literal("Back"), b ->
                Minecraft.getInstance().setScreenAndShow(lastScreen)
        ).bounds(startX + (colW + gap) * 3, btnY2, colW * 2 + gap, 20).build());

        loadWorlds();
        this.setFocused(null);
        searchBox.setFocused(false);
        updateButtons();
    }

    @Override
    protected void setInitialFocus() {
        // Prevent Screen.init(w, h) from auto-focusing searchBox
    }

    @Override
    public void removed() {
        Minecraft mc = Minecraft.getInstance();
        for (Identifier texId : iconCache.values()) {
            if (texId != null) {
                mc.getTextureManager().release(texId);
            }
        }
        iconCache.clear();
        super.removed();
    }

    private String sortLabel() {
        return switch (sortMode) {
            case 1 -> "Sort: Name";
            case 2 -> "Sort: Size";
            default -> "Sort: Recent";
        };
    }

    private void loadWorlds() {
        allEntries.clear();
        Minecraft mc = Minecraft.getInstance();
        LevelStorageSource storage = mc.getLevelSource();
        try {
            LevelStorageSource.LevelCandidates candidates = storage.findLevelCandidates();
            List<LevelSummary> list = storage.loadLevelSummaries(candidates).join();
            for (LevelSummary sum : list) {
                allEntries.add(new WorldEntry(sum, storage.getLevelPath(sum.getLevelId())));
            }
        } catch (Exception e) {
            statusMsg = "Error loading worlds: " + e.getMessage();
        }
        applyFilterAndSort();

        List<WorldEntry> snapshot = new ArrayList<>(allEntries);
        CompletableFuture.runAsync(() -> {
            for (WorldEntry entry : snapshot) {
                entry.sizeBytes = SaveDataManager.computeFolderSize(entry.dir);
            }
            if (sortMode == 2) {
                Minecraft.getInstance().execute(this::applyFilterAndSort);
            }
        });
    }

    private void applyFilterAndSort() {
        String q = searchBox != null ? searchBox.getValue().trim().toLowerCase(Locale.ROOT) : "";
        filtered.clear();
        for (WorldEntry e : allEntries) {
            if (q.isEmpty() || e.summary.getLevelName().toLowerCase(Locale.ROOT).contains(q)
                    || e.summary.getLevelId().toLowerCase(Locale.ROOT).contains(q)) {
                filtered.add(e);
            }
        }
        Comparator<WorldEntry> cmp = switch (sortMode) {
            case 1 -> Comparator.comparing(e -> e.summary.getLevelName().toLowerCase(Locale.ROOT));
            case 2 -> Comparator.comparingLong((WorldEntry e) -> e.sizeBytes);
            default -> Comparator.comparingLong((WorldEntry e) -> e.summary.getLastPlayed());
        };
        if (sortDescending) {
            cmp = cmp.reversed();
        }
        filtered.sort(cmp);
        if (filtered.isEmpty()) {
            selectedIdx = -1;
            selectedLevelId = null;
        } else {
            int found = -1;
            if (selectedLevelId != null) {
                for (int i = 0; i < filtered.size(); i++) {
                    if (selectedLevelId.equals(filtered.get(i).summary.getLevelId())) {
                        found = i;
                        break;
                    }
                }
            }
            selectedIdx = (found >= 0) ? found : 0;
            selectedLevelId = filtered.get(selectedIdx).summary.getLevelId();
        }
        scrollY = Math.max(0, Math.min(scrollY, maxScroll()));
        rebuildCardButtons();
        updateButtons();
    }

    private void rebuildCardButtons() {
        for (CardButton cb : cardButtons) {
            this.removeWidget(cb);
        }
        cardButtons.clear();
        int c = cols();
        int cw = cardWidth();
        int ch = cardHeight();
        int top = gridTop();
        for (int i = 0; i < filtered.size(); i++) {
            int col = i % c;
            int row = i / c;
            int x = 16 + col * (cw + 8);
            int y = top + 4 + row * (ch + 8) - scrollY;
            CardButton cb = new CardButton(i, filtered.get(i), x, y, cw, ch);
            cardButtons.add(cb);
            this.addRenderableWidget(cb);
        }
    }

    private void updateCardPositions() {
        int c = cols();
        int ch = cardHeight();
        int top = gridTop();
        for (int i = 0; i < cardButtons.size(); i++) {
            int row = i / c;
            cardButtons.get(i).setY(top + 4 + row * (ch + 8) - scrollY);
        }
    }

    private void updateButtons() {
        boolean hasSel = !busyIo && selectedIdx >= 0 && selectedIdx < filtered.size();
        if (playBtn != null) playBtn.active = hasSel && !filtered.get(selectedIdx).summary.isDisabled();
        if (inspectBtn != null) inspectBtn.active = hasSel;
        if (backupBtn != null) backupBtn.active = hasSel;
        if (dupBtn != null) dupBtn.active = hasSel;
        if (deleteBtn != null) {
            deleteBtn.active = hasSel;
            deleteBtn.setMessage(Component.literal(confirmDelete ? "Confirm Delete!" : "Delete"));
        }
    }

    private int cols() {
        return Math.max(2, (this.width - 40) / 245);
    }

    private int cardWidth() {
        int c = cols();
        return (this.width - 40 - (c - 1) * 8) / c;
    }

    private int cardHeight() {
        return 80;
    }

    private int gridTop() {
        return 52;
    }

    private int gridBottom() {
        return this.height - 56;
    }

    private int maxScroll() {
        int c = cols();
        int rows = (filtered.size() + c - 1) / c;
        int totalH = rows * (cardHeight() + 8);
        return Math.max(0, totalH - (gridBottom() - gridTop()));
    }

    private int scrollbarX() {
        return this.width - 12;
    }

    private int[] thumbBounds() {
        int top = gridTop() + 2;
        int trackH = Math.max(1, gridBottom() - gridTop() - 4);
        int ms = maxScroll();
        if (ms <= 0) return new int[]{top, trackH};
        int viewH = gridBottom() - gridTop();
        int thumbH = Math.max(20, (int) ((double) viewH * trackH / (viewH + ms)));
        int thumbY = top + (int) ((double) scrollY * (trackH - thumbH) / ms);
        return new int[]{thumbY, thumbH};
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor gfx, int mouseX, int mouseY, float delta) {
        // Rendered explicitly in extractRenderState
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor gfx, int mouseX, int mouseY, float delta) {
        super.extractBackground(gfx, mouseX, mouseY, delta);

        // Darkened list background
        int top = gridTop();
        int bottom = gridBottom();
        gfx.fill(0, top, this.width, bottom, 0x70000000);

        super.extractRenderState(gfx, mouseX, mouseY, delta);

        // Vanilla Minecraft menu background + header/footer separators
        gfx.blit(RenderPipelines.GUI_TEXTURED, Screen.MENU_BACKGROUND, 0, 0, 0.0F, 0.0F, this.width, top - 2, 32, 32);
        gfx.blit(RenderPipelines.GUI_TEXTURED, Screen.MENU_BACKGROUND, 0, bottom + 2, 0.0F, 0.0F, this.width, this.height - (bottom + 2), 32, 32);
        gfx.blit(RenderPipelines.GUI_TEXTURED, Screen.HEADER_SEPARATOR, 0, top - 2, 0.0F, 0.0F, this.width, 2, 32, 2);
        gfx.blit(RenderPipelines.GUI_TEXTURED, Screen.FOOTER_SEPARATOR, 0, bottom, 0.0F, 0.0F, this.width, 2, 32, 2);

        gfx.centeredText(this.font, "Select World (" + filtered.size() + ")", this.width / 2, 8, 0xFFFFFFFF);
        if (!statusMsg.isEmpty()) {
            gfx.text(this.font, this.font.plainSubstrByWidth(statusMsg, this.width / 2 - 24), 16, 10, 0xFF88FF88);
        }

        // Scrollbar
        if (maxScroll() > 0) {
            int sx = scrollbarX();
            gfx.fill(sx, top + 2, sx + 6, bottom - 2, 0xFF000000);
            int[] tb = thumbBounds();
            gfx.fill(sx, tb[0], sx + 6, tb[0] + tb[1], 0xFF808080);
            gfx.fill(sx, tb[0], sx + 5, tb[0] + tb[1] - 1, 0xFFC0C0C0);
        }

        for (var child : this.children()) {
            if (child instanceof Renderable r && !(child instanceof CardButton)) {
                r.extractRenderState(gfx, mouseX, mouseY, delta);
            }
        }
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (event.button() == 0 && maxScroll() > 0 && event.x() >= scrollbarX() - 2 && event.x() <= scrollbarX() + 8
                && event.y() >= gridTop() && event.y() < gridBottom()) {
            int[] tb = thumbBounds();
            if (event.y() >= tb[0] && event.y() <= tb[0] + tb[1]) {
                draggingScrollbar = true;
                dragStartY = (int) event.y();
                dragStartScroll = scrollY;
            } else {
                int trackH = Math.max(1, gridBottom() - gridTop() - 4);
                double frac = Math.clamp((event.y() - gridTop() - 2) / trackH, 0.0, 1.0);
                scrollY = (int) Math.round(frac * maxScroll());
                updateCardPositions();
            }
            return true;
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dx, double dy) {
        if (draggingScrollbar && maxScroll() > 0) {
            int trackH = Math.max(1, gridBottom() - gridTop() - 4);
            int[] tb = thumbBounds();
            int avail = Math.max(1, trackH - tb[1]);
            int deltaY = (int) event.y() - dragStartY;
            scrollY = Math.clamp(dragStartScroll + (int) Math.round((double) deltaY * maxScroll() / avail), 0, maxScroll());
            updateCardPositions();
            return true;
        }
        return super.mouseDragged(event, dx, dy);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (draggingScrollbar) {
            draggingScrollbar = false;
            return true;
        }
        return super.mouseReleased(event);
    }

    private Identifier getOrLoadIcon(WorldEntry entry) {
        String id = entry.summary.getLevelId();
        if (iconCache.containsKey(id)) return iconCache.get(id);
        Path iconPath = entry.summary.getIcon();
        if (iconPath == null || !Files.isRegularFile(iconPath)) {
            iconCache.put(id, null);
            return null;
        }
        try (InputStream in = Files.newInputStream(iconPath)) {
            NativeImage img = NativeImage.read(in);
            String safeId = id.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_.-]", "_") + "_" + Integer.toHexString(id.hashCode());
            Identifier texId = Identifier.fromNamespaceAndPath(WorldStudioClient.MOD_ID, "world_icon_" + safeId);
            Minecraft.getInstance().getTextureManager().register(texId, new DynamicTexture(() -> "worldstudio_icon_" + safeId, img));
            iconCache.put(id, texId);
            return texId;
        } catch (Exception e) {
            iconCache.put(id, null);
            return null;
        }
    }

    private void ensureSelectedVisible() {
        if (selectedIdx < 0 || selectedIdx >= filtered.size()) return;
        int c = cols();
        int row = selectedIdx / c;
        int ch = cardHeight();
        int cardTop = 4 + row * (ch + 8);
        int cardBot = cardTop + ch;
        int viewH = gridBottom() - gridTop();
        if (cardTop < scrollY) scrollY = cardTop;
        else if (cardBot > scrollY + viewH) scrollY = Math.min(maxScroll(), cardBot - viewH);
        updateCardPositions();
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horiz, double vert) {
        scrollY = Math.max(0, Math.min(maxScroll(), scrollY - (int) (vert * 24)));
        updateCardPositions();
        return true;
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if ((searchBox == null || !searchBox.isFocused()) && !filtered.isEmpty()) {
            int key = event.key();
            int c = cols();
            int next = selectedIdx;
            if (key == 262) next = Math.min(filtered.size() - 1, Math.max(0, selectedIdx + 1));
            else if (key == 263) next = Math.max(0, selectedIdx - 1);
            else if (key == 264) next = Math.min(filtered.size() - 1, Math.max(0, selectedIdx + c));
            else if (key == 265) next = Math.max(0, selectedIdx - c);
            else if (key == 257 || key == 335) {
                playSelected();
                return true;
            }
            if (next != selectedIdx) {
                selectedIdx = next;
                selectedLevelId = filtered.get(selectedIdx).summary.getLevelId();
                confirmDelete = false;
                ensureSelectedVisible();
                updateButtons();
                return true;
            }
        }
        return super.keyPressed(event);
    }

    private void playSelected() {
        if (selectedIdx < 0 || selectedIdx >= filtered.size()) return;
        LevelSummary sum = filtered.get(selectedIdx).summary;
        if (!sum.isDisabled()) {
            Minecraft.getInstance().createWorldOpenFlows().openWorld(sum.getLevelId(), () -> Minecraft.getInstance().setScreenAndShow(this));
        }
    }

    private void inspectSelected() {
        if (selectedIdx < 0 || selectedIdx >= filtered.size()) return;
        WorldEntry entry = filtered.get(selectedIdx);
        Minecraft.getInstance().setScreenAndShow(new SaveEditorScreen(this, entry.dir, entry.summary.getLevelName(), false));
    }

    private void backupSelected() {
        if (selectedIdx < 0 || selectedIdx >= filtered.size() || busyIo) return;
        WorldEntry entry = filtered.get(selectedIdx);
        busyIo = true;
        statusMsg = "Backing up " + entry.summary.getLevelName() + "...";
        updateButtons();
        CompletableFuture.runAsync(() -> {
            try {
                Path backupsDir = Minecraft.getInstance().gameDirectory.toPath().resolve("backups");
                Path zip = SaveDataManager.backupWorldToZip(entry.dir, backupsDir);
                Minecraft.getInstance().execute(() -> {
                    busyIo = false;
                    statusMsg = "Backed up -> " + zip.getFileName();
                    updateButtons();
                });
            } catch (Exception e) {
                Minecraft.getInstance().execute(() -> {
                    busyIo = false;
                    statusMsg = "Backup failed: " + e.getMessage();
                    updateButtons();
                });
            }
        });
    }

    private void duplicateSelected() {
        if (selectedIdx < 0 || selectedIdx >= filtered.size() || busyIo) return;
        WorldEntry entry = filtered.get(selectedIdx);
        busyIo = true;
        statusMsg = "Duplicating " + entry.summary.getLevelName() + "...";
        updateButtons();
        CompletableFuture.runAsync(() -> {
            try {
                Path dest = entry.dir.getParent().resolve(entry.dir.getFileName().toString() + "_copy_" + (System.currentTimeMillis() % 10000));
                SaveDataManager.duplicateWorld(entry.dir, dest);
                Minecraft.getInstance().execute(() -> {
                    busyIo = false;
                    statusMsg = "Duplicated save!";
                    loadWorlds();
                });
            } catch (Exception e) {
                Minecraft.getInstance().execute(() -> {
                    busyIo = false;
                    statusMsg = "Duplicate failed: " + e.getMessage();
                    updateButtons();
                });
            }
        });
    }

    private void deleteSelected() {
        if (selectedIdx < 0 || selectedIdx >= filtered.size() || busyIo) return;
        if (!confirmDelete) {
            confirmDelete = true;
            updateButtons();
            return;
        }
        WorldEntry entry = filtered.get(selectedIdx);
        busyIo = true;
        confirmDelete = false;
        statusMsg = "Deleting " + entry.summary.getLevelName() + "...";
        updateButtons();
        CompletableFuture.runAsync(() -> {
            try {
                SaveDataManager.deleteDirectory(entry.dir);
                Minecraft.getInstance().execute(() -> {
                    busyIo = false;
                    selectedIdx = -1;
                    selectedLevelId = null;
                    statusMsg = "Deleted save.";
                    loadWorlds();
                });
            } catch (Exception e) {
                Minecraft.getInstance().execute(() -> {
                    busyIo = false;
                    statusMsg = "Delete failed: " + e.getMessage();
                    updateButtons();
                });
            }
        });
    }
}
