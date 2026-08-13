package dev.codex.aerotelemetry;

import net.neoforged.fml.common.Mod;

@Mod(AeroTelemetryClient.MOD_ID)
public final class AeroTelemetryClient {
    public static final String MOD_ID = "aero_telemetry_client";

    public AeroTelemetryClient() {
        // Le mixin client fait tout le travail. Aucun canal réseau n'est ajouté.
    }
}
