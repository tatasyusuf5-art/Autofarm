package com.yusuf.autofarm;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.player.PlayerAbilities;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.Item;
import net.minecraft.item.Items;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

/**
 * Mod 5: Kaktus + ip + kum farmi insa eder (bulunulan chunk, 16x16).
 * Her kat 2 blok: A katmani (kaktus/ip dama tahtasi) + B katmani (ip ustune kum).
 * Katlar ters renkli: kat k icin kaktus parity = (ilkKat + k) & 1.
 */
final class CactusBuild {
    private int tickNo = 0;
    private static final double REACH = 4.0;
    private static final Direction[] FACES = {Direction.DOWN, Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.UP};

    private final AutoFarmClient host;
    private boolean init = true;
    private int x0;
    private int z0;
    private int baseY;
    private int floors;
    private int first;
    private int floor = 0;
    private int pass = 0;
    private int swapCool = 0;
    private int msgWait = 0;
    private int flyWait = 0;
    private BlockPos aimed = null;
    private int aimTicks = 0;
    private static final float[] TURN_STEPS = {0.0f, 30.0f, 18.0f, 10.0f, 5.0f};
    private final Map<BlockPos, Integer> tries = new HashMap<BlockPos, Integer>();
    private final Map<BlockPos, Long> cool = new HashMap<BlockPos, Long>();
    private final Set<BlockPos> skipped = new HashSet<BlockPos>();

    /** Hiz ayari (1-15): kac tickte bir yerlestirme turu yapilir. */
    private static int interval(int speed) {
        return speed >= 10 ? 1 : (speed >= 6 ? 2 : (speed >= 3 ? 4 : 8));
    }

    /** Hiz ayari (1-15): bir turda en fazla kac blok yerlestirilir. */
    private static int perTick(int speed) {
        return 1;
    }

    CactusBuild(AutoFarmClient host) {
        this.host = host;
    }

    void reset() {
        this.init = true;
    }

    void tick(MinecraftClient mc) {
        this.host.markKeys();
        ++this.tickNo;
        if (this.init && !this.start(mc)) {
            return;
        }
        if (this.swapCool > 0) {
            --this.swapCool;
        }
        // Ucus: bot ucusu kendisi acmaz, sen acarsin
        PlayerAbilities ab = mc.player.getAbilities();
        if (!ab.flying) {
            mc.options.forwardKey.setPressed(false);
            mc.options.sprintKey.setPressed(false);
            mc.options.jumpKey.setPressed(false);
            mc.options.sneakKey.setPressed(false);
            if (--this.flyWait <= 0) {
                this.host.say(mc, "Uçuşu aç (çift zıpla), sonra devam eder");
                this.flyWait = 40;
            }
            return;
        }
        // Siradaki isi bul
        List<BlockPos> work = null;
        while (this.floor < this.floors) {
            work = this.pending(mc, this.floor, this.pass);
            if (!work.isEmpty()) {
                break;
            }
            if (++this.pass > 2) {
                this.pass = 0;
                ++this.floor;
            }
        }
        if (this.floor >= this.floors) {
            this.host.autoOff(mc, "Kaktüs farm tamamlandı" + (this.skipped.isEmpty() ? "" : " (" + this.skipped.size() + " hücre atlandı)"));
            return;
        }
        final Vec3d pp = mc.player.getPos();
        work.sort(Comparator.comparingDouble(p -> (p.getX() + 0.5 - pp.x) * (p.getX() + 0.5 - pp.x) + (p.getZ() + 0.5 - pp.z) * (p.getZ() + 0.5 - pp.z)));
        // Hareket: ince ayar yukseklik + en yakin hucreye yaklas
        double hoverFeet = this.baseY + 2.25 + 2.0 * this.floor + (this.pass == 2 ? 1.0 : 0.0);
        double dy = hoverFeet - pp.y;
        mc.options.jumpKey.setPressed(dy > 0.3);
        mc.options.sneakKey.setPressed(dy < -0.3);
        BlockPos near = work.get(0);
        double hx = near.getX() + 0.5 - pp.x;
        double hz = near.getZ() + 0.5 - pp.z;
        double hd = Math.sqrt(hx * hx + hz * hz);
        int speed = AutoFarmConfig.get().speed;
        boolean moveNow = speed >= 8 || this.tickNo % 2 == 0;
        if (hd > 0.7 && moveNow) {
            if (this.aimed == null) {
                this.turn(mc, (float)(Math.toDegrees(Math.atan2(hz, hx)) - 90.0), mc.player.getPitch());
            }
            mc.options.forwardKey.setPressed(true);
            mc.options.sprintKey.setPressed(false);
        } else {
            mc.options.forwardKey.setPressed(false);
            mc.options.sprintKey.setPressed(false);
        }
        // Esya
        Item need = this.pass == 0 ? Items.CACTUS : (this.pass == 1 ? Items.STRING : Items.SAND);
        if (!this.ensureHand(mc, need)) {
            return;
        }
        // Yerlestir: once yumusakca hedefe don, hizalaninca yerlestir
        long now = mc.world.getTime();
        Vec3d eye = mc.player.getEyePos();
        boolean did = false;
        if (this.aimed != null && (!work.contains(this.aimed) || this.skipped.contains(this.aimed))) {
            this.aimed = null;
        }
        if (this.aimed == null) {
            this.pickAim(mc, work, now, eye);
        }
        if (this.aimed != null) {
            BlockPos c = this.aimed;
            BlockHitResult hit = this.support(mc, c, this.tries.getOrDefault(c, 0));
            if (hit == null || eye.distanceTo(hit.getPos()) > REACH) {
                this.aimed = null;
            } else {
                Vec3d hv = hit.getPos();
                double ax = hv.x - eye.x;
                double ay = hv.y - eye.y;
                double az = hv.z - eye.z;
                double h = Math.sqrt(ax * ax + az * az);
                float wantYaw = h > 0.5 ? (float)(Math.toDegrees(Math.atan2(az, ax)) - 90.0) : mc.player.getYaw();
                float wantPitch = (float)Math.max(-90.0, Math.min(90.0, -Math.toDegrees(Math.atan2(ay, h))));
                float dY = MathHelper.wrapDegrees(wantYaw - mc.player.getYaw());
                float dP = wantPitch - mc.player.getPitch();
                boolean aligned = Math.abs(dY) <= 3.0f && Math.abs(dP) <= 3.0f;
                if (aligned) {
                    if (this.tickNo % interval(speed) == 0) {
                        mc.interactionManager.interactBlock(mc.player, net.minecraft.util.Hand.MAIN_HAND, hit);
                        BlockPos ci = c.toImmutable();
                        this.cool.put(ci, now + 6L);
                        int t = this.tries.merge(ci, 1, Integer::sum);
                        if (t >= 8) {
                            this.skipped.add(ci);
                            mc.player.sendMessage(net.minecraft.text.Text.literal("[AutoFarm] Yerleştirilemedi, atlandı: " + ci.getX() + " " + ci.getY() + " " + ci.getZ() + " | tıklanan: " + net.minecraft.registry.Registries.BLOCK.getId(mc.world.getBlockState(hit.getBlockPos()).getBlock()).toString()), false);
                        }
                        did = true;
                        this.aimed = null;
                        this.pickAim(mc, work, now, eye);
                        if (this.aimed != null) {
                            this.faceAim(mc, eye);
                        }
                    }
                } else {
                    this.turn(mc, wantYaw, wantPitch);
                    if (++this.aimTicks > 100) {
                        this.tries.merge(c.toImmutable(), 1, Integer::sum);
                        this.cool.put(c.toImmutable(), now + 20L);
                        this.aimed = null;
                    }
                }
            }
        }
        if (did) {
            mc.player.swingHand(net.minecraft.util.Hand.MAIN_HAND);
        }
        if (--this.msgWait <= 0) {
            this.host.say(mc, "Kaktüs inşa: kat " + (this.floor + 1) + "/" + this.floors + " | " + (this.pass == 0 ? "kaktüs" : (this.pass == 1 ? "ip" : "kum")) + " | kalan " + work.size());
            this.msgWait = 20;
        }
    }

    private boolean start(MinecraftClient mc) {
        AutoFarmConfig cfg = AutoFarmConfig.get();
        if (!mc.player.getAbilities().allowFlying) {
            this.host.autoOff(mc, "Uçuş izni yok, kaktüs inşa modu uçarak çalışır");
            return false;
        }
        if (!(mc.crosshairTarget instanceof BlockHitResult bh) || bh.getType() != HitResult.Type.BLOCK) {
            this.host.autoOff(mc, "Zemin kumuna bakarak başlat (en alttaki kum katmanı)");
            return false;
        }
        BlockState st = mc.world.getBlockState(bh.getBlockPos());
        if (!st.isOf(Blocks.SAND) && !st.isOf(Blocks.RED_SAND)) {
            this.host.autoOff(mc, "Baktığın blok kum değil, zemin kumuna bak");
            return false;
        }
        this.baseY = bh.getBlockPos().getY();
        this.x0 = Math.floorDiv(mc.player.getBlockX(), 16) * 16;
        this.z0 = Math.floorDiv(mc.player.getBlockZ(), 16) * 16;
        this.floors = cfg.cactusFloors;
        this.first = cfg.cactusFirst & 1;
        this.floor = 0;
        this.pass = 0;
        this.tries.clear();
        this.cool.clear();
        this.skipped.clear();
        this.aimed = null;
        this.init = false;
        this.host.say(mc, "Kaktüs inşa başladı: chunk " + (this.x0 >> 4) + "," + (this.z0 >> 4) + ", " + this.floors + " kat");
        return true;
    }

    private List<BlockPos> pending(MinecraftClient mc, int f, int p) {
        List<BlockPos> out = new ArrayList<BlockPos>();
        int cactusPar = (this.first + f) & 1;
        int ay = this.baseY + 1 + 2 * f;
        for (int x = this.x0; x < this.x0 + 16; ++x) {
            for (int z = this.z0; z < this.z0 + 16; ++z) {
                boolean cactusCell = ((x + z) & 1) == cactusPar;
                if (p == 0 && !cactusCell || p >= 1 && cactusCell) {
                    continue;
                }
                BlockPos pos = new BlockPos(x, p == 2 ? ay + 1 : ay, z);
                if (this.skipped.contains(pos)) {
                    continue;
                }
                BlockState s = mc.world.getBlockState(pos);
                Block want = p == 0 ? Blocks.CACTUS : (p == 1 ? Blocks.TRIPWIRE : Blocks.SAND);
                if (s.getBlock() == want || p == 2 && s.isOf(Blocks.RED_SAND)) {
                    continue;
                }
                if (!s.isAir()) {
                    this.skipped.add(pos);
                    continue;
                }
                out.add(pos);
            }
        }
        return out;
    }

    /** Siradaki yerlestirilebilir hucreyi secer. */
    private void pickAim(MinecraftClient mc, List<BlockPos> work, long now, Vec3d eye) {
        this.aimTicks = 0;
        for (BlockPos c : work) {
            Long cd = this.cool.get(c);
            if (cd != null && cd > now || this.skipped.contains(c)) {
                continue;
            }
            BlockHitResult hit = this.support(mc, c, this.tries.getOrDefault(c, 0));
            if (hit == null || eye.distanceTo(hit.getPos()) > REACH) {
                continue;
            }
            this.aimed = c.toImmutable();
            return;
        }
    }

    private void faceAim(MinecraftClient mc, Vec3d eye) {
        BlockHitResult hit = this.support(mc, this.aimed, this.tries.getOrDefault(this.aimed, 0));
        if (hit == null) {
            return;
        }
        Vec3d hv = hit.getPos();
        double ax = hv.x - eye.x;
        double ay = hv.y - eye.y;
        double az = hv.z - eye.z;
        double h = Math.sqrt(ax * ax + az * az);
        float wy = h > 0.5 ? (float)(Math.toDegrees(Math.atan2(az, ax)) - 90.0) : mc.player.getYaw();
        float wp = (float)Math.max(-90.0, Math.min(90.0, -Math.toDegrees(Math.atan2(ay, h))));
        this.turn(mc, wy, wp);
    }

    /** Kamerayi hedefe yumusakca cevirir (ayardaki en yuksek derece/tick, yaklastikca yavaslar). */
    private void turn(MinecraftClient mc, float ty, float tp) {
        int level = AutoFarmConfig.get().cactusTurn;
        float max = level <= 0 ? 0.0f : TURN_STEPS[Math.min(level, TURN_STEPS.length - 1)];
        float cy = mc.player.getYaw();
        float cp = mc.player.getPitch();
        float dy = MathHelper.wrapDegrees(ty - cy);
        float dp = tp - cp;
        if (max > 0.0f) {
            dy = this.step(dy, max);
            dp = this.step(dp, max);
        }
        mc.player.setYaw(cy + dy);
        mc.player.setPitch(cp + dp);
    }

    private float step(float d, float max) {
        float a = Math.abs(d);
        float s = Math.min(max, Math.max(1.5f, a * 0.45f));
        if (a <= s) {
            return d;
        }
        return d < 0.0f ? -s : s;
    }

    private BlockHitResult support(MinecraftClient mc, BlockPos c, int attempt) {
        List<BlockHitResult> opts = new ArrayList<BlockHitResult>();
        for (Direction d : FACES) {
            BlockPos n = c.add(d.getOffsetX(), d.getOffsetY(), d.getOffsetZ());
            BlockState s = mc.world.getBlockState(n);
            if (s.isAir() || !s.getFluidState().isEmpty()) {
                continue;
            }
            Direction side = d.getOpposite();
            Vec3d hp = Vec3d.ofCenter(n).add(side.getOffsetX() * 0.5, side.getOffsetY() * 0.5, side.getOffsetZ() * 0.5);
            opts.add(new BlockHitResult(hp, side, n, false));
        }
        return opts.isEmpty() ? null : opts.get(attempt % opts.size());
    }

    private boolean ensureHand(MinecraftClient mc, Item it) {
        PlayerInventory in = mc.player.getInventory();
        if (in.getStack(in.selectedSlot).isOf(it)) {
            return true;
        }
        for (int i = 0; i < 9; ++i) {
            if (in.getStack(i).isOf(it)) {
                in.setSelectedSlot(i);
                return true;
            }
        }
        for (int i = 9; i < 36; ++i) {
            if (!in.getStack(i).isOf(it)) {
                continue;
            }
            if (this.swapCool <= 0) {
                int hb = -1;
                for (int h = 0; h < 9; ++h) {
                    if (in.getStack(h).isEmpty()) {
                        hb = h;
                        break;
                    }
                }
                if (hb < 0) {
                    hb = in.selectedSlot;
                }
                mc.interactionManager.clickSlot(mc.player.playerScreenHandler.syncId, i, hb, SlotActionType.SWAP, mc.player);
                this.swapCool = 4;
            }
            return false;
        }
        mc.options.forwardKey.setPressed(false);
        if (--this.msgWait <= 0) {
            this.host.say(mc, "Envanterde " + (this.pass == 0 ? "kaktüs" : (this.pass == 1 ? "ip" : "kum")) + " bitti, bekliyorum...");
            this.msgWait = 40;
        }
        return false;
    }
}
