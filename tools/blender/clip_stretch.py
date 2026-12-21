"""One-shot Stretch clip authored on the A2 runner rig (Phase A3.5, polished).

Authoring coordinates: Blender Z up, -Y forward, +X runner's left.
GLB export coordinates: +Y up, +Z forward, +X runner's left.

Choreographed as an unmistakable full-body wake-up stretch (distinct from a
symmetrical Victory cheer):
  1. Soft gather / inhale anticipation with bent elbows (no T-pose).
  2. Elbow-led tall skyward unfold while straightening the legs and opening
     the chest upward (slightly back, not hunched forward).
  3. Expressive left side-body rib stretch (pelvis counter-shifts right, left
     arm reaches tall while right softens wider).
  4. Fluid sweep through a tall center inhale into the right side-body rib stretch.
  5. Soft bent-elbow exhale drop with relaxed shoulder settle back to Idle frame 0.
"""

from math import radians, sin, sqrt, tau

from mathutils import Euler, Matrix, Vector

from runner_motion import idle

CLIP_NAME = 'Stretch'
CLIP_FRAMES = 108  # 3.60 s at 30 fps
CLIP_LOOP = False
REVIEW_FRAMES = (0, 12, 24, 34, 46, 56, 66, 84, 108)


def _smoother(t):
    t = max(0.0, min(1.0, t))
    return t * t * t * (t * (t * 6.0 - 15.0) + 10.0)


def _lerp(a, b, t):
    return a + (b - a) * t


def _piecewise(keys, frame):
    """C2 smootherstep interpolation across sorted (frame, value) keys."""
    if frame <= keys[0][0]:
        return keys[0][1]
    if frame >= keys[-1][0]:
        return keys[-1][1]
    for (f0, v0), (f1, v1) in zip(keys, keys[1:]):
        if frame <= f1:
            return _lerp(v0, v1, _smoother((frame - f0) / (f1 - f0)))
    return keys[-1][1]


def _vec_keys(keys, frame):
    return Vector(tuple(_piecewise([(f, v[i]) for f, v in keys], frame) for i in range(3))).normalized()


def _slerp_keys(keys, frame):
    """Smoothstep slerp across sorted (frame, Quaternion) keys with hemisphere match."""
    if frame <= keys[0][0]:
        return keys[0][1].copy()
    if frame >= keys[-1][0]:
        return keys[-1][1].copy()
    for (f0, q0), (f1, q1) in zip(keys, keys[1:]):
        if frame <= f1:
            qa, qb = q0.copy(), q1.copy()
            qb.make_compatible(qa)
            return qa.slerp(qb, _smoother((frame - f0) / (f1 - f0)))
    return keys[-1][1].copy()


def _blend_pose(pose, target_rotations, target_pelvis_loc, weight):
    if weight <= 0.0:
        return
    for name, q_target in target_rotations.items():
        qa = pose.rotations[name].copy()
        qb = q_target.copy()
        qb.make_compatible(qa)
        pose.rotations[name] = qa.slerp(qb, weight)
    pose.pelvis_location = pose.pelvis_location.lerp(target_pelvis_loc, weight)


def _clamp_pelvis_height(pose, desired_x, desired_h, desired_y):
    """Keep pelvis slightly inside max straight-leg reach for both feet (zero IK snap)."""
    max_reach = pose.lengths['thigh.L'] + pose.lengths['shin.L'] - 0.0022
    limit_z = desired_h
    for side in ('L', 'R'):
        hip_off = (pose.world('pelvis').to_3x3() @ pose.bind[f'thigh.{side}'].translation)
        foot = pose.rest[f'foot.{side}'].translation
        dx = (desired_x + hip_off.x) - foot.x
        dy = (desired_y + hip_off.y) - foot.y
        horiz2 = dx * dx + dy * dy
        if horiz2 >= max_reach * max_reach:
            limit_z = min(limit_z, foot.z - hip_off.z)
        else:
            limit_z = min(limit_z, foot.z + sqrt(max_reach * max_reach - horiz2) - hip_off.z)
    return min(desired_h, limit_z)


def _aim_arm_world(pose, side, ua_dir, fa_dir, ha_dir):
    ua, fa, ha = f'upper_arm.{side}', f'forearm.{side}', f'hand.{side}'
    pose.aim(ua, pose.world('chest') @ pose.bind[ua], ua_dir)
    pose.aim(fa, pose.world(ua) @ pose.bind[fa], fa_dir)
    pose.aim(ha, pose.world(fa) @ pose.bind[ha], ha_dir)


def stretch(pose, frame, soles):
    """One-shot 3.60 s expressive full-body stretch starting and ending at Idle frame 0."""
    idle(pose, 0, soles)
    if frame <= 0 or frame >= CLIP_FRAMES:
        return

    idle_rot = {name: q.copy() for name, q in pose.rotations.items()}
    idle_pelvis_loc = pose.pelvis_location.copy()

    # Smooth envelope locking exact Idle frame 0 at both endpoints.
    envelope = _piecewise(((0, 0.0), (14, 1.0), (94, 1.0), (CLIP_FRAMES, 0.0)), frame)

    # Gentle inhale peak passing through center between the two rib stretches.
    hold_mask = _piecewise(((28, 0.0), (36, 1.0), (74, 1.0), (82, 0.0)), frame)
    breath = sin(tau * (frame - 36) / 40.0) * hold_mask

    # Side-body rib stretch: +1 leans torso LEFT (pelvis shifts RIGHT), -1 leans RIGHT (pelvis LEFT).
    side_lean = _piecewise((
        (0, 0.0),
        (33, 0.0),
        (46, 1.0),     # juicy left-rib arc
        (56, 0.05),    # tall center inhale pass
        (66, -0.95),   # juicy right-rib arc
        (78, 0.0),
        (CLIP_FRAMES, 0.0),
    ), frame)

    # Straighter, taller athletic legs during the stretch (no squatty invisible-chair bend!).
    desired_h = _piecewise((
        (0, 0.641),
        (10, 0.635),    # soft gather/inhale dip
        (24, 0.649),
        (34, 0.6525),   # tall stretch (almost straight, soft ~5° micro-bend)
        (56, 0.6530),   # tallest sky-reach inhale
        (76, 0.6515),
        (93, 0.637),    # heavy exhale release dip
        (CLIP_FRAMES, 0.641),
    ), frame)
    pelvis_x = _piecewise((
        (0, 0.00913),
        (16, 0.0),
        (33, 0.0),
        (46, -0.015),   # contrapposto hip push right during left stretch
        (56, 0.0),
        (66, 0.015),    # contrapposto hip push left during right stretch
        (78, 0.0),
        (CLIP_FRAMES, 0.00913),
    ), frame)
    pelvis_y = _piecewise((
        (0, 0.0),
        (12, 0.005),
        (34, -0.008),   # gentle hip forward counterbalance against chest arch
        (56, -0.009),
        (74, -0.006),
        (92, 0.004),
        (CLIP_FRAMES, 0.0),
    ), frame)
    pelvis_pitch = _piecewise((
        (0, 0.7),
        (10, 1.8),
        (34, -0.8),
        (56, -1.0),
        (74, -0.4),
        (92, 2.0),
        (CLIP_FRAMES, 0.7),
    ), frame)
    # Positive roll tilts pelvis +Z right (dropping right hip slightly) when leaning left.
    pelvis_roll = 1.6 * side_lean
    pelvis_yaw = 1.4 * side_lean

    # Open-chest backward arch: negative pitch opens chest skyward (GLB pitch ~ -11° to -12.5°).
    arch = _piecewise((
        (0, 0.0),
        (11, 0.25),     # soft forward gather round
        (24, -0.52),
        (34, -1.00),
        (56, -1.08),    # tallest center chest-open inhale
        (74, -0.92),
        (84, -0.25),
        (94, 0.28),     # cozy exhale slump drop
        (CLIP_FRAMES, 0.0),
    ), frame)
    spine_pitch = 4.6 * arch - 0.35 * breath
    chest_pitch = 6.6 * arch - 0.65 * breath
    # Negative roll tilts upright +Z toward runner's LEFT (+X) for a clear readable side stretch.
    spine_roll = -3.0 * side_lean
    chest_roll = -4.2 * side_lean
    spine_yaw = 1.2 * side_lean
    chest_yaw = 1.8 * side_lean

    # Head tilts gently up to the sky and rolls with the rib stretch (eyes open upward!).
    gaze = _piecewise((
        (0, 0.0),
        (11, 0.20),
        (25, -0.48),
        (36, -0.95),
        (56, -1.05),
        (74, -0.80),
        (86, 0.08),
        (95, 0.22),
        (CLIP_FRAMES, 0.0),
    ), frame)
    neck_pitch = 2.6 * gaze
    head_pitch = 3.2 * gaze
    neck_roll = -1.8 * side_lean
    head_roll = -3.0 * side_lean
    neck_yaw = -1.2 * side_lean
    head_yaw = -2.2 * side_lean

    pose.rotate('pelvis', pitch=pelvis_pitch, roll=pelvis_roll, yaw=pelvis_yaw)
    safe_h = _clamp_pelvis_height(pose, pelvis_x, desired_h, pelvis_y)
    pose.move_pelvis(pelvis_x, safe_h, pelvis_y)
    pose.rotate('spine', pitch=spine_pitch, roll=spine_roll, yaw=spine_yaw)
    pose.rotate('chest', pitch=chest_pitch, roll=chest_roll, yaw=chest_yaw)
    pose.rotate('neck', pitch=neck_pitch, roll=neck_roll, yaw=neck_yaw)
    pose.rotate('head', pitch=head_pitch, roll=head_roll, yaw=head_yaw)

    identity = Matrix.Identity(3).to_quaternion()
    for side in ('L', 'R'):
        pose.leg(side, pose.rest[f'foot.{side}'].translation, identity)

    # Elbow-led world-space arm arcs (symmetric on X mirrored by sign, plus asymmetric reach
    # bias during the left/right rib stretches so one arm reaches tall while the other softens!).
    # Coordinates: (+X outward for each side, -Y forward, +Z up).
    for side, sign, lag in (('L', 1.0, 0.0), ('R', -1.0, 1.5)):
        f = frame - lag * envelope
        # reach_bias > 0 means THIS side is the tall stretching side; < 0 means softening side.
        reach_bias = sign * side_lean

        ua_keys = (
            (0,  (0.35, -0.10, -0.93)),
            (12, (0.30, -0.45, -0.84)),   # soft forward gather with bent elbows (NO T-pose!)
            (22, (0.56, -0.42,  0.71)),   # elbows lift forward-up close around wide headphones
            (34, (0.48, -0.14,  0.86)),   # tall open-chest overhead reach (slightly back!)
            (46, (0.42, -0.10,  0.90)),
            (56, (0.46, -0.12,  0.88)),   # huge center inhale sky-reach
            (66, (0.42, -0.10,  0.90)),
            (76, (0.58, -0.06,  0.80)),   # delicious wide chest-open drop
            (83, (0.52, -0.34,  0.22)),   # bent elbows sweep forward-down (no airplane T-pose!)
            (90, (0.42, -0.22, -0.78)),   # soft descent close beside torso
            (97, (0.36, -0.14, -0.92)),   # cozy exhale shoulder drop
            (108, (0.35, -0.10, -0.93)),
        )
        fa_keys = (
            (0,  (0.24, -0.35, -0.90)),
            (12, (0.12, -0.92, -0.38)),   # bent elbows gathered softly in front
            (22, (0.38, -0.72,  0.58)),   # forearm trails gently behind upward-leading elbow
            (34, (0.44, -0.14,  0.89)),   # unfolded overhead stretch, wide of earcups!
            (46, (0.38, -0.10,  0.92)),
            (56, (0.42, -0.12,  0.90)),
            (66, (0.38, -0.10,  0.92)),
            (76, (0.64, -0.22,  0.73)),   # soft wide bend opening the chest
            (83, (0.36, -0.84,  0.40)),   # elbows lead, forearms fold softly in front
            (90, (0.28, -0.70, -0.66)),   # relaxed lowering
            (97, (0.25, -0.42, -0.87)),
            (108, (0.24, -0.35, -0.90)),
        )
        ha_keys = (
            (0,  (0.22, -0.35, -0.91)),
            (12, (0.10, -0.94, -0.32)),
            (22, (0.36, -0.76,  0.54)),
            (34, (0.40, -0.14,  0.91)),
            (46, (0.34, -0.10,  0.94)),
            (56, (0.38, -0.12,  0.92)),
            (66, (0.34, -0.10,  0.94)),
            (76, (0.66, -0.26,  0.70)),
            (83, (0.34, -0.88,  0.34)),
            (90, (0.26, -0.74, -0.62)),
            (97, (0.23, -0.42, -0.88)),
            (108, (0.22, -0.35, -0.91)),
        )

        ua_v = _vec_keys(ua_keys, f)
        fa_v = _vec_keys(fa_keys, f)
        ha_v = _vec_keys(ha_keys, f)

        # Asymmetric rib-stretch flair: tall side reaches higher while staying cleanly
        # outside the wide earcups; opposite side opens wider with a gentle relaxed bend.
        if abs(reach_bias) > 1e-4:
            if reach_bias > 0.0:
                ua_v = (ua_v + Vector((0.02 * reach_bias, -0.02 * reach_bias, 0.10 * reach_bias))).normalized()
                fa_v = (fa_v + Vector((0.03 * reach_bias, -0.02 * reach_bias, 0.12 * reach_bias))).normalized()
                ha_v = (ha_v + Vector((0.02 * reach_bias, -0.02 * reach_bias, 0.12 * reach_bias))).normalized()
            else:
                soft = -reach_bias
                ua_v = (ua_v + Vector((0.26 * soft, -0.08 * soft, -0.18 * soft))).normalized()
                fa_v = (fa_v + Vector((0.36 * soft, -0.14 * soft, -0.24 * soft))).normalized()
                ha_v = (ha_v + Vector((0.38 * soft, -0.16 * soft, -0.26 * soft))).normalized()

        ua_dir = Vector((sign * ua_v.x, ua_v.y, ua_v.z))
        fa_dir = Vector((sign * fa_v.x, fa_v.y, fa_v.z))
        ha_dir = Vector((sign * ha_v.x, ha_v.y, ha_v.z))
        _aim_arm_world(pose, side, ua_dir, fa_dir, ha_dir)

    # Guarantee exact Idle frame 0 lock at start/end boundaries.
    if envelope < 1.0:
        _blend_pose(pose, idle_rot, idle_pelvis_loc, 1.0 - envelope)
