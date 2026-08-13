package dev.codex.aerotelemetry.mixin;

import dev.codex.aerotelemetry.ForceSnapshotBridge;
import dev.codex.aerotelemetry.EnvironmentSnapshotBridge;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = Minecraft.class, remap = false)
public abstract class MinecraftMixin {
    @Inject(method = "tick", at = @At("TAIL"), remap = false)
    private void aeroTelemetry$refreshDiagramInBackground(CallbackInfo callbackInfo) {
        ForceSnapshotBridge.clientTick((Minecraft) (Object) this);
        EnvironmentSnapshotBridge.clientTick((Minecraft) (Object) this);
    }
}
