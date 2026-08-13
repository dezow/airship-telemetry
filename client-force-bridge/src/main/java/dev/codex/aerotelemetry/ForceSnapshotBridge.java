package dev.codex.aerotelemetry;

import dev.ryanhcode.sable.api.physics.force.ForceGroup;
import dev.ryanhcode.sable.api.physics.force.QueuedForceGroup.PointForce;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import dev.ryanhcode.sable.sublevel.SubLevel;
import dev.simulated_team.simulated.content.entities.diagram.screen.DiagramScreen;
import dev.simulated_team.simulated.network.packets.contraption_diagram.DiagramDataPacket;
import dev.simulated_team.simulated.network.packets.contraption_diagram.RequestDiagramDataPacket;
import foundry.veil.api.network.VeilPacketManager;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;

/**
 * Pont client entre les diagrammes Simulated et KubeJS.
 *
 * <p>Deux sous-structures peuvent être sélectionnées en ouvrant successivement
 * leur diagramme. Le pont les interroge ensuite une par une afin que chaque
 * réponse, qui ne contient pas son UUID d'origine, reste attribuée au bon
 * sous-monde.</p>
 */
public final class ForceSnapshotBridge {
    private static final int MAX_COMPONENTS = 2;
    private static final List<UUID> targets = new ArrayList<>(MAX_COMPONENTS);
    private static final Map<UUID, Snapshot> snapshots = new LinkedHashMap<>();
    private static UUID openSubLevel;
    private static UUID pendingSubLevel;
    private static int ticksUntilRequest;
    private static int pendingTicks;
    private static int nextTarget;

    private record Snapshot(DiagramDataPacket packet, Instant capturedAt, String captureMode) {
    }

    private ForceSnapshotBridge() {
    }

    public static synchronized void capture(DiagramDataPacket packet) {
        try {
            Minecraft client = Minecraft.getInstance();
            boolean screenOpen = client.screen instanceof DiagramScreen;
            UUID target = screenOpen ? openSubLevel : pendingSubLevel;
            if (target == null && !targets.isEmpty()) {
                target = targets.get(targets.size() - 1);
            }
            if (target == null) {
                return;
            }
            snapshots.put(target, new Snapshot(
                packet,
                Instant.now(),
                screenOpen ? "screen_open" : "background_refresh"
            ));
            if (target.equals(pendingSubLevel)) {
                pendingSubLevel = null;
                pendingTicks = 0;
            }
        } catch (Throwable ignored) {
            // La télémétrie optionnelle ne doit jamais rendre le jeu instable.
        }
    }

    public static synchronized void selectSubLevel(UUID subLevelId) {
        openSubLevel = subLevelId;
        pendingSubLevel = null;
        pendingTicks = 0;
        ticksUntilRequest = 0;
        if (!targets.contains(subLevelId)) {
            if (targets.size() == MAX_COMPONENTS) {
                UUID removed = targets.remove(0);
                snapshots.remove(removed);
            }
            targets.add(subLevelId);
        }
    }

    public static synchronized void clientTick(Minecraft client) {
        if (client.level == null || client.player == null) {
            clear();
            return;
        }
        if (client.screen instanceof DiagramScreen) {
            ticksUntilRequest = 0;
            return;
        }
        openSubLevel = null;
        removeUnavailableTargets(client);
        if (targets.isEmpty()) {
            return;
        }

        if (pendingSubLevel != null) {
            pendingTicks++;
            if (pendingTicks <= 100) {
                return;
            }
            // Une réponse perdue ne doit pas bloquer indéfiniment l'autre composant.
            pendingSubLevel = null;
            pendingTicks = 0;
        }

        ticksUntilRequest++;
        if (ticksUntilRequest <= 20) {
            return;
        }
        ticksUntilRequest = 0;

        nextTarget %= targets.size();
        UUID targetId = targets.get(nextTarget);
        nextTarget = (nextTarget + 1) % targets.size();
        SubLevel target = SubLevelContainer.getContainer(client.level).getSubLevel(targetId);
        if (target == null || target.isRemoved()) {
            return;
        }
        try {
            pendingSubLevel = targetId;
            pendingTicks = 0;
            VeilPacketManager.server().sendPacket(new RequestDiagramDataPacket(targetId));
        } catch (Throwable ignored) {
            pendingSubLevel = null;
        }
    }

    public static synchronized String getLatestSnapshotJson() {
        if (snapshots.isEmpty()) {
            return null;
        }
        try {
            List<Map.Entry<UUID, Snapshot>> available = targets.stream()
                .filter(snapshots::containsKey)
                .map(id -> Map.entry(id, snapshots.get(id)))
                .toList();
            if (available.isEmpty()) {
                return null;
            }

            Snapshot latest = available.stream()
                .map(Map.Entry::getValue)
                .max((a, b) -> a.capturedAt().compareTo(b.capturedAt()))
                .orElseThrow();
            double totalMass = available.stream().mapToDouble(entry -> entry.getValue().packet().mass()).sum();

            StringBuilder json = new StringBuilder(8192);
            json.append('{');
            property(json, "captured_at", latest.capturedAt().toString()).append(',');
            property(json, "capture_mode", latest.captureMode()).append(',');
            json.append("\"component_count\":").append(available.size()).append(',');
            json.append("\"components_complete\":").append(available.size() == MAX_COMPONENTS).append(',');
            json.append("\"mass_kg\":").append(finite(totalMass)).append(',');
            json.append("\"force_groups\":[");
            boolean firstGroup = true;
            for (Map.Entry<UUID, Snapshot> entry : available) {
                String label = componentLabel(entry.getKey());
                for (Map.Entry<ForceGroup, List<PointForce>> group : entry.getValue().packet().forces().entrySet()) {
                    if (!firstGroup) json.append(',');
                    firstGroup = false;
                    appendForceGroup(json, entry.getKey(), label, group);
                }
            }
            json.append("],\"diagrams\":[");
            boolean firstDiagram = true;
            for (Map.Entry<UUID, Snapshot> entry : available) {
                if (!firstDiagram) json.append(',');
                firstDiagram = false;
                appendDiagram(json, entry.getKey(), componentLabel(entry.getKey()), entry.getValue());
            }
            json.append("]}");
            return json.toString();
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Compatibilité avec le script 0.1. */
    public static String getOpenDiagramSnapshotJson() {
        return getLatestSnapshotJson();
    }

    private static void appendDiagram(StringBuilder json, UUID id, String label, Snapshot snapshot) {
        json.append('{');
        property(json, "sublevel_id", id.toString()).append(',');
        property(json, "component_label", label).append(',');
        property(json, "captured_at", snapshot.capturedAt().toString()).append(',');
        property(json, "capture_mode", snapshot.captureMode()).append(',');
        json.append("\"mass_kg\":").append(finite(snapshot.packet().mass())).append(',');
        appendComponentPose(json, id).append(',');
        json.append("\"force_groups\":[");
        boolean first = true;
        for (Map.Entry<ForceGroup, List<PointForce>> group : snapshot.packet().forces().entrySet()) {
            if (!first) json.append(',');
            first = false;
            appendForceGroup(json, id, label, group);
        }
        json.append("]}");
    }

    private static StringBuilder appendComponentPose(StringBuilder json, UUID id) {
        Minecraft client = Minecraft.getInstance();
        SubLevel level = client.level == null
            ? null
            : SubLevelContainer.getContainer(client.level).getSubLevel(id);
        json.append("\"pose_world\":");
        if (!(level instanceof ClientSubLevel clientLevel)) {
            return json.append("null");
        }
        Pose3dc pose = clientLevel.renderPose();
        Vector3d centerOfMassWorld = pose.transformPosition(pose.rotationPoint(), new Vector3d());
        json.append('{');
        vector(json, "position", pose.position()).append(',');
        vector(json, "center_of_mass", centerOfMassWorld).append(',');
        quaternion(json, "orientation", pose.orientation());
        return json.append('}');
    }

    private static void appendForceGroup(
        StringBuilder json,
        UUID id,
        String label,
        Map.Entry<ForceGroup, List<PointForce>> entry
    ) {
        ForceGroup group = entry.getKey();
        json.append('{');
        property(json, "component_id", id.toString()).append(',');
        property(json, "component_label", label).append(',');
        property(json, "name", group.name().getString()).append(',');
        json.append("\"color_rgb\":").append(group.color()).append(',');
        json.append("\"forces\":[");
        boolean firstForce = true;
        for (PointForce pointForce : entry.getValue()) {
            if (!firstForce) json.append(',');
            firstForce = false;
            json.append('{');
            vector(json, "point", pointForce.point()).append(',');
            vector(json, "vector", pointForce.force());
            json.append('}');
        }
        json.append("]}");
    }

    private static String componentLabel(UUID id) {
        if (targets.size() < 2) {
            return "composant";
        }
        double y = componentHeight(id);
        UUID otherId = targets.get(0).equals(id) ? targets.get(1) : targets.get(0);
        double otherY = componentHeight(otherId);
        if (Double.isFinite(y) && Double.isFinite(otherY) && Math.abs(y - otherY) > 0.01) {
            return y > otherY ? "ballon" : "nacelle";
        }
        return targets.indexOf(id) == 0 ? "composant 1" : "composant 2";
    }

    private static double componentHeight(UUID id) {
        Minecraft client = Minecraft.getInstance();
        if (client.level == null) return Double.NaN;
        SubLevel level = SubLevelContainer.getContainer(client.level).getSubLevel(id);
        if (level instanceof ClientSubLevel clientLevel) {
            return clientLevel.renderPose().position().y();
        }
        return Double.NaN;
    }

    private static void removeUnavailableTargets(Minecraft client) {
        targets.removeIf(id -> {
            SubLevel level = SubLevelContainer.getContainer(client.level).getSubLevel(id);
            if (level == null || level.isRemoved()) {
                snapshots.remove(id);
                if (id.equals(pendingSubLevel)) pendingSubLevel = null;
                return true;
            }
            return false;
        });
        if (nextTarget >= targets.size()) nextTarget = 0;
    }

    private static void clear() {
        targets.clear();
        snapshots.clear();
        openSubLevel = null;
        pendingSubLevel = null;
        ticksUntilRequest = 0;
        pendingTicks = 0;
        nextTarget = 0;
    }

    private static StringBuilder vector(StringBuilder json, String name, Vector3dc vector) {
        json.append('"').append(name).append("\":{");
        json.append("\"x\":").append(finite(vector.x())).append(',');
        json.append("\"y\":").append(finite(vector.y())).append(',');
        json.append("\"z\":").append(finite(vector.z())).append('}');
        return json;
    }

    private static StringBuilder quaternion(StringBuilder json, String name, Quaterniondc quaternion) {
        json.append('"').append(name).append("\":{");
        json.append("\"x\":").append(finite(quaternion.x())).append(',');
        json.append("\"y\":").append(finite(quaternion.y())).append(',');
        json.append("\"z\":").append(finite(quaternion.z())).append(',');
        json.append("\"w\":").append(finite(quaternion.w())).append('}');
        return json;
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
