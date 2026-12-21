"""One-shot A3.4 LookAround clip for the A2 RushRunner skeleton."""

from bisect import bisect_right

from mathutils import Matrix

CLIP_NAME = 'LookAround'
CLIP_FRAMES = 102
CLIP_LOOP = False
REVIEW_FRAMES = (0, 12, 22, 27, 44, 58, 63, 82, 102)

# Normalized horizontal gaze curve (+1 left, -1 right, 0 Idle frame 0 baseline).
# Left hold runs frames ~19-34 (~0.50 s); right hold runs frames ~54-73 (~0.63 s),
# ~0.13-0.17 s longer for asymmetric pacing. Head leads; chest/spine/pelvis lag 3.6-4.6 frames.
TURN_KEYS = (
    (0, 0.0),
    (4, 0.0),
    (11, 0.44),
    (19, 1.00),
    (27, 1.04),
    (34, 0.98),
    (44, 0.0),
    (54, -1.00),
    (62, -1.02),
    (69, -0.97),
    (73, -1.00),
    (84, -0.24),
    (94, 0.0),
    (102, 0.0),
)

# Blend window removing Idle frame 0's slight lateral/yaw asymmetry during active scanning
# while returning identically to Idle frame 0 at both endpoints.
ENV_KEYS = (
    (0, 0.0),
    (11, 1.0),
    (85, 1.0),
    (102, 0.0),
)

# Head pitch delta in degrees (negative tilts up, positive tilts down): slight upward
# curiosity looking left, gentle downward arc sweeping center, watchful scan right.
PITCH_KEYS = (
    (0, 0.0),
    (5, 0.0),
    (19, -4.5),
    (33, -3.5),
    (44, 2.5),
    (55, 2.0),
    (65, -1.5),
    (73, 0.5),
    (86, 1.0),
    (95, 0.0),
    (102, 0.0),
)

# Subtle head tilt into the glance direction (positive tilts top of head left).
ROLL_KEYS = (
    (0, 0.0),
    (5, 0.0),
    (20, 2.6),
    (34, 2.0),
    (44, 0.0),
    (55, -2.5),
    (66, -1.8),
    (73, -2.2),
    (94, 0.0),
    (102, 0.0),
)

# Gentle breathing cycle keeping holds alive without rigid pauses.
BREATH_KEYS = (
    (0, 0.0),
    (19, 0.85),
    (35, -0.20),
    (49, -0.65),
    (66, 0.90),
    (85, -0.25),
    (102, 0.0),
)

HEAD_LAG = 0.0
NECK_LAG = 0.6
CHEST_LAG = 3.6
SPINE_LAG = 4.0
PELVIS_LAG = 4.6
ARM_LAG = 5.2


def hermite_curve(keys, frame):
    """Non-periodic monotone cubic Hermite spline with zero endpoint tangents."""
    if frame <= keys[0][0]:
        return keys[0][1]
    if frame >= keys[-1][0]:
        return keys[-1][1]
    i = bisect_right(keys, (frame, float('inf'))) - 1
    a, b = keys[i], keys[i + 1]
    width = b[0] - a[0]

    def slope(index):
        if index == 0 or index == len(keys) - 1:
            return 0.0
        prev_t, prev_v = keys[index - 1]
        cur_t, cur_v = keys[index]
        next_t, next_v = keys[index + 1]
        left = (cur_v - prev_v) / (cur_t - prev_t)
        right = (next_v - cur_v) / (next_t - cur_t)
        if left * right <= 0.0:
            return 0.0
        return 2.0 * left * right / (left + right)

    m_a = slope(i) * width
    m_b = slope(i + 1) * width
    t = (frame - a[0]) / width
    return ((1 + 2 * t) * a[1] + t * m_a) * (1 - t) ** 2 + ((3 - 2 * t) * b[1] + (t - 1) * m_b) * t * t


def _rest_angles(pose, name):
    from math import degrees

    rest = pose.rest[name].to_3x3()
    euler = (rest @ pose.rotations[name].to_matrix() @ rest.transposed()).to_euler('XYZ')
    return tuple(degrees(angle) for angle in euler)


def look_around(pose, frame, soles):
    from runner_motion import idle

    idle(pose, 0, soles)
    if frame <= 0 or frame >= CLIP_FRAMES:
        return

    env = hermite_curve(ENV_KEYS, frame)
    h_turn = hermite_curve(TURN_KEYS, frame - HEAD_LAG)
    n_turn = hermite_curve(TURN_KEYS, frame - NECK_LAG)
    c_turn = hermite_curve(TURN_KEYS, frame - CHEST_LAG)
    s_turn = hermite_curve(TURN_KEYS, frame - SPINE_LAG)
    p_turn = hermite_curve(TURN_KEYS, frame - PELVIS_LAG)
    a_turn = hermite_curve(TURN_KEYS, frame - ARM_LAG)

    pitch = hermite_curve(PITCH_KEYS, frame)
    neck_pitch = hermite_curve(PITCH_KEYS, frame - NECK_LAG)
    roll = hermite_curve(ROLL_KEYS, frame)
    breath = hermite_curve(BREATH_KEYS, frame)

    # Start from exact Idle frame 0 angles/position so endpoints match seamlessly.
    base_pelvis_world = pose.world('pelvis').translation
    base_x = base_pelvis_world.x
    base_h = base_pelvis_world.z
    base_angles = {
        name: _rest_angles(pose, name)
        for name in (
            'pelvis', 'spine', 'chest', 'neck', 'head',
            'upper_arm.L', 'upper_arm.R', 'forearm.L', 'forearm.R', 'hand.L', 'hand.R',
        )
    }

    pelvis_x = base_x * (1.0 - env) + 0.017 * p_turn
    pelvis_h = base_h + 0.003 * breath - 0.0035 * abs(p_turn)
    pose.move_pelvis(pelvis_x, pelvis_h)

    pp, pr, py = base_angles['pelvis']
    pose.rotate(
        'pelvis',
        pitch=pp + 0.4 * abs(p_turn),
        roll=pr * (1.0 - 0.5 * env) + 1.4 * p_turn,
        yaw=py * (1.0 - env) + 4.0 * p_turn,
    )

    sp, sr, sy = base_angles['spine']
    pose.rotate(
        'spine',
        pitch=sp - 0.85 * breath,
        roll=sr * (1.0 - 0.5 * env) - 0.7 * s_turn,
        yaw=sy * (1.0 - env) + 7.0 * s_turn,
    )

    cp, cr, cy = base_angles['chest']
    pose.rotate(
        'chest',
        pitch=cp - 1.25 * breath,
        roll=cr * (1.0 - 0.5 * env) - 0.5 * c_turn,
        yaw=cy * (1.0 - env) + 9.5 * c_turn,
    )

    np_, nr, ny = base_angles['neck']
    pose.rotate(
        'neck',
        pitch=np_ + 0.55 * breath + 0.35 * neck_pitch,
        roll=nr + 0.30 * hermite_curve(ROLL_KEYS, frame - NECK_LAG),
        yaw=ny * (1.0 - env) + 11.5 * n_turn,
    )

    hp, hr, hy = base_angles['head']
    pose.rotate(
        'head',
        pitch=hp + 0.65 * pitch,
        roll=hr * (1.0 - 0.7 * env) + 0.70 * roll,
        yaw=hy * (1.0 - env) + 16.0 * h_turn,
    )

    for side, sign in (('L', 1.0), ('R', -1.0)):
        up, ur, uy = base_angles[f'upper_arm.{side}']
        pose.rotate(
            f'upper_arm.{side}',
            pitch=up - sign * 1.6 * a_turn + 0.6 * breath,
            roll=ur + sign * (0.8 * breath + 0.6 * abs(a_turn)),
            yaw=uy + sign * 1.2 * a_turn,
        )
        fp, fr, fy = base_angles[f'forearm.{side}']
        pose.rotate(
            f'forearm.{side}',
            pitch=fp - 0.8 * abs(a_turn) - sign * 1.0 * a_turn + 1.0 * breath,
            roll=fr,
            yaw=fy,
        )
        hdp, hdr, hdy = base_angles[f'hand.{side}']
        pose.rotate(
            f'hand.{side}',
            pitch=hdp + sign * 0.8 * a_turn + 0.5 * breath,
            roll=hdr,
            yaw=hdy,
        )
        pose.leg(side, pose.rest[f'foot.{side}'].translation, Matrix.Identity(3).to_quaternion())
