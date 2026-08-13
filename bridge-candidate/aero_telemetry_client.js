// Telemetrie cinematique + pont client optionnel pour le diagramme des forces.
// Apres une premiere ouverture, le pont maintient la requete officielle de Simulated.

const SubLevelContainer = Java.loadClass('dev.ryanhcode.sable.api.sublevel.SubLevelContainer')
const KubeJSPaths = Java.loadClass('dev.latvian.mods.kubejs.KubeJSPaths')
const Vector3d = Java.loadClass('org.joml.Vector3d')
const ForceSnapshotBridge = Java.tryLoadClass('dev.codex.aerotelemetry.ForceSnapshotBridge')

const OUTPUT_PATH = KubeJSPaths.DATA.resolve('aero_telemetry_latest.json')
const RAD_TO_DEG = 180 / Math.PI
const SAMPLE_EVERY_TICKS = 2

let telemetryTick = 0
let previousSample = null
let errorReported = false
let noSubLevelReported = false
let firstSampleReported = false
let selectedSubLevelId = null
let bridgeReadErrorReported = false
let gantryZeroBlocks = null
let previousGantrySample = null

function readForceSnapshot() {
  if (!ForceSnapshotBridge) return null
  try {
    var raw = ForceSnapshotBridge.getLatestSnapshotJson()
    if (!raw) return null
    bridgeReadErrorReported = false
    return JSON.parse(String(raw))
  } catch (error) {
    if (!bridgeReadErrorReported) {
      console.warn(`[aero-telemetry] Lecture du pont des forces impossible: ${error}`)
      bridgeReadErrorReported = true
    }
    return null
  }
}

function wrappedDelta(current, previous) {
  var delta = current - previous
  while (delta > Math.PI) delta -= 2 * Math.PI
  while (delta < -Math.PI) delta += 2 * Math.PI
  return delta
}

function quaternionMultiply(a, b) {
  return {
    x: a.w * b.x + a.x * b.w + a.y * b.z - a.z * b.y,
    y: a.w * b.y - a.x * b.z + a.y * b.w + a.z * b.x,
    z: a.w * b.z + a.x * b.y - a.y * b.x + a.z * b.w,
    w: a.w * b.w - a.x * b.x - a.y * b.y - a.z * b.z
  }
}

function quaternionRotateVector(q, vector) {
  var pure = { x: vector.x, y: vector.y, z: vector.z, w: 0 }
  var inverse = { x: -q.x, y: -q.y, z: -q.z, w: q.w }
  var rotated = quaternionMultiply(quaternionMultiply(q, pure), inverse)
  return { x: rotated.x, y: rotated.y, z: rotated.z }
}

function readGantryState(forceSnapshot, now) {
  var diagrams = forceSnapshot && Array.isArray(forceSnapshot.diagrams) ? forceSnapshot.diagrams : []
  var balloon = null
  var gondola = null
  for (var index = 0; index < diagrams.length; index++) {
    if (diagrams[index].component_label === 'ballon') balloon = diagrams[index]
    if (diagrams[index].component_label === 'nacelle') gondola = diagrams[index]
  }
  var balloonPose = balloon && balloon.pose_world
  var gondolaPose = gondola && gondola.pose_world
  if (!balloonPose || !gondolaPose || !balloonPose.center_of_mass || !gondolaPose.center_of_mass || !gondolaPose.orientation) {
    return { position_blocks: null, speed_blocks_s: null, source: 'waiting_for_component_poses' }
  }

  var deltaWorld = {
    x: Number(balloonPose.center_of_mass.x) - Number(gondolaPose.center_of_mass.x),
    y: Number(balloonPose.center_of_mass.y) - Number(gondolaPose.center_of_mass.y),
    z: Number(balloonPose.center_of_mass.z) - Number(gondolaPose.center_of_mass.z)
  }
  var rawOrientation = {
    x: Number(gondolaPose.orientation.x), y: Number(gondolaPose.orientation.y),
    z: Number(gondolaPose.orientation.z), w: Number(gondolaPose.orientation.w)
  }
  var halfSqrt = Math.sqrt(0.5)
  var bodyOrientation = quaternionMultiply(rawOrientation, { x: 0, y: -halfSqrt, z: 0, w: halfSqrt })
  var relativeBody = quaternionRotateVector(
    { x: -bodyOrientation.x, y: -bodyOrientation.y, z: -bodyOrientation.z, w: bodyOrientation.w },
    deltaWorld
  )
  // Après correction de base Sable, la glissière physique est portée par Z.
  // Le dashboard la représente comme son axe longitudinal X.
  var rawPosition = relativeBody.z
  if (gantryZeroBlocks === null) gantryZeroBlocks = rawPosition
  var position = rawPosition - gantryZeroBlocks
  var speed = null
  if (previousGantrySample) {
    var dt = (now - previousGantrySample.time) / 1000
    if (dt > 0) speed = (position - previousGantrySample.position) / dt
  }
  previousGantrySample = { time: now, position: position }
  return {
    position_blocks: position,
    speed_blocks_s: speed,
    raw_position_blocks: rawPosition,
    relative_vector_body_blocks: relativeBody,
    balloon_sublevel_id: String(balloon.sublevel_id),
    nacelle_sublevel_id: String(gondola.sublevel_id),
    longitudinal_axis_body: 'z',
    source: 'relative_component_poses_body_z'
  }
}

function closestSubLevel(client) {
  var levels = SubLevelContainer.getContainer(client.level).getAllSubLevels()
  if (levels.isEmpty()) return null

  var closest = null
  var closestDistance = Number.POSITIVE_INFINITY
  for (var index = 0; index < levels.size(); index++) {
    var candidate = levels.get(index)
    if (selectedSubLevelId && candidate.getUniqueId().equals(selectedSubLevelId)) return candidate
    var position = candidate.renderPose().position()
    var dx = position.x() - client.player.getX()
    var dy = position.y() - client.player.getY()
    var dz = position.z() - client.player.getZ()
    var distance = dx * dx + dy * dy + dz * dz
    if (distance < closestDistance) {
      closest = candidate
      closestDistance = distance
    }
  }
  if (closest) selectedSubLevelId = closest.getUniqueId()
  return closest
}

function captureTelemetry(event) {
  telemetryTick++
  if (telemetryTick % SAMPLE_EVERY_TICKS !== 0) return

  var client = event.client
  if (!client.level || !client.player) {
    previousSample = null
    selectedSubLevelId = null
    gantryZeroBlocks = null
    previousGantrySample = null
    return
  }

  try {
    var selectedSubLevel = closestSubLevel(client)
    if (!selectedSubLevel) {
      if (!noSubLevelReported) {
        console.warn('[aero-telemetry] Aucun sous-monde Sable visible près du joueur.')
        noSubLevelReported = true
      }
      return
    }
    noSubLevelReported = false

    var now = Date.now()
    var pose = selectedSubLevel.renderPose()
    var position = pose.position()
    var centerOfMass = pose.rotationPoint()
    var euler = pose.orientation().getEulerAnglesXYZ(new Vector3d())
    var current = {
      time: now,
      position: { x: position.x(), y: position.y(), z: position.z() },
      rotation: { x: euler.x(), y: euler.y(), z: euler.z() }
    }

    var angularVelocity = { x: null, y: null, z: null }
    var linearVelocity = { x: null, y: null, z: null }
    var linearAcceleration = { x: null, y: null, z: null }
    var angularAcceleration = { x: null, y: null, z: null }
    if (previousSample) {
      var dt = (now - previousSample.time) / 1000
      if (dt > 0) {
        angularVelocity = {
          x: wrappedDelta(current.rotation.x, previousSample.rotation.x) / dt,
          y: wrappedDelta(current.rotation.y, previousSample.rotation.y) / dt,
          z: wrappedDelta(current.rotation.z, previousSample.rotation.z) / dt
        }
        linearVelocity = {
          x: (current.position.x - previousSample.position.x) / dt,
          y: (current.position.y - previousSample.position.y) / dt,
          z: (current.position.z - previousSample.position.z) / dt
        }
        if (previousSample.linearVelocity) {
          linearAcceleration = {
            x: (linearVelocity.x - previousSample.linearVelocity.x) / dt,
            y: (linearVelocity.y - previousSample.linearVelocity.y) / dt,
            z: (linearVelocity.z - previousSample.linearVelocity.z) / dt
          }
        }
        if (previousSample.angularVelocity) {
          angularAcceleration = {
            x: (angularVelocity.x - previousSample.angularVelocity.x) / dt,
            y: (angularVelocity.y - previousSample.angularVelocity.y) / dt,
            z: (angularVelocity.z - previousSample.angularVelocity.z) / dt
          }
        }
      }
    }
    current.linearVelocity = linearVelocity
    current.angularVelocity = angularVelocity
    previousSample = current
    var forceSnapshot = readForceSnapshot()
    var gantryState = readGantryState(forceSnapshot, now)
    var forceCaptureState = forceSnapshot
      ? (forceSnapshot.capture_mode === 'background_refresh' ? 'client_extension_background_refresh' : 'client_extension_open_diagram')
      : (ForceSnapshotBridge ? 'waiting_for_first_diagram_open' : 'client_extension_not_installed')

    var sample = {
      timestamp: new Date(now).toISOString(),
      source_id: `minecraft-client:${selectedSubLevel.getUniqueId()}`,
      position_blocks: current.position,
      pose: {
        pitch_deg: euler.z() * RAD_TO_DEG,
        roll_deg: euler.x() * RAD_TO_DEG,
        yaw_deg: euler.y() * RAD_TO_DEG,
        rotation_x_deg: euler.x() * RAD_TO_DEG,
        rotation_y_deg: euler.y() * RAD_TO_DEG,
        rotation_z_deg: euler.z() * RAD_TO_DEG
      },
      linear_velocity_blocks_s: linearVelocity,
      angular_velocity_rad_s: angularVelocity,
      linear_acceleration_blocks_s2: linearAcceleration,
      angular_acceleration_rad_s2: angularAcceleration,
      gantry: gantryState,
      physics: {
        mass_kg: forceSnapshot ? forceSnapshot.mass_kg : null,
        force_component_count: forceSnapshot ? forceSnapshot.component_count : 0,
        force_components_complete: Boolean(forceSnapshot && forceSnapshot.components_complete),
        force_diagrams: forceSnapshot && Array.isArray(forceSnapshot.diagrams) ? forceSnapshot.diagrams : [],
        center_of_mass_blocks: {
          x: centerOfMass.x(), y: centerOfMass.y(), z: centerOfMass.z()
        },
        inertia_kg_block2: null,
        force_groups: forceSnapshot && Array.isArray(forceSnapshot.force_groups) ? forceSnapshot.force_groups : [],
        forces_captured_at: forceSnapshot ? forceSnapshot.captured_at : null
      },
      provenance: {
        pose: 'direct_client_sublevel',
        pose_axis_mapping: 'candidate_pitch_z_roll_x_yaw_y_to_validate_with_gimbal',
        angular_velocity: 'finite_difference_of_client_pose',
        linear_velocity: 'finite_difference_of_client_position',
        linear_acceleration: 'finite_difference_of_linear_velocity',
        angular_acceleration: 'finite_difference_of_angular_velocity',
        center_of_mass: 'client_pose_rotation_point',
        gantry: gantryState.source,
        forces: forceCaptureState,
        mass: forceCaptureState
      }
    }

    JsonIO.write(OUTPUT_PATH, JsonIO.parseRaw(JSON.stringify(sample)))
    if (!firstSampleReported) {
      console.info(`[aero-telemetry] Premier échantillon écrit dans ${OUTPUT_PATH}`)
      firstSampleReported = true
    }
    errorReported = false
  } catch (error) {
    if (!errorReported) {
      console.error(`[aero-telemetry] ${error}`)
      errorReported = true
    }
  }
}

// Rhino 1.21 peut conserver le scope lexical direct d'un callback d'événement
// entre deux ticks. L'appel d'une fonction crée ici un scope frais à chaque mesure.
ClientEvents.tick(event => captureTelemetry(event))
