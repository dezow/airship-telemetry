package dev.codex.aerotelemetry;

import java.time.Instant;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.player.Player;

/**
 * Capture client légère du décor dynamique déjà chargé par Minecraft.
 *
 * <p>Cette classe ne référence volontairement aucune classe interne de
 * JourneyMap. Elle s'exécute uniquement après le tick client, lorsque le monde
 * existe, et ne demande ni chunk ni entité supplémentaire au serveur.</p>
 */
public final class EnvironmentSnapshotBridge {
    private static final int CAPTURE_INTERVAL_TICKS = 20;
    private static final int MAX_ENTITIES = 96;
    private static final double MAX_HORIZONTAL_DISTANCE = 256.0;

    private static volatile String latestEntitiesJson =
        "{\"captured_at\":null,\"source\":\"waiting_for_world\",\"entities\":[]}";
    private static int ticksUntilCapture;

    private EnvironmentSnapshotBridge() {
    }

    public static void clientTick(Minecraft client) {
        if (client.level == null || client.player == null) {
            ticksUntilCapture = 0;
            latestEntitiesJson =
                "{\"captured_at\":null,\"source\":\"waiting_for_world\",\"entities\":[]}";
            return;
        }
        if (++ticksUntilCapture < CAPTURE_INTERVAL_TICKS) {
            return;
        }
        ticksUntilCapture = 0;
        try {
            latestEntitiesJson = capture(client);
        } catch (Throwable ignored) {
            // Une métrique optionnelle ne doit jamais affecter la partie.
        }
    }

    public static String getLatestEntitiesJson() {
        return latestEntitiesJson;
    }

    private static String capture(Minecraft client) {
        double centerX = client.player.getX();
        double centerZ = client.player.getZ();
        double maximumDistanceSquared = MAX_HORIZONTAL_DISTANCE * MAX_HORIZONTAL_DISTANCE;
        int included = 0;
        int observed = 0;
        StringBuilder json = new StringBuilder(4096);
        json.append('{');
        property(json, "captured_at", Instant.now().toString()).append(',');
        property(json, "source", "minecraft_loaded_entities").append(',');
        json.append("\"entities\":[");

        for (Entity entity : client.level.entitiesForRendering()) {
            observed++;
            if (included >= MAX_ENTITIES || entity instanceof Player || entity.isRemoved()) {
                continue;
            }
            double dx = entity.getX() - centerX;
            double dz = entity.getZ() - centerZ;
            if (dx * dx + dz * dz > maximumDistanceSquared) {
                continue;
            }
            String category = category(entity);
            if (category == null) {
                continue;
            }
            if (included > 0) json.append(',');
            EntityType<?> type = entity.getType();
            json.append('{');
            property(json, "type", type.getDescriptionId()).append(',');
            property(json, "category", category).append(',');
            json.append("\"x\":").append(finite(entity.getX())).append(',');
            json.append("\"y\":").append(finite(entity.getY())).append(',');
            json.append("\"z\":").append(finite(entity.getZ()));
            json.append('}');
            included++;
        }

        json.append("],\"observed_count\":").append(observed).append(',');
        json.append("\"included_count\":").append(included).append(',');
        json.append("\"interval_ticks\":").append(CAPTURE_INTERVAL_TICKS);
        return json.append('}').toString();
    }

    private static String category(Entity entity) {
        if (entity instanceof AbstractVillager) {
            return "villageois";
        }
        MobCategory category = entity.getType().getCategory();
        return switch (category) {
            case MONSTER -> "hostile";
            case AMBIENT -> "ambiance";
            case CREATURE, WATER_CREATURE, WATER_AMBIENT, AXOLOTLS, UNDERGROUND_WATER_CREATURE -> "animal";
            default -> null;
        };
    }

    private static String finite(double value) {
        return Double.isFinite(value) ? Double.toString(value) : "null";
    }

    private static StringBuilder property(StringBuilder json, String name, String value) {
        return json.append('"').append(name).append("\":\"").append(escape(value)).append('"');
    }

    private static String escape(String value) {
        StringBuilder escaped = new StringBuilder(value.length() + 8);
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            switch (character) {
                case '"' -> escaped.append("\\\"");
                case '\\' -> escaped.append("\\\\");
                case '\n' -> escaped.append("\\n");
                case '\r' -> escaped.append("\\r");
                case '\t' -> escaped.append("\\t");
                default -> {
                    if (character < 0x20) escaped.append(String.format("\\u%04x", (int) character));
                    else escaped.append(character);
                }
            }
        }
        return escaped.toString();
    }
}
