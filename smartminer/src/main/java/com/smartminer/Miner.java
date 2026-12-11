package com.smartminer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * Snake-pattern 3x3 tunnel miner.
 *
 * Plan: rows of 3 layers (top to bottom) -> lanes 3 wide -> straight tunnels. Each step the player
 * looks at the centre block of the next 3x3 slab; the 3x3 pickaxe clears the whole slab, we walk in.
 */
public class Miner {
    private static final Set<String> FILLERS = Set.of(
            "cobblestone", "cobbled_deepslate", "netherrack", "dirt", "stone", "deepslate",
            "andesite", "diorite", "granite", "tuff", "blackstone", "basalt");

    public boolean running = false;
    public BlockPos currentAim;
    public Direction.Axis currentAxis;

    private final List<BlockPos> path = new ArrayList<>();
    private int idx = 1;
    private int pickSlot;

    // per-step watchdogs
    private int mineTicks, walkTicks, escalation, ghostCount, walkStalls, fluidTicks, pauseTicks;
    private int restarts, statusTimer, detectTimer;
    private boolean sawAir;
    private BlockPos lastMined;
    private Vec3 lastLook;
    private int[] lastDetected;

    // preview (planned route shown before / while mining)
    private final List<BlockPos> preview = new ArrayList<>();
    private int[] previewKey;
    private int previewTimer;

    public List<BlockPos> routeForPreview() { return running ? path : preview; }
    public int routeIndex() { return running ? idx : 1; }

    /** Rebuilds the planned route while idle (only when the area or your position changed). */
    public void updatePreview(Minecraft mc) {
        if (running || mc.player == null) return;
        MinerConfig c = MinerConfig.get();
        if (!c.hasArea || !c.showPreview) { preview.clear(); previewKey = null; return; }
        if (++previewTimer < 10) return;
        previewTimer = 0;
        int[] b = c.box();
        BlockPos pp = mc.player.blockPosition();
        int[] key = {b[0], b[1], b[2], b[3], b[4], b[5], pp.getX(), pp.getY(), pp.getZ()};
        if (Arrays.equals(key, previewKey)) return;
        previewKey = key;
        preview.clear();
        long sx = b[3] - b[0] + 1, sy = b[4] - b[1] + 1, sz = b[5] - b[2] + 1;
        if (sx < 3 || sy < 3 || sz < 3 || sx * sy * sz > 4_000_000L) return;
        if (!buildPath(preview, pp, b)) preview.clear();
    }

    // ------------------------------------------------------------------ control

    public void toggle(Minecraft mc) {
        if (running) stop(mc, "Stopped."); else start(mc);
    }

    public void start(Minecraft mc) {
        LocalPlayer p = mc.player;
        if (p == null || mc.level == null) return;
        MinerConfig c = MinerConfig.get();
        if (!c.hasArea) { msg(mc, "§cSet an area first (open the menu, enter coords or use a schematic)."); return; }

        int[] b = c.box();
        if (b[3] - b[0] < 2 || b[4] - b[1] < 2 || b[5] - b[2] < 2) {
            msg(mc, "§cArea must be at least 3x3x3 (the drill is 3x3).");
            return;
        }
        Inventory inv = p.getInventory();
        pickSlot = inv.getSelectedSlot();
        if (inv.getItem(pickSlot).isEmpty()) { msg(mc, "§cHold your 3x3 pickaxe first."); return; }

        if (!buildPath(path, p.blockPosition(), b)) {
            msg(mc, "§cStand at or above the top of the area (you are below it).");
            return;
        }
        idx = 1; restarts = 0;
        resetStep();
        lastLook = null;
        running = true;
        msg(mc, "§aStarted: " + (path.size() - 1) + " steps. Press your toggle key to stop.");
    }

    public void stop(Minecraft mc, String reason) {
        running = false;
        currentAim = null;
        if (mc.player != null) {
            releaseMove(mc);
            if (mc.gameMode != null) mc.gameMode.stopDestroyBlock();
            msg(mc, reason);
        }
    }

    private void resetStep() {
        mineTicks = 0; walkTicks = 0; escalation = 0; ghostCount = 0;
        walkStalls = 0; fluidTicks = 0; pauseTicks = 0;
        sawAir = false; lastMined = null;
    }

    // ------------------------------------------------------------------ planning

    private static BlockPos make(boolean alongX, int a, int lane, int y) {
        return alongX ? new BlockPos(a, y, lane) : new BlockPos(lane, y, a);
    }

    private boolean buildPath(List<BlockPos> path, BlockPos start, int[] b) {
        path.clear();
        path.add(start);
        int minX = b[0], minY = b[1], minZ = b[2], maxX = b[3], maxY = b[4], maxZ = b[5];
        boolean alongX = (maxX - minX) >= (maxZ - minZ);
        int minA = alongX ? minX : minZ, maxA = alongX ? maxX : maxZ;
        int minL = alongX ? minZ : minX, maxL = alongX ? maxZ : maxX;

        List<Integer> lanes = new ArrayList<>();
        for (int l = minL + 1; ; l += 3) {
            int cc = Math.min(l, maxL - 1);
            lanes.add(cc);
            if (cc >= maxL - 1) break;
        }
        List<Integer> rows = new ArrayList<>();
        for (int y = maxY - 2; ; y -= 3) {
            int f = Math.max(y, minY);
            rows.add(f);
            if (f <= minY) break;
        }
        int startA = minA + 1, endA = maxA - 1;
        int firstFy = rows.get(0);
        if (start.getY() < firstFy) return false;

        BlockPos first = make(alongX, startA, lanes.get(0), firstFy);
        BlockPos cur = start;
        while (cur.getX() != first.getX()) { cur = cur.offset(Integer.signum(first.getX() - cur.getX()), 0, 0); path.add(cur); }
        while (cur.getZ() != first.getZ()) { cur = cur.offset(0, 0, Integer.signum(first.getZ() - cur.getZ())); path.add(cur); }
        while (cur.getY() > firstFy) { cur = cur.below(); path.add(cur); }

        int a = startA, dirA = 1, curL = lanes.get(0);
        List<Integer> reversed = new ArrayList<>(lanes);
        Collections.reverse(reversed);

        for (int r = 0; r < rows.size(); r++) {
            int fy = rows.get(r);
            if (r > 0) {
                int prev = rows.get(r - 1);
                for (int y = prev - 1; y >= fy; y--) path.add(make(alongX, a, curL, y));
            }
            List<Integer> ls = (r % 2 == 0) ? lanes : reversed;
            for (int li = 0; li < ls.size(); li++) {
                int lane = ls.get(li);
                if (li > 0) {
                    int s = Integer.signum(lane - curL);
                    while (curL != lane) { curL += s; path.add(make(alongX, a, curL, fy)); }
                }
                int target = dirA > 0 ? endA : startA;
                while (a != target) { a += dirA; path.add(make(alongX, a, curL, fy)); }
                dirA = -dirA;
            }
        }
        return path.size() > 1;
    }

    // ------------------------------------------------------------------ tick

    public void tick(Minecraft mc) {
        if (mc.player == null || mc.level == null || mc.gameMode == null) { running = false; return; }
        if (running) tickRun(mc); else autoDetect(mc);
    }

    private void autoDetect(Minecraft mc) {
        MinerConfig c = MinerConfig.get();
        if (!c.autoDetect || ++detectTimer < 20) return;
        detectTimer = 0;
        int[] b = Litematica.enclosing();
        if (b == null) { lastDetected = null; return; }
        if (Arrays.equals(b, lastDetected)) return;
        lastDetected = b;
        c.setArea(b);
        c.save();
        msg(mc, "§aSchematic detected: area " + b[0] + "," + b[1] + "," + b[2] + " -> " + b[3] + "," + b[4] + "," + b[5]);
        if (c.autoStart) start(mc);
    }

    private void tickRun(Minecraft mc) {
        LocalPlayer p = mc.player;
        ClientLevel lv = mc.level;
        MinerConfig c = MinerConfig.get();
        Inventory inv = p.getInventory();

        if (!p.isAlive()) { stop(mc, "§cYou died - stopped."); return; }
        if (pauseTicks > 0) {
            if (--pauseTicks == 0) inv.setSelectedSlot(pickSlot);
            return;
        }

        // --- pickaxe safety
        ItemStack pick = inv.getItem(pickSlot);
        if (pick.isEmpty()) { stop(mc, "§cPickaxe missing from its slot - stopped."); return; }
        if (pick.isDamageableItem()) {
            int left = pick.getMaxDamage() - pick.getDamageValue();
            if (left <= c.minDurability) {
                stop(mc, "§ePickaxe about to break (" + left + " uses left) - stopped. Swap it and press start again.");
                return;
            }
        }
        if (idx >= path.size()) { stop(mc, "§aArea finished!"); return; }

        BlockPos cur = path.get(idx - 1), nxt = path.get(idx);
        boolean down = nxt.getY() < cur.getY();
        Direction dir = down ? Direction.DOWN
                : (nxt.getX() > cur.getX() ? Direction.EAST
                : nxt.getX() < cur.getX() ? Direction.WEST
                : nxt.getZ() > cur.getZ() ? Direction.SOUTH
                : nxt.getZ() < cur.getZ() ? Direction.NORTH : null);
        if (dir == null) { idx++; return; }

        BlockPos pp = p.blockPosition();
        if (Math.abs(p.getY() - nxt.getY()) > 4) { stop(mc, "§cLost track of position - stopped."); return; }
        if (reached(p, pp, nxt, down)) { idx++; resetStep(); return; }

        BlockPos center = down ? nxt : nxt.above();
        Direction.Axis axis = down ? Direction.Axis.Y : dir.getAxis();
        currentAim = center;
        currentAxis = axis;
        status(mc);

        // --- lava / water
        if (handleFluids(mc, center, axis)) return;
        fluidTicks = 0;

        // --- ghost block detection: a block we broke came back
        if (lastMined != null) {
            if (!solid(lv, lastMined)) sawAir = true;
            else if (sawAir) {
                sawAir = false;
                if (++ghostCount >= 2) { ghostCount = 0; escalate(mc, lastMined); return; }
            }
        }

        // --- what needs breaking?
        BlockPos target = null;
        Direction face = Direction.UP;
        Vec3 look = null;
        if (down) {
            if (solid(lv, nxt)) { target = nxt; look = topCenter(nxt); }
        } else if (solid(lv, nxt.above())) {
            target = nxt.above(); face = dir.getOpposite(); look = Vec3.atCenterOf(target);
        } else if (solid(lv, nxt)) {
            target = nxt; look = topCenter(nxt); // top-face hit = flat slab, never digs below the area
        }

        if (target != null) {
            mineTarget(mc, target, face, look);
            return;
        }

        // --- clear: move
        mineTicks = 0;
        lastMined = null;
        if (down) {
            releaseMove(mc);
            if (++walkTicks > 60) walkStallFix(mc, nxt);
        } else {
            walk(mc, nxt);
        }
    }

    private boolean reached(LocalPlayer p, BlockPos pp, BlockPos nxt, boolean down) {
        if (down) {
            return p.onGround() && pp.getY() <= nxt.getY()
                    && Math.abs(p.getX() - (nxt.getX() + 0.5)) < 1.2
                    && Math.abs(p.getZ() - (nxt.getZ() + 0.5)) < 1.2;
        }
        return pp.getX() == nxt.getX() && pp.getZ() == nxt.getZ();
    }

    // ------------------------------------------------------------------ actions

    private void mineTarget(Minecraft mc, BlockPos target, Direction face, Vec3 look) {
        LocalPlayer p = mc.player;
        ClientLevel lv = mc.level;
        releaseMove(mc);
        BlockState bs = lv.getBlockState(target);
        if (bs.getDestroySpeed(lv, target) < 0f) {
            stop(mc, "§cUnbreakable block at " + target.toShortString() + " - stopped.");
            return;
        }
        p.getInventory().setSelectedSlot(pickSlot);
        lastMined = target;
        if (!aim(p, look)) return; // give the server one tick to see our rotation
        mc.gameMode.continueDestroyBlock(target, face);
        p.swing(InteractionHand.MAIN_HAND);
        if (++mineTicks > MinerConfig.get().stuckTicks()) escalate(mc, target);
    }

    private void walk(Minecraft mc, BlockPos nxt) {
        LocalPlayer p = mc.player;
        p.getInventory().setSelectedSlot(pickSlot);
        aim(p, new Vec3(nxt.getX() + 0.5, p.getEyeY(), nxt.getZ() + 0.5));
        mc.options.keyAttack.setDown(false);
        mc.options.keyUp.setDown(true);
        mc.options.keyJump.setDown(p.horizontalCollision);
        if (++walkTicks > 40) walkStallFix(mc, nxt);
    }

    /** Walking isn't getting us anywhere: usually a ghost block (client says air, server says block). */
    private void walkStallFix(Minecraft mc, BlockPos nxt) {
        walkTicks = 0;
        releaseMove(mc);
        walkStalls++;
        if (MinerConfig.get().placeBlocks && equipFiller(mc)) {
            ClientLevel lv = mc.level;
            // placing into a ghost cell makes the server answer with the real block state
            if (!solid(lv, nxt)) placeAt(mc, nxt);
            if (!solid(lv, nxt.above())) placeAt(mc, nxt.above());
            msg(mc, "§eStuck - re-syncing blocks with the server...");
        }
        if (walkStalls >= 3) {
            walkStalls = 0;
            if (++restarts > 5) { stop(mc, "§cKeeps getting stuck (lag/anticheat?) - stopped."); return; }
            idx = Math.max(1, idx - 2);
            msg(mc, "§eStepping back and retrying.");
        }
    }

    /** The block we are aiming at is not breaking. */
    private void escalate(Minecraft mc, BlockPos pos) {
        mineTicks = 0;
        escalation++;
        LocalPlayer p = mc.player;
        switch (escalation) {
            case 1 -> {
                mc.gameMode.stopDestroyBlock();
                msg(mc, "§eBlock not breaking - retrying...");
            }
            case 2 -> {
                mc.gameMode.stopDestroyBlock();
                p.getInventory().setSelectedSlot((pickSlot + 1) % 9);
                pauseTicks = 4; // swap away and back to reset the mining state
                msg(mc, "§eRe-syncing with the server...");
            }
            case 3 -> {
                if (++restarts > 5) { stop(mc, "§cKeeps getting stuck (lag/anticheat?) - stopped."); return; }
                idx = Math.max(1, idx - 2);
                msg(mc, "§eStepping back and retrying.");
            }
            default -> stop(mc, "§cBlock at " + pos.toShortString() + " won't break (protected/lag) - stopped.");
        }
    }

    // ------------------------------------------------------------------ lava / water

    /** @return true if we spent this tick dealing with fluids */
    private boolean handleFluids(Minecraft mc, BlockPos aim, Direction.Axis axis) {
        LocalPlayer p = mc.player;
        ClientLevel lv = mc.level;
        BlockPos found = null;
        double best = Double.MAX_VALUE;
        Vec3 eye = p.getEyePosition();

        for (int a = -1; a <= 1; a++) {
            for (int b = -1; b <= 1; b++) {
                BlockPos s = switch (axis) {
                    case X -> aim.offset(0, a, b);
                    case Y -> aim.offset(a, 0, b);
                    default -> aim.offset(a, b, 0);
                };
                for (int k = -1; k < 6; k++) {
                    BlockPos q = k < 0 ? s : s.relative(Direction.values()[k]);
                    if (lv.getBlockState(q).getBlock() instanceof LiquidBlock) {
                        double d = eye.distanceToSqr(Vec3.atCenterOf(q));
                        if (d < best) { best = d; found = q; }
                    }
                }
            }
        }
        if (found == null) return false;

        MinerConfig c = MinerConfig.get();
        releaseMove(mc);
        if (!c.placeBlocks) { stop(mc, "§cLava/water next to the mining area - enable 'Place blocks' or clear it."); return true; }
        if (++fluidTicks > 400) { stop(mc, "§cCouldn't seal the fluid - stopped for safety."); return true; }
        double reach = p.blockInteractionRange();
        if (best > reach * reach) { stop(mc, "§cFluid is out of reach of the drill - stopped for safety."); return true; }
        if (!equipFiller(mc)) {
            stop(mc, "§cNo filler blocks (cobblestone/dirt/netherrack/...) to seal lava/water - stopped.");
            return true;
        }
        if (aim(p, Vec3.atCenterOf(found))) placeAt(mc, found);
        return true;
    }

    private boolean placeAt(Minecraft mc, BlockPos pos) {
        BlockHitResult hr = new BlockHitResult(Vec3.atCenterOf(pos), Direction.UP, pos, false);
        InteractionResult r = mc.gameMode.useItemOn(mc.player, InteractionHand.MAIN_HAND, hr);
        if (r.consumesAction()) mc.player.swing(InteractionHand.MAIN_HAND);
        return r.consumesAction();
    }

    private boolean isFiller(ItemStack s) {
        return !s.isEmpty() && s.getItem() instanceof BlockItem
                && FILLERS.contains(BuiltInRegistries.ITEM.getKey(s.getItem()).getPath());
    }

    private boolean equipFiller(Minecraft mc) {
        LocalPlayer p = mc.player;
        Inventory inv = p.getInventory();
        for (int i = 0; i < 9; i++) {
            if (i != pickSlot && isFiller(inv.getItem(i))) { inv.setSelectedSlot(i); return true; }
        }
        for (int i = 9; i < 36; i++) {
            if (isFiller(inv.getItem(i))) {
                int spare = (pickSlot == 8) ? 7 : 8;
                mc.gameMode.handleInventoryMouseClick(p.inventoryMenu.containerId, i, spare, ClickType.SWAP, p);
                inv.setSelectedSlot(spare);
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ helpers

    private boolean solid(ClientLevel lv, BlockPos pos) {
        return !lv.getBlockState(pos).getCollisionShape(lv, pos).isEmpty();
    }

    private Vec3 topCenter(BlockPos p) {
        return new Vec3(p.getX() + 0.5, p.getY() + 0.98, p.getZ() + 0.5);
    }

    /** Rotates the player. Returns true if we were already looking at this exact point last tick. */
    private boolean aim(LocalPlayer p, Vec3 t) {
        Vec3 eye = p.getEyePosition();
        double dx = t.x - eye.x, dy = t.y - eye.y, dz = t.z - eye.z;
        double h = Math.sqrt(dx * dx + dz * dz);
        float yaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, h));
        p.setYRot(yaw);
        p.setXRot(pitch);
        boolean steady = lastLook != null && lastLook.distanceToSqr(t) < 1.0E-6;
        lastLook = t;
        return steady;
    }

    private void releaseMove(Minecraft mc) {
        mc.options.keyUp.setDown(false);
        mc.options.keyJump.setDown(false);
        mc.options.keyAttack.setDown(false);
    }

    private void status(Minecraft mc) {
        if (++statusTimer % 40 != 0) return;
        int pct = (int) (100.0 * idx / Math.max(1, path.size()));
        mc.player.displayClientMessage(Component.literal("§bSmart Miner: " + pct + "%"), true);
    }

    public static void msg(Minecraft mc, String text) {
        if (mc.player != null) mc.player.displayClientMessage(Component.literal("§b[SmartMiner] §f" + text), false);
    }
}
