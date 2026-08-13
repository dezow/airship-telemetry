package dev.codex.aerotelemetry.mixin;

import dev.codex.aerotelemetry.ForceSnapshotBridge;
import dev.simulated_team.simulated.network.packets.contraption_diagram.DiagramDataPacket;
import foundry.veil.api.network.handler.ClientPacketContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Capture la réponse avant que Simulated ne vérifie si son écran est encore ouvert. */
@Mixin(value = DiagramDataPacket.class, remap = false)
public abstract class DiagramDataPacketMixin {
    @Inject(
        method = "handle(Lfoundry/veil/api/network/handler/ClientPacketContext;)V",
        at = @At("HEAD"),
        remap = false
    )
    private void aeroTelemetry$captureBackgroundPacket(ClientPacketContext context, CallbackInfo callbackInfo) {
        ForceSnapshotBridge.capture((DiagramDataPacket) (Object) this);
    }
}
