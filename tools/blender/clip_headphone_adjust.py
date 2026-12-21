"""Headphone adjustment one-shot pose generator (Phase A3.3, polished).

Authoring coordinates match rig_runner.py: Z up, -Y forward, +X runner's left.
Uses a head-tracked two-bone right-arm IK solver targeting the outer right earcup
gold disc center ((-0.2902, -0.0182, 1.3480) world rest) so the hand wraps onto
the earcup center while the head tilts naturally into two deliberate press/slide
beats, then peels outward and drops cleanly along the side of the body.
"""

from bisect import bisect_right
from math import radians, sin, sqrt, tau

from mathutils import Euler, Matrix, Vector

from runner_motion import idle

CLIP_NAME = 'HeadphoneAdjust'
CLIP_FRAMES = 78  # 2.60 s at 30 fps
CLIP_LOOP = False
REVIEW_FRAMES = (0, 8, 17, 27, 36, 44, 54, 62, 78)

# Right earcup gold disc center in head-bone local coordinates (X=left, Y=up, Z=forward).
_EARCUP_HEAD_LOCAL = Vector((-0.2902, 0.1580, 0.0232))


def _smootherstep(t):
    t = max(0.0, min(1.0, t))
    return t * t * t * (t * (t * 6.0 - 15.0) + 10.0)


def _monotone_curve(keys, frame):
    """Clamped piecewise monotone cubic Hermite interpolation (no overshoot)."""
    if frame <= keys[0][0]:
        return keys[0][1]
    if frame >= keys[-1][0]:
        return keys[-1][1]
    i = bisect_right(keys, (frame, float('inf'))) - 1

    def slope(left, right):
        dt = right[0] - left[0]
        return (right[1] - left[1]) / dt if dt > 0.0 else 0.0

    def tangent(prev_s, next_s):
        return 2.0 * prev_s * next_s / (prev_s + next_s) if prev_s * next_s > 0.0 else 0.0

    a, b = keys[i], keys[i + 1]
    width = b[0] - a[0]
    secant = slope(a, b)
    m_a = 0.0 if i == 0 else tangent(slope(keys[i - 1], a), secant)
    m_b = 0.0 if i + 1 == len(keys) - 1 else tangent(secant, slope(b, keys[i + 2]))
    m_a *= width
    m_b *= width
    t = (frame - a[0]) / width
    return ((1.0 + 2.0 * t) * a[1] + t * m_a) * (1.0 - t) ** 2 + (
        (3.0 - 2.0 * t) * b[1] + (t - 1.0) * m_b
    ) * t * t


def _curve_vec(keys, frame):
    return Vector(tuple(_monotone_curve([(f, v[axis]) for f, v in keys], frame) for axis in range(3)))


def _add_pose_offset(pose, name, d_pitch=0.0, d_roll=0.0, d_yaw=0.0):
    """Compose a rest-axis delta rotation on top of the current Idle base rotation."""
    rest_axes = pose.rest[name].to_3x3()
    delta = Euler((radians(d_pitch), radians(d_roll), radians(d_yaw)), 'XYZ').to_matrix()
    delta_q = (rest_axes.transposed() @ delta @ rest_axes).to_quaternion()
    pose.rotations[name] = (delta_q @ pose.rotations[name]).normalized()


def _solve_arm_ik(pose, side, wrist_target, pole_dir, hand_dir):
    """Solve a two-bone arm toward wrist_target with a smooth soft-clamped elbow pole."""
    ua, fa, ha = f'upper_arm.{side}', f'forearm.{side}', f'hand.{side}'
    base = pose.world('chest') @ pose.bind[ua]
    delta = wrist_target - base.translation
    a, b = pose.lengths[ua], pose.lengths[fa]
    max_reach = (a + b) * 0.992
    min_reach = abs(a - b) + 0.020
    reach = max(min_reach, min(max_reach, delta.length))
    line = delta.normalized()
    pole = pole_dir - line * pole_dir.dot(line)
    if pole.length < 1e-4:
        pole = Vector((-1.0 if side == 'R' else 1.0, -0.5, 0.0))
        pole = pole - line * pole.dot(line)
    pole.normalize()
    projected = (a * a - b * b + reach * reach) / (2.0 * reach)
    upper_len = sqrt(max(0.0, a * a - projected * projected))
    upper = line * projected + pole * upper_len
    lower = line * reach - upper
    pose.aim(ua, base, upper)
    pose.aim(fa, pose.world(ua) @ pose.bind[fa], lower)
    # Soft-limit wrist flexion relative to the forearm direction so the glove cuff seam stays closed.
    fa_dir = lower.normalized()
    hand_unit = hand_dir.normalized()
    angle = fa_dir.angle(hand_unit)
    max_wrist = radians(28.0)
    if angle > max_wrist:
        hand_unit = fa_dir.lerp(hand_unit, max_wrist / angle).normalized()
    pose.aim(ha, pose.world(fa) @ pose.bind[ha], hand_unit)


# Subtle contrapposto weight shift onto the left leg while adjusting the right earcup.
_PELVIS_DX = ((0, 0.0), (8, 0.008), (22, 0.017), (36, 0.019), (47, 0.016), (60, 0.006), (71, 0.001), (78, 0.0))
_PELVIS_DZ = ((0, 0.0), (7, -0.005), (20, -0.002), (30, -0.004), (44, -0.002), (59, -0.005), (70, 0.0), (78, 0.0))
_PELVIS_DY = ((0, 0.0), (14, 0.002), (30, 0.004), (48, 0.002), (64, 0.001), (78, 0.0))

_PELVIS_PITCH = ((0, 0.0), (8, 0.6), (24, -0.4), (36, -0.2), (48, -0.5), (62, 0.2), (78, 0.0))
_PELVIS_ROLL = ((0, 0.0), (9, 1.1), (24, 2.8), (38, 3.0), (49, 2.3), (62, 0.7), (78, 0.0))
_PELVIS_YAW = ((0, 0.0), (10, -1.5), (26, -3.2), (44, -2.5), (60, -0.6), (78, 0.0))

# Combined spine + chest twist stays well below 20° (peaks ~7°).
_SPINE_PITCH = ((0, 0.0), (8, 1.2), (24, -1.0), (34, -0.5), (46, -1.2), (60, 0.5), (78, 0.0))
_SPINE_ROLL = ((0, 0.0), (9, -0.8), (24, -2.2), (38, -2.4), (49, -1.7), (62, -0.5), (78, 0.0))
_SPINE_YAW = ((0, 0.0), (10, 1.2), (26, 2.8), (36, 2.2), (46, 3.0), (62, 0.6), (78, 0.0))

_CHEST_PITCH = ((0, 0.0), (8, 1.5), (24, -1.6), (34, -0.7), (46, -1.7), (60, 0.7), (78, 0.0))
_CHEST_ROLL = ((0, 0.0), (9, -1.0), (24, -2.8), (38, -3.0), (49, -2.1), (62, -0.7), (78, 0.0))
_CHEST_YAW = ((0, 0.0), (10, 1.4), (26, 3.6), (36, 3.0), (46, 3.8), (62, 0.8), (78, 0.0))

# Expressive head reaction: notices right cup, tilts cozily during Beat 1, resets slightly
# for Beat 2's upward/back rim slide, then gives a pleased subtle nod/settle on release.
_NECK_PITCH = ((0, 0.0), (8, 2.0), (22, 1.8), (29, 3.4), (37, 1.6), (45, 2.8), (54, 0.6), (63, 1.5), (72, 0.2), (78, 0.0))
_NECK_ROLL = ((0, 0.0), (9, -1.8), (22, -3.8), (29, -1.2), (37, -4.0), (45, -1.6), (56, -1.2), (68, -0.2), (78, 0.0))
_NECK_YAW = ((0, 0.0), (8, -2.4), (22, -4.2), (30, -2.0), (38, -4.6), (46, -2.6), (58, -1.0), (70, 0.0), (78, 0.0))

_HEAD_PITCH = ((0, 0.0), (8, 2.5), (22, 1.6), (29, 4.8), (37, 1.2), (45, 4.0), (54, -1.2), (61, 1.8), (70, 0.0), (78, 0.0))
_HEAD_ROLL = ((0, 0.0), (9, -3.2), (22, -9.8), (29, -4.2), (37, -9.6), (45, -5.0), (56, -2.5), (68, -0.3), (78, 0.0))
_HEAD_YAW = ((0, 0.0), (8, -4.0), (22, -8.5), (30, -4.5), (38, -9.2), (46, -5.5), (58, -2.0), (70, 0.0), (78, 0.0))

# Left arm relaxed natural counterbalance.
_ARM_L_PITCH = ((0, 0.0), (8, -1.5), (24, -6.0), (37, -4.5), (47, -6.5), (61, -2.0), (78, 0.0))
_ARM_L_ROLL = ((0, 0.0), (8, 1.2), (24, 4.0), (37, 3.0), (47, 4.4), (61, 1.2), (78, 0.0))
_ARM_L_YAW = ((0, 0.0), (24, -2.8), (47, -3.2), (63, -0.6), (78, 0.0))
_FORE_L_PITCH = ((0, 0.0), (10, -2.0), (25, -8.0), (38, -6.5), (48, -9.0), (63, -2.2), (78, 0.0))
_HAND_L_PITCH = ((0, 0.0), (25, 2.0), (47, 2.5), (63, 0.4), (78, 0.0))

# Right wrist target offsets relative to the earcup gold disc center in head-local space
# (X=outward left +, Y=up +, Z=forward +). Positive -X moves outward off the right earcup.
# Note: wrist sits ~0.068 m below earcup center so the glove palm/top wraps cleanly over the
# teal/gold disc center (hand.R length is 0.117 m).
_EARCUP_OFFSET_KEYS = (
    (0,  (-0.085, -0.580, -0.020)),  # blended out at frame 0 (Idle pose dominates)
    (9,  (-0.125, -0.445,  0.060)),  # relaxed low forward sweep beside hip (no stomach punch)
    (17, (-0.118, -0.155,  0.075)),  # curved approach around shoulder & hood
    (23, (-0.062, -0.072,  0.014)),  # hover right outside gold disc center
    (28, (-0.044, -0.062,  0.008)),  # Beat 1: deliberate press onto gold disc center
    (31, (-0.046, -0.056,  0.006)),  # Beat 1: slight upward micro-seat
    (36, (-0.078, -0.050,  0.000)),  # Crisp outward pull-off (NOT forward across cheek!)
    (41, (-0.060, -0.048, -0.004)),  # Beat 2: line up on upper-rear earcup rim
    (45, (-0.045, -0.064,  0.010)),  # Beat 2: firm slide-down to seat headphone comfortably
    (49, (-0.052, -0.066,  0.012)),  # Ease off slight beat
    (55, (-0.122, -0.155,  0.055)),  # Peel outward first before dropping
    (63, (-0.122, -0.445,  0.050)),  # Soft effortless drop beside hip
    (71, (-0.095, -0.550,  0.010)),  # Settle close to Idle frame 0
    (78, (-0.085, -0.580, -0.020)),
)

# Elbow pole vector in world coordinates (X=left, Y=back, Z=up): elbow stays out right
# and slightly forward-down during raise/adjust, dropping naturally alongside torso on exit.
_POLE_KEYS = (
    (0,  (-0.55,  0.55, -0.60)),
    (9,  (-0.78,  0.30, -0.55)),
    (17, (-0.90, -0.08, -0.40)),
    (27, (-0.92, -0.12, -0.36)),
    (36, (-0.92, -0.06, -0.38)),
    (45, (-0.92, -0.12, -0.36)),
    (55, (-0.86,  0.10, -0.50)),
    (63, (-0.70,  0.42, -0.58)),
    (78, (-0.55,  0.55, -0.60)),
)

# Hand aim direction in head-local coordinates (X=left/inward, Y=up, Z=forward):
# angles palm/glove cleanly inward onto the outer teal/gold earcup disc face.
_HAND_DIR_KEYS = (
    (0,  ( 0.05, -0.96,  0.26)),
    (10, ( 0.15,  0.35,  0.92)),
    (18, ( 0.25,  0.88,  0.38)),
    (27, ( 0.24,  0.96,  0.08)),
    (36, ( 0.12,  0.98,  0.05)),
    (45, ( 0.26,  0.95,  0.14)),
    (55, ( 0.10,  0.80,  0.58)),
    (63, ( 0.08, -0.62,  0.78)),
    (78, ( 0.05, -0.96,  0.26)),
)


def _ik_weight(frame):
    """Smoothly hand off between Idle frame 0 FK and head-tracked right-arm IK."""
    if frame <= 0 or frame >= CLIP_FRAMES:
        return 0.0
    if frame < 11:
        return _smootherstep(frame / 11.0)
    if frame > 64:
        return _smootherstep((CLIP_FRAMES - frame) / 14.0)
    return 1.0


def headphone_adjust(pose, frame, soles):
    """Pose the runner adjusting the right headphone earcup over 78 frames (2.60 s)."""
    idle(pose, 0, soles)
    if frame <= 0 or frame >= CLIP_FRAMES:
        return

    breath = sin(tau * frame / CLIP_FRAMES) * _smootherstep(min(frame, CLIP_FRAMES - frame) / 12.0)

    base_pelvis = pose.world('pelvis').translation
    pose.move_pelvis(
        base_pelvis.x + _monotone_curve(_PELVIS_DX, frame),
        base_pelvis.z + _monotone_curve(_PELVIS_DZ, frame) + 0.0018 * breath,
        base_pelvis.y + _monotone_curve(_PELVIS_DY, frame),
    )

    _add_pose_offset(pose, 'pelvis',
                     d_pitch=_monotone_curve(_PELVIS_PITCH, frame),
                     d_roll=_monotone_curve(_PELVIS_ROLL, frame),
                     d_yaw=_monotone_curve(_PELVIS_YAW, frame))
    _add_pose_offset(pose, 'spine',
                     d_pitch=_monotone_curve(_SPINE_PITCH, frame) - 0.5 * breath,
                     d_roll=_monotone_curve(_SPINE_ROLL, frame),
                     d_yaw=_monotone_curve(_SPINE_YAW, frame))
    _add_pose_offset(pose, 'chest',
                     d_pitch=_monotone_curve(_CHEST_PITCH, frame) - 0.8 * breath,
                     d_roll=_monotone_curve(_CHEST_ROLL, frame),
                     d_yaw=_monotone_curve(_CHEST_YAW, frame))
    _add_pose_offset(pose, 'neck',
                     d_pitch=_monotone_curve(_NECK_PITCH, frame) + 0.3 * breath,
                     d_roll=_monotone_curve(_NECK_ROLL, frame),
                     d_yaw=_monotone_curve(_NECK_YAW, frame))
    _add_pose_offset(pose, 'head',
                     d_pitch=_monotone_curve(_HEAD_PITCH, frame) + 0.5 * breath,
                     d_roll=_monotone_curve(_HEAD_ROLL, frame),
                     d_yaw=_monotone_curve(_HEAD_YAW, frame))

    _add_pose_offset(pose, 'upper_arm.L',
                     d_pitch=_monotone_curve(_ARM_L_PITCH, frame) + 0.5 * breath,
                     d_roll=_monotone_curve(_ARM_L_ROLL, frame) + 0.4 * breath,
                     d_yaw=_monotone_curve(_ARM_L_YAW, frame))
    _add_pose_offset(pose, 'forearm.L', d_pitch=_monotone_curve(_FORE_L_PITCH, frame))
    _add_pose_offset(pose, 'hand.L', d_pitch=_monotone_curve(_HAND_L_PITCH, frame))

    # Save Idle-offset base rotations for right arm, solve head-tracked IK, then blend.
    base_arm = {part: pose.rotations[f'{part}.R'].copy() for part in ('upper_arm', 'forearm', 'hand')}
    head_mat = pose.world('head')
    wrist_target = head_mat @ (_EARCUP_HEAD_LOCAL + _curve_vec(_EARCUP_OFFSET_KEYS, frame))
    pole_dir = _curve_vec(_POLE_KEYS, frame).normalized()
    hand_world_dir = (head_mat.to_3x3() @ _curve_vec(_HAND_DIR_KEYS, frame)).normalized()
    _solve_arm_ik(pose, 'R', wrist_target, pole_dir, hand_world_dir)

    weight = _ik_weight(frame)
    for part in ('upper_arm', 'forearm', 'hand'):
        name = f'{part}.R'
        qa = base_arm[part]
        qb = pose.rotations[name].copy()
        qb.make_compatible(qa)
        pose.rotations[name] = qa.slerp(qb, weight)

    # Re-solve both legs onto the planted Idle frame 0 stance so soles never lift or slide.
    identity = Matrix.Identity(3).to_quaternion()
    for side in ('L', 'R'):
        pose.leg(side, pose.rest[f'foot.{side}'].translation, identity)
