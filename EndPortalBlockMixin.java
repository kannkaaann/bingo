package jp.bingo.bingomap.mixin;

import jp.bingo.bingomap.BingoWorlds;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.EndPortalBlock;
import net.minecraft.world.level.portal.TeleportTransition;

/**
 * End portals inside the bingo worlds lead to the matching bingo End (prep_overworld <-> prep_end,
 * play_overworld <-> play_end) instead of the real End / Overworld.
 */
@Mixin(EndPortalBlock.class)
public abstract class EndPortalBlockMixin {
    private static final ThreadLocal<ServerLevel> bingo$SOURCE = new ThreadLocal<>();

    @Inject(method = "getPortalDestination", at = @At("HEAD"), require = 0)
    private void bingo$captureSource(ServerLevel level, Entity entity, BlockPos pos, CallbackInfoReturnable<TeleportTransition> cir) {
        bingo$SOURCE.set(level);
    }

    @Inject(method = "getPortalDestination", at = @At("RETURN"), require = 0)
    private void bingo$clearSource(ServerLevel level, Entity entity, BlockPos pos, CallbackInfoReturnable<TeleportTransition> cir) {
        bingo$SOURCE.remove();
    }

    /** Leaving our End: make vanilla take the "go back to the overworld" branch. */
    @ModifyVariable(method = "getPortalDestination", at = @At("STORE"), ordinal = 0, require = 0)
    private ResourceKey<Level> bingo$fixKey(ResourceKey<Level> original) {
        ServerLevel source = bingo$SOURCE.get();
        if (source != null && BingoWorlds.isOurEnd(source.dimension())) {
            return Level.OVERWORLD;
        }
        return original;
    }

    @Redirect(
        method = "getPortalDestination",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/server/MinecraftServer;getLevel(Lnet/minecraft/resources/ResourceKey;)Lnet/minecraft/server/level/ServerLevel;"
        ),
        require = 0
    )
    private ServerLevel bingo$remapDestination(MinecraftServer server, ResourceKey<Level> vanillaTarget) {
        ServerLevel source = bingo$SOURCE.get();
        if (source != null) {
            ResourceKey<Level> partner = BingoWorlds.endPartner(source.dimension());
            if (partner != null) {
                return server.getLevel(partner);
            }
        }
        return server.getLevel(vanillaTarget);
    }
}
