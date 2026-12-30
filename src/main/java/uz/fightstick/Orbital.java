package uz.fightstick;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.NbtComponent;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.TntEntity;
import net.minecraft.entity.projectile.FishingBobberEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

/** Orbital strike cannon: Nuke Shot va Stab Shot. */
public final class Orbital {
    private static final String KEY = "orbital";
    private static final int HEIGHT = 60;

    /** Wemmbu'ning to'pi bloklarni buzsinmi? /cannonbreak on|off */
    public static boolean botBreaks = false;

    private static final class Strike {
        ServerWorld world;
        LivingEntity owner;
        Vec3d mark;
        boolean nuke, breaks, waterDone;
        int age, drillY, stopY;
        final List<TntEntity> shells = new ArrayList<>();
    }

    private static final List<Strike> STRIKES = new ArrayList<>();

    public static void register() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registry, environment) -> {
            dispatcher.register(CommandManager.literal("nukeshot")
                    .executes(ctx -> give(ctx.getSource().getPlayerOrThrow(), "nuke", "Nuke Shot")));
            dispatcher.register(CommandManager.literal("stabshot")
                    .executes(ctx -> give(ctx.getSource().getPlayerOrThrow(), "stab", "Stab Shot")));
            dispatcher.register(CommandManager.literal("cannonbreak")
                    .then(CommandManager.literal("on")
                            .executes(ctx -> setBreaks(ctx.getSource().getPlayerOrThrow(), true)))
                    .then(CommandManager.literal("off")
                            .executes(ctx -> setBreaks(ctx.getSource().getPlayerOrThrow(), false))));
        });

        // Qarmoqni qaytarib tortish = o'q uzish
        UseItemCallback.EVENT.register((player, world, hand) -> {
            if (world.isClient() || !(player instanceof ServerPlayerEntity shooter)) return ActionResult.PASS;
            ItemStack stack = player.getStackInHand(hand);
            if (!stack.isOf(Items.FISHING_ROD)) return ActionResult.PASS;
            NbtComponent data = stack.get(DataComponentTypes.CUSTOM_DATA);
            FishingBobberEntity hook = player.fishHook;
            if (data == null || hook == null) return ActionResult.PASS;
            String mode = data.copyNbt().getString(KEY, "");
            if (mode.isEmpty()) return ActionResult.PASS;

            Vec3d mark = new Vec3d(hook.getX(), hook.getY(), hook.getZ());
            hook.discard();
            stack.decrement(1);
            strike((ServerWorld) world, shooter, mark, mode.equals("nuke"), true);
            shooter.sendMessage(Text.literal(mode.equals("nuke") ? "NUKE SHOT!" : "STAB SHOT!"), true);
            return ActionResult.SUCCESS;
        });
    }

    private static int give(ServerPlayerEntity player, String mode, String name) {
        ItemStack rod = new ItemStack(Items.FISHING_ROD);
        NbtCompound nbt = new NbtCompound();
        nbt.putString(KEY, mode);
        rod.set(DataComponentTypes.CUSTOM_DATA, NbtComponent.of(nbt));
        rod.set(DataComponentTypes.CUSTOM_NAME, Text.literal(name));
        player.getInventory().insertStack(rod);
        return 1;
    }

    private static int setBreaks(ServerPlayerEntity player, boolean value) {
        botBreaks = value;
        player.sendMessage(Text.literal("Wemmbu cannon breaks blocks: " + (value ? "ON" : "OFF")), false);
        return 1;
    }

    public static void strike(ServerWorld world, LivingEntity owner, Vec3d mark, boolean nuke, boolean breaks) {
        Strike s = new Strike();
        s.world = world;
        s.owner = owner;
        s.mark = mark;
        s.nuke = nuke;
        s.breaks = breaks;
        s.drillY = (int) Math.floor(mark.y) + 2;
        s.stopY = breaks ? world.getBottomY() : Math.max(world.getBottomY(), s.drillY - 30);
        if (nuke) dropNuke(s);
        else dropStab(s);
        STRIKES.add(s);
        world.playSound(null, BlockPos.ofFloored(mark), SoundEvents.ENTITY_TNT_PRIMED,
                owner.getSoundCategory(), 4f, 0.6f);
    }

    /** Konsentrik halqalar, ikki qavat: jami 182 ta TNT. */
    private static void dropNuke(Strike s) {
        for (int layer = 0; layer < 2; layer++) {
            shell(s, s.mark.x, s.mark.y + HEIGHT + layer * 3, s.mark.z, 72 + layer);
            for (int ring = 1; ring <= 5; ring++) {
                int count = ring * 6;
                double radius = ring * 4;
                for (int i = 0; i < count; i++) {
                    double angle = (i + layer * 0.5) * Math.PI * 2 / count;
                    shell(s, s.mark.x + Math.cos(angle) * radius, s.mark.y + HEIGHT + layer * 3,
                            s.mark.z + Math.sin(angle) * radius, 72 + ring + layer);
                }
            }
        }
    }

    private static void dropStab(Strike s) {
        for (int i = 0; i < 12; i++) {
            shell(s, s.mark.x, s.mark.y + 50 + i * 2, s.mark.z, 200);
        }
    }

    private static void shell(Strike s, double x, double y, double z, int fuse) {
        TntEntity tnt = new TntEntity(s.world, x, y, z, s.owner);
        tnt.setVelocity(Vec3d.ZERO);
        tnt.setFuse(fuse);
        s.world.spawnEntity(tnt);
        s.shells.add(tnt);
    }

    public static void tick(MinecraftServer server) {
        Iterator<Strike> it = STRIKES.iterator();
        while (it.hasNext()) {
            Strike s = it.next();
            s.age++;
            if (s.nuke ? tickNuke(s) : tickStab(s)) it.remove();
        }
    }

    private static boolean tickNuke(Strike s) {
        // Bloklar buzilmaydigan rejim: TNT portlashidan oldin zararsiz portlashga almashtiriladi
        if (!s.breaks) {
            for (TntEntity tnt : s.shells) {
                if (!tnt.isRemoved() && tnt.getFuse() <= 1) {
                    double x = tnt.getX(), y = tnt.getY(), z = tnt.getZ();
                    tnt.discard();
                    s.world.createExplosion(s.owner, x, y, z, 4f, World.ExplosionSourceType.NONE);
                }
            }
        }
        if (s.age < 85) return false;
        if (s.breaks && !s.waterDone) {
            drain(s);
            s.waterDone = true;
        }
        return true;
    }

    /** Krater atrofidagi suvni yo'qotadi (TNT suvni yo'qotmaydi). */
    private static void drain(Strike s) {
        BlockPos center = BlockPos.ofFloored(s.mark);
        for (BlockPos pos : BlockPos.iterate(center.add(-22, -8, -22), center.add(22, 8, 22))) {
            if (s.world.getBlockState(pos).isOf(Blocks.WATER)) {
                s.world.setBlockState(pos, Blocks.AIR.getDefaultState(), Block.NOTIFY_LISTENERS);
            }
        }
    }

    /** Ustun tushib bo'lgach, pastga qarab har tikda 3 qavat teshadi. */
    private static boolean tickStab(Strike s) {
        if (s.age < 65) return false;
        for (TntEntity tnt : s.shells) tnt.discard();
        s.shells.clear();

        BlockPos center = BlockPos.ofFloored(s.mark);
        for (int layer = 0; layer < 3 && s.drillY >= s.stopY; layer++, s.drillY--) {
            if (!s.breaks) continue;
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    if (dx * dx + dz * dz > 6) continue;
                    BlockPos pos = new BlockPos(center.getX() + dx, s.drillY, center.getZ() + dz);
                    BlockState state = s.world.getBlockState(pos);
                    if (state.isAir() || state.getHardness(s.world, pos) < 0) continue; // bedrock qoladi
                    s.world.setBlockState(pos, Blocks.AIR.getDefaultState(), Block.NOTIFY_LISTENERS);
                }
            }
        }
        s.world.createExplosion(s.owner, s.mark.x, s.drillY + 1.5, s.mark.z, 4f, World.ExplosionSourceType.NONE);
        return s.drillY < s.stopY;
    }

    public static void clear() {
        for (Strike s : STRIKES) {
            for (TntEntity tnt : s.shells) tnt.discard();
        }
        STRIKES.clear();
    }
}
