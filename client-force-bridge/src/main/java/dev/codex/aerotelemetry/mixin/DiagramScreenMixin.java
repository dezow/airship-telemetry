package dev.codex.aerotelemetry.mixin;

import dev.codex.aerotelemetry.ForceSnapshotBridge;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import dev.simulated_team.simulated.content.entities.diagram.DiagramEntity;
import dev.simulated_team.simulated.content.entities.diagram.screen.DiagramScreen;
import dev.simulated_team.simulated.network.packets.contraption_diagram.DiagramDataPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = DiagramScreen.class, remap = false)
public abstract class DiagramScreenMixin {
    @Inject(method = "<init>", at = @At("RETURN"), remap = false)
    private void aeroTelemetry$selectDiagramSubLevel(DiagramEntity diagram, ClientSubLevel subLevel, CallbackInfo callbackInfo) {
        ForceSnapshotBridge.selectSubLevel(subLevel.getUniqueId());
    }

    @Inject(method = "updateData", at = @At("TAIL"), remap = false)
    private void aeroTelemetry$captureDiagramPacket(DiagramDataPacket packet, CallbackInfo callbackInfo) {
        ForceSnapshotBridge.capture(packet);
    }
}
