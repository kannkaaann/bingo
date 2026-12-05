package jp.bingo.bingomap;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * "World border" mode: builds barrier-block walls (min height to max height) along x = -1..0 and z = -1..0,
 * which splits the +-2000 square into four sealed quadrants. Walls are placed chunk by chunk as players
 * approach, so no huge fill or chunk forcing is needed.
 */
final class BingoBarriers {
    private static final Set<String> ACTIVE = ConcurrentHashMap.newKeySet();
    private static final Map<String, Set<Long>> DONE = new HashMap<>();
    private static final int MIN_Y = -64;
    private static final int MAX_Y = 319;

    private BingoBarriers() {}

    static void enable(String kind, boolean on) {
        if (on) ACTIVE.add(kind); else ACTIVE.remove(kind);
        DONE.remove(kind);
    }

    static void tick(MinecraftServer server) {
        if (ACTIVE.isEmpty()) return;
        for (String kind : ACTIVE) {
            ServerLevel level = server.getLevel(BingoWorlds.key(kind + "_overworld"));
            if (level == null) continue;
            Set<Long> done = DONE.computeIfAbsent(kind, k -> new HashSet<>());
            int budget = 2; // chunks per tick
            for (ServerPlayer p : level.players()) {
                int pcx = p.blockPosition().getX() >> 4;
                int pcz = p.blockPosition().getZ() >> 4;
                for (int dx = -6; dx <= 6 && budget > 0; dx++) {
                    for (int dz = -6; dz <= 6 && budget > 0; dz++) {
                        int cx = pcx + dx, cz = pcz + dz;
                        if (cx < -125 || cx > 124 || cz < -125 || cz > 124) continue; // inside +-2000
                        boolean onLine = cx == -1 || cx == 0 || cz == -1 || cz == 0;
                        if (!onLine) continue;
                        long key = ChunkPos.asLong(cx, cz);
                        if (done.contains(key)) continue;
                        if (level.getChunkSource().getChunkNow(cx, cz) == null) continue;
                        fill(level, cx, cz);
                        done.add(key);
                        budget--;
                    }
                }
            }
        }
    }

    private static void fill(ServerLevel level, int cx, int cz) {
        BlockState barrier = Blocks.BARRIER.defaultBlockState();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int lx = 0; lx < 16; lx++) {
            for (int lz = 0; lz < 16; lz++) {
                int x = (cx << 4) + lx;
                int z = (cz << 4) + lz;
                boolean wall = x == -1 || x == 0 || z == -1 || z == 0;
                if (!wall) continue;
                for (int y = MIN_Y; y <= MAX_Y; y++) {
                    pos.set(x, y, z);
                    level.setBlock(pos, barrier, 18);
                }
            }
        }
    }
}
