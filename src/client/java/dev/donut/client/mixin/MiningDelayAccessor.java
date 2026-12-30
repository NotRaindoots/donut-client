package dev.donut.client.mixin;

import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Read the normal held-attack cooldown. Only vanilla updates it. */
@Mixin(MultiPlayerGameMode.class)
public interface MiningDelayAccessor {
    @Accessor("destroyDelay") int donut$destroyDelay();
}
