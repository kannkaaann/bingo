package jp.bingo.bingomap;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import net.minecraft.world.level.dimension.end.EndDragonFight;
import xyz.nucleoid.fantasy.Fantasy;
import xyz.nucleoid.fantasy.RuntimeWorldConfig;
import xyz.nucleoid.fantasy.RuntimeWorldHandle;

/**
 * Creates / deletes the temporary, same-seed worlds:
 *   bingo:prep_overworld, bingo:prep_nether   (preparation phase)
 *   bingo:play_overworld, bingo:play_nether   (bingo phase)
 * They copy the main overworld / nether generator and seed, so terrain, structures and
 * chest loot are identical to the main world's pristine state.
 */
public final class BingoWorlds {
    private static final Map<String, List<RuntimeWorldHandle>> OPEN = new HashMap<>();
    /** Seed for the next games' temporary worlds. null = use the main world's seed. */
    private static volatile Long seedOverride = null;

    /** true while /bingomap diag runs, so it can report the real (un-patched) survival check. */
    public static volatile boolean DIAG = false;

    private BingoWorlds() {}

    public static ResourceKey<Level> key(String path) {
        return ResourceKey.create(Registries.DIMENSION, Identifier.fromNamespaceAndPath("bingo", path));
    }

    /** Overworld <-> Nether partner of a dimension created here, or null if it is not one of ours. */
    public static ResourceKey<Level> partner(ResourceKey<Level> dim) {
        if (dim == null) return null;
        for (String kind : new String[] {"prep", "play"}) {
            if (dim.equals(key(kind + "_overworld"))) return key(kind + "_nether");
            if (dim.equals(key(kind + "_nether"))) return key(kind + "_overworld");
        }
        return null;
    }

    /** Overworld <-> End partner (used by the End portal), or null if it is not one of ours. */
    public static ResourceKey<Level> endPartner(ResourceKey<Level> dim) {
        if (dim == null) return null;
        for (String kind : new String[] {"prep", "play"}) {
            if (dim.equals(key(kind + "_overworld"))) return key(kind + "_end");
            if (dim.equals(key(kind + "_end"))) return key(kind + "_overworld");
        }
        return null;
    }

    public static boolean isOurEnd(ResourceKey<Level> dim) {
        return dim != null && (dim.equals(key("prep_end")) || dim.equals(key("play_end")));
    }

    public static boolean isOurs(ResourceKey<Level> dim) {
        return partner(dim) != null || isOurEnd(dim);
    }

    public static long currentSeed(MinecraftServer server) {
        Long o = seedOverride;
        return o != null ? o : server.overworld().getSeed();
    }

    /** Picks a brand-new random seed for the following game (prep and play worlds of one game share it). */
    public static synchronized long newSeed() {
        long v = new java.util.Random().nextLong();
        seedOverride = v;
        return v;
    }

    public static synchronized void open(MinecraftServer server, String kind) {
        close(server, kind);
        Fantasy fantasy = Fantasy.get(server);
        ServerLevel overworld = server.overworld();
        long seed = currentSeed(server);
        List<RuntimeWorldHandle> list = new ArrayList<>();

        RuntimeWorldConfig owCfg = new RuntimeWorldConfig()
            .setDimensionType(BuiltinDimensionTypes.OVERWORLD)
            .setGenerator(overworld.getChunkSource().getGenerator())
            .setSeed(seed)
            .setShouldTickTime(true)
            .setMirrorOverworldGameRules(true);
        list.add(fantasy.openTemporaryWorld(Identifier.fromNamespaceAndPath("bingo", kind + "_overworld"), owCfg));

        ServerLevel nether = server.getLevel(Level.NETHER);
        if (nether != null) {
            RuntimeWorldConfig neCfg = new RuntimeWorldConfig()
                .setDimensionType(BuiltinDimensionTypes.NETHER)
                .setGenerator(nether.getChunkSource().getGenerator())
                .setSeed(seed)
                .setShouldTickTime(true)
                .setMirrorOverworldGameRules(true);
            list.add(fantasy.openTemporaryWorld(Identifier.fromNamespaceAndPath("bingo", kind + "_nether"), neCfg));
        }

        ServerLevel end = server.getLevel(Level.END);
        if (end != null) {
            // The dragon fight state is stored globally in the world data: reset it so that every
            // temporary End starts with a living Ender Dragon (also after it was killed in the prep phase).
            server.getWorldData().setEndDragonFightData(EndDragonFight.Data.DEFAULT);
            RuntimeWorldConfig endCfg = new RuntimeWorldConfig()
                .setDimensionType(BuiltinDimensionTypes.END)
                .setGenerator(end.getChunkSource().getGenerator())
                .setSeed(seed)
                .setShouldTickTime(false)
                .setMirrorOverworldGameRules(true);
            list.add(fantasy.openTemporaryWorld(Identifier.fromNamespaceAndPath("bingo", kind + "_end"), endCfg));
        }
        OPEN.put(kind, list);
    }

    /** Border mode for <kind>_overworld: 4000x4000 border centred on 0,0 + barrier walls on the axes. */
    public static synchronized void setBorder(MinecraftServer server, String kind, boolean on) {
        ServerLevel level = server.getLevel(key(kind + "_overworld"));
        if (level != null) {
            WorldBorder b = level.getWorldBorder();
            if (on) {
                b.setCenter(0.0, 0.0);
                b.setSize(4000.0);
            } else {
                b.setSize(5.9999968E7);
            }
        }
        BingoBarriers.enable(kind, on);
    }

    public static synchronized void close(MinecraftServer server, String kind) {
        BingoBarriers.enable(kind, false);
        List<RuntimeWorldHandle> list = OPEN.remove(kind);
        if (list == null) return;
        for (RuntimeWorldHandle h : list) {
            try {
                h.delete();
            } catch (Throwable t) {
                t.printStackTrace();
            }
        }
    }
}
