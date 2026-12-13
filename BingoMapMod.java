package jp.bingo.bingomap;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.MapItem;
import net.minecraft.world.item.SpawnEggItem;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;

/**
 * Commands (called by the data pack):
 *   /bingomap render <name> <origCorner> <blankCorner>   draw the card onto the map called <name>
 *   /bingomap give <players> <name>                      give the player that map
 *   /bingomap wipe <players>                             clear the players' ender chests
 *   /bingomap frame <pos> <roles>                        spawn a south-facing invulnerable item frame (roles joined by +)
 *   /bingomap diag                                       print item-frame diagnostics around the executor
 *   /bingomap dim border <prep|play> <on|off>             4000x4000 border + barrier walls on the axes
 *   /bingomap mark <players>                             tag all carried items as creative-origin
 *   /bingomap purge <players>                            remove elytras / spawn eggs
 *   /bingomap dim open|close <prep|play>                 create / delete the same-seed temporary worlds
 * Corner = block position of the top-left (west / top) item frame of a 5x5 wall facing south.
 */
public class BingoMapMod implements ModInitializer {
    public static volatile IconLoader ICON_LOADER = null;
    private static final Map<String, MapId> MAPS = new HashMap<>();

    @Override
    public void onInitialize() {
        org.slf4j.LoggerFactory.getLogger("bingomap").info("bingomap 2.2.0 (code 220) loaded");
        ServerTickEvents.END_SERVER_TICK.register(BingoBarriers::tick);
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
            dispatcher.register(Commands.literal("bingomap")
                .then(Commands.literal("render")
                    .then(Commands.argument("name", StringArgumentType.word())
                        .then(Commands.argument("orig", BlockPosArgument.blockPos())
                            .then(Commands.argument("blank", BlockPosArgument.blockPos())
                                .executes(BingoMapMod::render)))))
                .then(Commands.literal("give")
                    .then(Commands.argument("targets", EntityArgument.players())
                        .then(Commands.argument("name", StringArgumentType.word())
                            .executes(BingoMapMod::give))))
                .then(Commands.literal("frame")
                    .then(Commands.argument("pos", BlockPosArgument.blockPos())
                        .then(Commands.argument("roles", StringArgumentType.word())
                            .executes(BingoMapMod::frame)
                            .then(Commands.argument("k", IntegerArgumentType.integer(0, 99))
                                .then(Commands.argument("n", IntegerArgumentType.integer(0, 99))
                                    .executes(BingoMapMod::frame))))))
                .then(Commands.literal("diag")
                    .executes(BingoMapMod::diag))
                .then(Commands.literal("seed")
                    .then(Commands.literal("new").executes(ctx -> {
                        BingoWorlds.newSeed();
                        return 1;
                    }))
                    .then(Commands.literal("show").executes(ctx -> {
                        long seed = BingoWorlds.currentSeed(ctx.getSource().getServer());
                        ctx.getSource().sendSuccess(() -> Component.literal("[bingomap] seed for the next game: " + seed), false);
                        return 1;
                    })))
                .then(Commands.literal("worlds")
                    .executes(ctx -> {
                        int n = 0;
                        for (var key : ctx.getSource().getServer().levelKeys()) {
                            String k = String.valueOf(key);
                            if (k.contains("bingo")) {
                                ctx.getSource().sendSuccess(() -> Component.literal("[worlds] " + k), false);
                                n++;
                            }
                        }
                        final int count = n;
                        ctx.getSource().sendSuccess(() -> Component.literal("[worlds] bingo worlds loaded: " + count), false);
                        return count;
                    }))
                .then(Commands.literal("cells")
                    .executes(BingoMapMod::cells))
                .then(Commands.literal("dim")
                    .then(Commands.literal("open")
                        .then(Commands.argument("kind", StringArgumentType.word())
                            .executes(ctx -> dim(ctx, true))))
                    .then(Commands.literal("close")
                        .then(Commands.argument("kind", StringArgumentType.word())
                            .executes(ctx -> dim(ctx, false))))
                    .then(Commands.literal("border")
                        .then(Commands.argument("kind", StringArgumentType.word())
                            .then(Commands.literal("on").executes(ctx -> border(ctx, true)))
                            .then(Commands.literal("off").executes(ctx -> border(ctx, false))))))
                .then(Commands.literal("version")
                    .executes(ctx -> 220)) // version code: 2.2.0 -> 220 (same number as the data pack)
                .then(Commands.literal("mark")
                    .then(Commands.argument("targets", EntityArgument.players())
                        .executes(BingoMapMod::mark)))
                .then(Commands.literal("purge")
                    .then(Commands.argument("targets", EntityArgument.players())
                        .executes(BingoMapMod::purge)))
                .then(Commands.literal("wipe")
                    .then(Commands.argument("targets", EntityArgument.players())
                        .executes(BingoMapMod::wipe)))));
    }

    /** Spawns an invulnerable south-facing item frame the vanilla way (like placing it by hand). */
    private static int frame(CommandContext<CommandSourceStack> ctx) {
        BlockPos pos = BlockPosArgument.getBlockPos(ctx, "pos");
        String roles = StringArgumentType.getString(ctx, "roles");
        ServerLevel level = ctx.getSource().getLevel();
        ItemFrame frame = new ItemFrame(level, pos, Direction.SOUTH);
        frame.setInvulnerable(true);
        frame.addTag("bingo.frame");
        try {
            // exact identification of the card cell: tags bingo.k<base> and bingo.n<cell>
            frame.addTag("bingo.k" + IntegerArgumentType.getInteger(ctx, "k"));
            frame.addTag("bingo.n" + IntegerArgumentType.getInteger(ctx, "n"));
        } catch (IllegalArgumentException ignored) {
            // called without k / n
        }
        for (String r : roles.split("\\+")) {
            if (!r.isEmpty()) frame.addTag("bingo." + r);
        }
        level.addFreshEntity(frame);
        return 1;
    }

    /** Lists the bingo frames (cell tag, position, item) within 20 blocks, ordered by cell number. */
    private static int cells(CommandContext<CommandSourceStack> ctx) {
        ServerLevel level = ctx.getSource().getLevel();
        BlockPos c = BlockPos.containing(ctx.getSource().getPosition());
        List<ItemFrame> list = new java.util.ArrayList<>(level.getEntitiesOfClass(ItemFrame.class, new AABB(c).inflate(20)));
        list.sort(java.util.Comparator.comparingInt((ItemFrame f) -> cellOf(f, "bingo.k")).thenComparingInt(f -> cellOf(f, "bingo.n")));
        for (ItemFrame f : list) {
            String item = f.getItem().isEmpty() ? "-" : String.valueOf(net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(f.getItem().getItem()));
            boolean orig = f.getTags().contains("bingo.orig");
            String line = "[cells] " + (orig ? "orig" : "fill") + " k=" + cellOf(f, "bingo.k") + " n=" + cellOf(f, "bingo.n")
                + " pos=" + f.blockPosition().toShortString() + " item=" + item;
            ctx.getSource().sendSuccess(() -> Component.literal(line), false);
        }
        return list.size();
    }

    private static int cellOf(ItemFrame f, String prefix) {
        for (String t : f.getTags()) {
            if (t.startsWith(prefix)) {
                try { return Integer.parseInt(t.substring(prefix.length())); } catch (NumberFormatException ignored) { }
            }
        }
        return -1;
    }

    /** Prints info about item frames within 16 blocks, to find out why frames pop off. */
    private static int diag(CommandContext<CommandSourceStack> ctx) {
        ServerLevel level = ctx.getSource().getLevel();
        BlockPos c = BlockPos.containing(ctx.getSource().getPosition());
        List<ItemFrame> list = level.getEntitiesOfClass(ItemFrame.class, new AABB(c).inflate(16));
        ctx.getSource().sendSuccess(() -> Component.literal("[diag] dim=" + level.dimension() + " frames=" + list.size()), false);
        BingoWorlds.DIAG = true;
        try {
            int n = 0;
            for (ItemFrame f : list) {
                if (n++ >= 6) break;
                Direction d = f.getDirection();
                BlockPos fp = f.blockPosition();
                BlockPos support = fp.relative(d.getOpposite());
                String line = "[diag] pos=" + fp.toShortString() + " dir=" + d
                    + " supportSolid=" + level.getBlockState(support).isSolid()
                    + " noCollision=" + level.noCollision(f)
                    + " survives=" + f.survives()
                    + " invulnerable=" + f.isInvulnerable()
                    + " tags=" + f.getTags();
                ctx.getSource().sendSuccess(() -> Component.literal(line), false);
            }
        } finally {
            BingoWorlds.DIAG = false;
        }
        return list.size();
    }

    private static int border(CommandContext<CommandSourceStack> ctx, boolean on) {
        String kind = StringArgumentType.getString(ctx, "kind");
        if (!kind.equals("prep") && !kind.equals("play")) {
            ctx.getSource().sendFailure(Component.literal("kind must be prep or play"));
            return 0;
        }
        BingoWorlds.setBorder(ctx.getSource().getServer(), kind, on);
        return 1;
    }

    /** Marks every item in the players' inventories as "creative origin" (custom_data.bingo_creative). */
    private static int mark(CommandContext<CommandSourceStack> ctx) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        int n = 0;
        for (ServerPlayer p : EntityArgument.getPlayers(ctx, "targets")) {
            Inventory inv = p.getInventory();
            for (int i = 0; i < inv.getContainerSize(); i++) {
                ItemStack st = inv.getItem(i);
                if (st.isEmpty()) continue;
                CustomData existing = st.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY);
                if (existing.contains("bingo_creative")) continue;
                CompoundTag tag = existing.copyTag();
                tag.putBoolean("bingo_creative", true);
                st.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
                n++;
            }
        }
        return n;
    }

    /** Removes elytras and spawn eggs from the players' inventories (special rule: creative window). */
    private static int purge(CommandContext<CommandSourceStack> ctx) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        int n = 0;
        for (ServerPlayer p : EntityArgument.getPlayers(ctx, "targets")) {
            Inventory inv = p.getInventory();
            for (int i = 0; i < inv.getContainerSize(); i++) {
                ItemStack st = inv.getItem(i);
                if (!st.isEmpty() && (st.is(Items.ELYTRA) || st.getItem() instanceof SpawnEggItem)) {
                    inv.setItem(i, ItemStack.EMPTY);
                    n++;
                }
            }
        }
        return n;
    }

    private static int dim(CommandContext<CommandSourceStack> ctx, boolean open) {
        String kind = StringArgumentType.getString(ctx, "kind");
        if (!kind.equals("prep") && !kind.equals("play")) {
            ctx.getSource().sendFailure(Component.literal("kind must be prep or play"));
            return 0;
        }
        if (open) {
            BingoWorlds.open(ctx.getSource().getServer(), kind);
        } else {
            BingoWorlds.close(ctx.getSource().getServer(), kind);
        }
        return 1;
    }

    private static MapItemSavedData dataFor(ServerLevel level, String name) {
        MapId id = MAPS.get(name);
        MapItemSavedData data = id == null ? null : level.getMapData(id);
        if (data == null) {
            ItemStack stack = MapItem.create(level, 0, 0, (byte) 0, false, false);
            id = stack.get(DataComponents.MAP_ID);
            MAPS.put(name, id);
            data = level.getMapData(id);
        }
        return data;
    }

    private static int render(CommandContext<CommandSourceStack> ctx) {
        String name = StringArgumentType.getString(ctx, "name");
        BlockPos orig = BlockPosArgument.getBlockPos(ctx, "orig");
        BlockPos blank = BlockPosArgument.getBlockPos(ctx, "blank");
        ServerLevel level = ctx.getSource().getLevel();
        MapItemSavedData data = dataFor(ctx.getSource().getServer().overworld(), name);
        CardRenderer.render(level, data, orig, blank);
        return 1;
    }

    private static int give(CommandContext<CommandSourceStack> ctx) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        String name = StringArgumentType.getString(ctx, "name");
        ServerLevel level = ctx.getSource().getServer().overworld();
        dataFor(level, name); // make sure it exists
        MapId id = MAPS.get(name);
        int n = 0;
        for (ServerPlayer p : EntityArgument.getPlayers(ctx, "targets")) {
            ItemStack stack = new ItemStack(Items.FILLED_MAP);
            stack.set(DataComponents.MAP_ID, id);
            stack.set(DataComponents.CUSTOM_NAME, Component.literal("ビンゴカード").withStyle(ChatFormatting.GOLD));
            if (!p.getInventory().add(stack)) {
                p.drop(stack, false);
            }
            n++;
        }
        return n;
    }

    private static int wipe(CommandContext<CommandSourceStack> ctx) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        int n = 0;
        for (ServerPlayer p : EntityArgument.getPlayers(ctx, "targets")) {
            p.getEnderChestInventory().clearContent();
            n++;
        }
        return n;
    }
}
