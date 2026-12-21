"""Author the runner's toe-off hop, right fist pump, and landing recovery."""

from bisect import bisect_right
from math import radians

from mathutils import Euler, Vector

from runner_motion import idle

CLIP_NAME = 'Victory'
CLIP_FRAMES = 60
REVIEW_FRAMES = (0, 7, 11, 15, 18, 22, 25, 29, 36, 45, 60)
TAKEOFF = 11
TOUCHDOWN = 25
LAUNCH_HEIGHT, TOUCHDOWN_HEIGHT = .713, .704
GRAVITY_PER_FRAME = 8.9 / 30**2


def _hermite(start, end, start_tangent, end_tangent, t):
    return ((1 + 2 * t) * start + t * start_tangent) * (1 - t)**2 + (
        (3 - 2 * t) * end + (t - 1) * end_tangent) * t**2


def _curve(keys, frame):
    """Interpolate a one-shot track with continuous, monotone cubic segments."""
    if frame <= keys[0][0]:
        return keys[0][1]
    if frame >= keys[-1][0]:
        return keys[-1][1]
    i = bisect_right(keys, (frame, float('inf'))) - 1
    x0, a = keys[i]
    x1, b = keys[i + 1]
    width = x1 - x0
    slope = (b - a) / width

    def tangent(previous, following):
        return 2 * previous * following / (previous + following) if previous * following > 0 else 0.

    left = tangent((a - keys[i - 1][1]) / (x0 - keys[i - 1][0]), slope) if i else 0.
    right = tangent(slope, (keys[i + 2][1] - b) / (keys[i + 2][0] - x1)) if i + 2 < len(keys) else 0.
    return _hermite(a, b, width * left, width * right, (frame - x0) / width)


def _channels(keys, frame):
    return tuple(_curve(tuple((time, values[axis]) for time, values in keys), frame)
                 for axis in range(3))


def _flight_height(frame):
    duration = TOUCHDOWN - TAKEOFF
    elapsed = frame - TAKEOFF
    return .5 * GRAVITY_PER_FRAME * elapsed * (duration - elapsed)


def _pelvis_height(frame, idle_height):
    duration = TOUCHDOWN - TAKEOFF
    average_velocity = (TOUCHDOWN_HEIGHT - LAUNCH_HEIGHT) / duration
    air_velocity = .5 * GRAVITY_PER_FRAME * duration
    if frame < 7:
        return _hermite(idle_height, .508, 0., 0., frame / 7)
    if frame < TAKEOFF:
        width = TAKEOFF - 7
        return _hermite(.508, LAUNCH_HEIGHT, 0., width * (average_velocity + air_velocity), (frame - 7) / width)
    if frame <= TOUCHDOWN:
        return LAUNCH_HEIGHT + average_velocity * (frame - TAKEOFF) + _flight_height(frame)
    if frame < 29:
        width = 29 - TOUCHDOWN
        return _hermite(TOUCHDOWN_HEIGHT, .544, width * (average_velocity - air_velocity), 0., (frame - TOUCHDOWN) / width)
    return _curve(((29, .544), (37, .648), (44, .628), (54, idle_height), (CLIP_FRAMES, idle_height)), frame)


# Pitch, roll, and yaw in rig rest axes. The chest opens as the shoulder rises.
TORSO_TRACKS = {
    'pelvis': ((0, (0, 0, 0)), (7, (7, -1.5, -5)), (11, (0, 1.5, 3)), (18, (-2, 3.5, 5)),
               (25, (4, 0, 0)), (29, (7, -1, -3)), (37, (-1, 2, 2)), (46, (1, 0, 0))),
    'spine': ((0, (0, 0, 0)), (7, (7, -1.5, -4)), (12, (-3, 3, 4)), (17, (-4, 4, 5)),
              (25, (3, 0, 0)), (29, (7, -1, -3)), (37, (-2, 3, 2)), (46, (1, 0, 0))),
    'chest': ((0, (0, 0, 0)), (7, (6, -2, -6)), (12, (-6, 4, 7)), (17, (-7, 5, 8)),
              (25, (2, 0, 2)), (29, (5, -2, -4)), (36, (-4, 3.5, 6)), (47, (0, 0, 0))),
    'neck': ((0, (0, 0, 0)), (7, (-6, 2, 3)), (12, (-1, -2, -1)), (18, (-3, -4, -5)),
             (26, (5, 1, -3)), (30, (-3, 1, 1)), (37, (-4, -3, -4)), (48, (0, 0, 0))),
    'head': ((0, (0, 0, 0)), (7, (-5, 1, 3)), (12, (-3, -2, -2)), (18, (-4, -5, -7)),
             (25, (7, 3, -4)), (32, (-4, 1, 1)), (38, (-2, -3, -3)), (48, (0, 0, 0))),
}

# Outward, forward/back, and up directions. The elbow travels ahead of the
# right fist in the wind-up, then drops as the fist finishes its upward snap.
ARM_TRACKS = {
    'R': (
        ((7, (.44, .52, -.73)), (11, (.50, -.77, .37)), (15, (.54, -.45, .72)),
         (18, (.55, -.33, .77)), (21, (.65, -.26, .34)), (25, (.65, -.21, -.65)),
         (29, (.44, -.29, -.77)), (35, (.65, -.66, -.35)), (38, (.62, -.52, -.24)),
         (44, (.42, -.31, -.87)), (51, (.35, -.10, -.93))),
        ((7, (.29, .21, -.92)), (11, (.45, -.50, .74)), (15, (.12, -.22, .96)),
         (18, (.12, -.12, .98)), (21, (.10, -.27, .96)), (25, (.49, -.73, -.47)),
         (29, (.23, -.81, -.42)), (36, (.22, -.48, .85)), (38, (.20, -.51, .83)),
         (46, (.26, -.49, -.83)), (51, (.26, -.45, -.85))),
    ),
    'L': (
        ((7, (.48, .36, -.79)), (12, (.57, -.36, -.74)), (18, (.69, .23, -.65)),
         (25, (.57, -.57, -.57)), (29, (.43, -.63, -.62)), (36, (.47, .22, -.84)),
         (46, (.37, -.16, -.91))),
        ((7, (.43, -.21, -.88)), (12, (.40, -.86, -.25)), (18, (.42, -.42, -.80)),
         (25, (.44, -.88, -.10)), (29, (.26, -.94, -.16)), (36, (.29, -.34, -.89)),
         (46, (.26, -.49, -.83))),
    ),
}

SHOE_PITCH = {
    'L': ((0, 0), (8, 0), (11, 29), (15, 13), (19, 8), (25, 27), (28, 0), (60, 0)),
    'R': ((0, 0), (8, 0), (11, 31), (15, 21), (19, 17), (25, 26), (28, 0), (60, 0)),
}
# A few millimetres of clearance on the toe rolls compensate for the way glTF
# reconstructs the ankle by interpolating the thigh and shin rotations.
TOE_ROLL_CLEARANCE = ((0, 0), (7, 0), (8, .001), (9, .002), (10, .0065), (11, .0046), (12, 0),
                      (24, 0), (25, .0046), (26, .0041), (27, .0009), (28, 0), (60, 0))


def _arm_axis(keys, idle_axis, sign, frame):
    base = (sign * idle_axis.x, idle_axis.y, idle_axis.z)
    x, y, z = _channels(((0, base), *keys, (CLIP_FRAMES, base)), frame)
    return Vector((sign * x, y, z)).normalized()


def _arm(pose, side, directions, idle_rotations, frame):
    upper, forearm, hand = (f'{joint}.{side}' for joint in ('upper_arm', 'forearm', 'hand'))
    sign = 1 if side == 'L' else -1
    upper_keys, forearm_keys = ARM_TRACKS[side]
    upper_axis = _arm_axis(upper_keys, directions[upper], sign, frame)
    forearm_axis = _arm_axis(forearm_keys, directions[forearm], sign, frame)
    hand_axis = forearm_axis.lerp(Vector((sign * .12, -.34, .93)), .14 if side == 'R' else .06)
    pose.aim(upper, pose.world('chest') @ pose.bind[upper], upper_axis)
    pose.aim(forearm, pose.world(upper) @ pose.bind[forearm], forearm_axis)
    pose.aim(hand, pose.world(forearm) @ pose.bind[hand], hand_axis)
    weight = _curve(((0, 0), (5, 1), (48, 1), (CLIP_FRAMES, 0)), frame)
    for joint in (upper, forearm, hand):
        pose.rotations[joint] = idle_rotations[joint].slerp(pose.rotations[joint], weight)


def _leg(pose, side, frame, sole):
    turn = Euler((radians(_curve(SHOE_PITCH[side], frame)), 0, 0)).to_quaternion()
    # Keep the lowest vertex planted as the shoe rocks onto and off the toe.
    pivot = min(sole, key=lambda point: (turn @ point).z)
    turned = turn @ pivot
    ankle = pose.rest[f'foot.{side}'].translation.copy()
    ankle.y += pivot.y - turned.y
    ankle.z = -turned.z + _curve(TOE_ROLL_CLEARANCE, frame)

    progress = max(0., min(1., (frame - TAKEOFF) / (TOUCHDOWN - TAKEOFF)))
    lift = 4 * progress * (1 - progress)
    ankle.z += _flight_height(TAKEOFF + progress * (TOUCHDOWN - TAKEOFF)) + lift**2 * (.072 if side == 'L' else .025)
    ankle.y -= lift**2 * (.083 if side == 'L' else .018)
    pose.leg(side, ankle, turn)


def victory(pose, frame, soles):
    idle(pose, 0, soles)
    if frame in (0, CLIP_FRAMES):
        return

    idle_pelvis = pose.world('pelvis').translation
    idle_rotations = pose.rotations.copy()
    arm_directions = {f'{name}.{side}': pose.world(f'{name}.{side}').to_3x3().col[1].copy()
                      for name in ('upper_arm', 'forearm') for side in 'LR'}
    for joint, keys in TORSO_TRACKS.items():
        pitch, roll, yaw = _channels(keys, frame)
        pose.rotate(joint, pitch=pitch, roll=roll, yaw=yaw)
        pose.rotations[joint] = pose.rotations[joint] @ idle_rotations[joint]

    x = idle_pelvis.x + _curve(((0, 0), (7, -.014), (15, -.010), (25, -.005), (32, -.014), (48, 0)), frame)
    y = _curve(((0, 0), (7, .067), (11, -.042), (18, -.039), (25, -.040), (30, .045), (40, -.002), (51, 0)), frame)
    pose.move_pelvis(x, _pelvis_height(frame, idle_pelvis.z), y)
    for side in 'LR':
        _leg(pose, side, frame, soles[side])
        _arm(pose, side, arm_directions, idle_rotations, frame)
