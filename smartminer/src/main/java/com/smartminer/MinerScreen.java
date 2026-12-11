package com.smartminer;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

public class MinerScreen extends Screen {
    private final EditBox[] coords = new EditBox[6];
    private EditBox durabilityBox, stuckBox;
    private Button previewBtn, placeBtn, detectBtn, autoStartBtn, linesBtn, openKeyBtn, toggleKeyBtn, startBtn;
    private KeyMapping rebinding;

    public MinerScreen() {
        super(Component.literal("Smart Auto Miner"));
    }

    @Override
    protected void init() {
        MinerConfig c = MinerConfig.get();
        int cx = this.width / 2;
        int left = cx - 153;
        int w = 100, gap = 3;

        String[] names = {"X1", "Y1", "Z1", "X2", "Y2", "Z2"};
        int[] vals = {c.x1, c.y1, c.z1, c.x2, c.y2, c.z2};
        for (int i = 0; i < 6; i++) {
            int col = i % 3, row = i / 3;
            EditBox e = new EditBox(this.font, left + col * (w + gap), 50 + row * 36, w, 18, Component.literal(names[i]));
            e.setMaxLength(9);
            e.setFilter(s -> s.matches("-?\\d*"));
            e.setValue(String.valueOf(vals[i]));
            coords[i] = e;
            addRenderableWidget(e);
        }

        int y = 126;
        addRenderableWidget(Button.builder(Component.literal("Pos1 = block under me"), b -> setPos(0))
                .bounds(left, y, w, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Pos2 = block under me"), b -> setPos(3))
                .bounds(left + w + gap, y, w, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Use schematic"), b -> useSchematic())
                .bounds(left + 2 * (w + gap), y, w, 20).build());

        y += 24;
        placeBtn = addRenderableWidget(Button.builder(Component.empty(), b -> { c.placeBlocks = !c.placeBlocks; refresh(); })
                .bounds(left, y, w, 20).build());
        detectBtn = addRenderableWidget(Button.builder(Component.empty(), b -> { c.autoDetect = !c.autoDetect; refresh(); })
                .bounds(left + w + gap, y, w, 20).build());
        autoStartBtn = addRenderableWidget(Button.builder(Component.empty(), b -> { c.autoStart = !c.autoStart; refresh(); })
                .bounds(left + 2 * (w + gap), y, w, 20).build());

        y += 24;
        linesBtn = addRenderableWidget(Button.builder(Component.empty(), b -> { c.showLines = !c.showLines; refresh(); })
                .bounds(left, y, w, 20).build());
        openKeyBtn = addRenderableWidget(Button.builder(Component.empty(), b -> beginRebind(SmartMinerMod.OPEN_KEY, openKeyBtn))
                .bounds(left + w + gap, y, w, 20).build());
        toggleKeyBtn = addRenderableWidget(Button.builder(Component.empty(), b -> beginRebind(SmartMinerMod.TOGGLE_KEY, toggleKeyBtn))
                .bounds(left + 2 * (w + gap), y, w, 20).build());

        y += 24;
        previewBtn = addRenderableWidget(Button.builder(Component.empty(), b -> { c.showPreview = !c.showPreview; refresh(); })
                .bounds(left, y, w, 20).build());

        y += 34;
        durabilityBox = new EditBox(this.font, left, y, w, 18, Component.literal("Durability"));
        durabilityBox.setFilter(s -> s.matches("\\d*"));
        durabilityBox.setMaxLength(5);
        durabilityBox.setValue(String.valueOf(c.minDurability));
        addRenderableWidget(durabilityBox);

        stuckBox = new EditBox(this.font, left + w + gap, y, w, 18, Component.literal("Stuck"));
        stuckBox.setFilter(s -> s.matches("\\d*\\.?\\d*"));
        stuckBox.setMaxLength(5);
        stuckBox.setValue(String.valueOf(c.stuckSeconds));
        addRenderableWidget(stuckBox);

        startBtn = addRenderableWidget(Button.builder(Component.empty(), b -> startStop())
                .bounds(left + 2 * (w + gap), y - 2, w, 22).build());

        refresh();
    }

    private void refresh() {
        MinerConfig c = MinerConfig.get();
        placeBtn.setMessage(Component.literal("Place blocks: " + onOff(c.placeBlocks)));
        detectBtn.setMessage(Component.literal("Auto-detect: " + onOff(c.autoDetect)));
        autoStartBtn.setMessage(Component.literal("Auto-start: " + onOff(c.autoStart)));
        linesBtn.setMessage(Component.literal("Area outline: " + onOff(c.showLines)));
        previewBtn.setMessage(Component.literal("Route preview: " + onOff(c.showPreview)));
        openKeyBtn.setMessage(Component.literal("Menu key: ").append(SmartMinerMod.OPEN_KEY.getTranslatedKeyMessage()));
        toggleKeyBtn.setMessage(Component.literal("Start key: ").append(SmartMinerMod.TOGGLE_KEY.getTranslatedKeyMessage()));
        startBtn.setMessage(Component.literal(SmartMinerMod.MINER.running ? "§cSTOP" : "§aSTART"));
    }

    private static String onOff(boolean b) { return b ? "ON" : "OFF"; }

    private void setPos(int offset) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        BlockPos p = mc.player.blockPosition().below();
        coords[offset].setValue(String.valueOf(p.getX()));
        coords[offset + 1].setValue(String.valueOf(p.getY()));
        coords[offset + 2].setValue(String.valueOf(p.getZ()));
    }

    private void useSchematic() {
        Minecraft mc = Minecraft.getInstance();
        int[] b = Litematica.enclosing();
        if (b == null) {
            Miner.msg(mc, Litematica.present()
                    ? "§cNo schematic placement found in Litematica."
                    : "§cLitematica isn't installed - enter coords manually.");
            return;
        }
        for (int i = 0; i < 6; i++) coords[i].setValue(String.valueOf(b[i]));
        Miner.msg(mc, "§aArea set from schematic.");
    }

    private void beginRebind(KeyMapping key, Button btn) {
        rebinding = key;
        btn.setMessage(Component.literal("> press a key <"));
    }

    private void apply() {
        MinerConfig c = MinerConfig.get();
        c.x1 = parse(coords[0], c.x1); c.y1 = parse(coords[1], c.y1); c.z1 = parse(coords[2], c.z1);
        c.x2 = parse(coords[3], c.x2); c.y2 = parse(coords[4], c.y2); c.z2 = parse(coords[5], c.z2);
        c.hasArea = true;
        c.minDurability = Math.max(0, parse(durabilityBox, c.minDurability));
        try { c.stuckSeconds = Math.max(1.0, Double.parseDouble(stuckBox.getValue())); } catch (Exception ignored) {}
        c.save();
    }

    private static int parse(EditBox b, int def) {
        try { return Integer.parseInt(b.getValue().trim()); } catch (Exception e) { return def; }
    }

    private void startStop() {
        Minecraft mc = Minecraft.getInstance();
        apply();
        if (SmartMinerMod.MINER.running) {
            SmartMinerMod.MINER.stop(mc, "Stopped.");
        } else {
            onClose();
            SmartMinerMod.MINER.start(mc);
        }
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (rebinding != null) {
            Minecraft mc = Minecraft.getInstance();
            InputConstants.Key key = event.key() == GLFW.GLFW_KEY_ESCAPE
                    ? InputConstants.UNKNOWN
                    : InputConstants.Type.KEYSYM.getOrCreate(event.key());
            mc.options.setKey(rebinding, key);
            KeyMapping.resetMapping();
            mc.options.save();
            rebinding = null;
            refresh();
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
        super.render(g, mouseX, mouseY, delta);
        int cx = this.width / 2, left = cx - 153;
        g.drawCenteredString(this.font, "Smart Auto Miner", cx, 12, 0xFFFFFFFF);
        g.drawCenteredString(this.font, SmartMinerMod.MINER.running ? "Status: MINING" : "Status: idle", cx, 26, 0xFFAAAAAA);
        g.drawString(this.font, "Corner 1 (X  Y  Z)", left, 39, 0xFFFFFFFF);
        g.drawString(this.font, "Corner 2 (X  Y  Z)", left, 75, 0xFFFFFFFF);
        g.drawString(this.font, "Stop at durability left", left, durabilityBox.getY() - 11, 0xFFFFFFFF);
        g.drawString(this.font, "Stuck timeout (sec)", left + 103, stuckBox.getY() - 11, 0xFFFFFFFF);
    }

    @Override
    public void removed() {
        apply();
    }
}
