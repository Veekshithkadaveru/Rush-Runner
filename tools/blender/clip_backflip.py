"""One-shot backflip on the 18-bone runner at 30 fps (A3.6)."""

from bisect import bisect_right
from copy import copy
from math import cos, degrees, radians, sin

from mathutils import Quaternion, Vector

from runner_motion import idle

CLIP_NAME = 'Backflip'
CLIP_FRAMES = 45
REVIEW_FRAMES = (0, 6, 9, 11, 12, 13, 16, 18, 20, 21, 22, 24, 25, 27, 30, 32, 34, 37, 41, 45)

# Grounded keys give the pelvis rise from Idle, fore/aft offset, pitch offset
# and shoe pitch. Positive shoe pitch presses the toe down and lifts the heel.
LAUNCH = (13, .083, -.023, 0, 35)
TOUCHDOWN = (32, .055, .012, -360, 22)
PREPARATION = (
    (0, 0, 0, 0, 0),
    (3, -.022, .009, 3, 0),
    (6, -.122, .052, 10, 0),
    (9, -.224, .092, 15, 0),
    (10, -.195, .068, 13, 0),
    (11, -.124, .031, 7, 7),
    (12, .008, -.004, 2, 13),
    LAUNCH,
)
RECOVERY = (
    TOUCHDOWN,
    (33, -.037, .027, -356, 12),
    (34, -.121, .047, -352, 2),
    (36, -.199, .078, -348, 0),
    (39, -.143, .049, -352, 0),
    (42, -.040, .012, -357, 0),
    (45, 0, 0, -360, 0),
)

BACKWARD_PITCH = (
    (13, 0), (14, 6), (16, 44), (18, 97), (21, 171), (22, 196),
    (24, 245), (26, 287), (28, 320), (30, 344), (31, 354), (32, 360),
)
TUCK = ((13, 0), (14, .03), (15, .18), (18, .75), (21, 1), (24, 1), (27, .55), (30, .12), (32, 0))

# Angles relative to the Idle shoulders and gaze. The chest opens at launch;
# spine and chest then round to carry the head through the inverted tuck.
TORSO = (
    (0, 0, 0, 0, 0),
    (6, 7, 8, -6, -4),
    (9, 11, 12, -8, -6),
    (11, 7, 5, -3, -2),
    (13, -8, -10, 3, 6),
    (15, -6, -8, 1, 4),
    (17, 3, 4, -1, -2),
    (20, 12, 12, -5, -6),
    (23, 13, 14, -5, -6),
    (26, 9, 9, -4, -4),
    (30, 6, 4, -2, 0),
    (32, 9, 7, -3, -2),
    (36, 12, 11, -6, -5),
    (40, 6, 7, -4, -2),
    (45, 0, 0, 0, 0),
)

# Chest-relative pitch, outward reach for the upper arm and forearm, and wrist
# pitch relative to the forearm. The takeoff swing travels outside the earcups.
ARMS = (
    (0, 0, .45, -15, .35, 0),
    (6, 27, .38, 18, .33, 0),
    (9, 54, .31, 32, .30, 0),
    (10, 32, .38, -10, .32, -5),
    (11, -27, .45, -58, .48, -5),
    (13, -137, .67, -126, .54, -3),
    (15, -142, .73, -135, .53, 5),
    (17, -102, .76, -88, .40, 10),
    (19, -62, .73, -44, .25, -6),
    (22, -52, .70, -28, .14, -12),
    (24, -50, .70, -32, .15, -10),
    (27, -71, .78, -76, .21, 5),
    (30, -91, .86, -99, .40, 8),
    (33, -71, .78, -97, .34, 4),
    (36, -54, .59, -86, .30, 2),
    (40, -25, .52, -54, .35, 0),
    (45, 0, .45, -15, .35, 0),
)


def _sample(keys, frame):
    """Shape-preserving cubic through pose keys, shared across scalar channels."""
    i = bisect_right(keys, (frame, float('inf'))) - 1
    if i < 0 or i >= len(keys) - 1:
        return keys[max(i, 0)][1:]

    a, b = keys[i:i + 2]
    width = b[0] - a[0]
    t = (frame - a[0]) / width
    t2 = t * t

    def tangent(before, after):
        return 2 * before * after / (before + after) if before * after > 0 else 0.

    values = []
    for channel in range(1, len(a)):
        slope = (b[channel] - a[channel]) / width
        previous = (a[channel] - keys[i - 1][channel]) / (a[0] - keys[i - 1][0]) if i else 0.
        following = ((keys[i + 2][channel] - b[channel]) / (keys[i + 2][0] - b[0])
                     if i + 2 < len(keys) else 0.)
        v_a, v_b = tangent(previous, slope) * width, tangent(slope, following) * width
        values.append((2*t2*t - 3*t2 + 1)*a[channel] + (t2*t - 2*t2 + t)*v_a
                      + (-2*t2*t + 3*t2)*b[channel] + (t2*t - t2)*v_b)
    return values


def _set_pelvis(pose, frame, base_position, base_angles):
    start, launch_height, launch_y, _, _ = LAUNCH
    end, landing_height, landing_y, _, _ = TOUCHDOWN
    if start < frame < end:
        t = (frame - start) / (end - start)
        # Constant downward acceleration in flight. The small linear term
        # connects the two contact heights without flattening the apex.
        height = (1 - t) * launch_height + t * landing_height + 4 * .55 * t * (1 - t)
        y = (1 - t) * launch_y + t * landing_y
        pitch, shoe_pitch = -_sample(BACKWARD_PITCH, frame)[0], 0
    else:
        height, y, pitch, shoe_pitch = _sample(PREPARATION if frame <= start else RECOVERY, frame)
    settle, = _sample(((0, 1), (7, 0), (39, 0), (45, 1)), frame)
    pose.move_pelvis(base_position.x * settle, base_position.z + height, base_position.y + y)
    pose.rotate('pelvis', pitch=base_angles[0] + pitch,
                roll=base_angles[1] * settle, yaw=base_angles[2] * settle)
    return shoe_pitch


def _plant(pose, soles, shoe_pitch):
    turn = Quaternion((1, 0, 0), radians(shoe_pitch))
    for side in 'LR':
        # Hold the contact under the front of the shoe as the heel lifts.
        sole = soles[side]
        bottom = min(p.z for p in sole)
        toe = min((p for p in sole if p.z < bottom + .012), key=lambda p: p.y)
        ankle = pose.rest[f'foot.{side}'].translation + toe - turn @ toe
        ankle.z = -min((turn @ p).z for p in sole)
        pose.leg(side, ankle, turn)


def _flight_legs(pose, frame, soles, base_position, base_angles):
    # Match the FK flight to the exact ground IK rotation on both ends. The
    # legs fold in pelvis space so they keep the same tuck through inversion.
    contact_poses = []
    for contact in (LAUNCH[0], TOUCHDOWN[0]):
        endpoint = copy(pose)
        endpoint.rotations = pose.rotations.copy()
        pitch = _set_pelvis(endpoint, contact, base_position, base_angles)
        _plant(endpoint, soles, pitch)
        contact_poses.append(endpoint)

    t = (frame - LAUNCH[0]) / (TOUCHDOWN[0] - LAUNCH[0])
    tuck, = _sample(TUCK, frame)
    for side, sign in (('L', 1), ('R', -1)):
        thigh, shin, foot = (f'{bone}.{side}' for bone in ('thigh', 'shin', 'foot'))
        pose.rotate(thigh, pitch=-93, roll=sign * 8, yaw=sign * 5)
        pose.rotate(shin, pitch=124)
        pose.rotate(foot, pitch=-26)
        for bone in (thigh, shin, foot):
            extended = contact_poses[0].rotations[bone].slerp(contact_poses[1].rotations[bone], t)
            pose.rotations[bone] = extended.slerp(pose.rotations[bone], tuck)


def _swing_arms(pose, frame, idle_rotations):
    chest = (pose.world('chest') @ pose.rest['chest'].inverted()).to_3x3()

    def direction(sign, outward, pitch):
        a = radians(pitch)
        return chest @ Vector((sign * outward, sin(a), -cos(a)))

    shoulder, upper_reach, elbow, lower_reach, wrist = _sample(ARMS, frame)
    strength, = _sample(((0, 0), (5, 1), (40, 1), (45, 0)), frame)
    for side, sign in (('L', 1), ('R', -1)):
        upper, lower, hand = (f'{bone}.{side}' for bone in ('upper_arm', 'forearm', 'hand'))
        pose.aim(upper, pose.world('chest') @ pose.bind[upper], direction(sign, upper_reach, shoulder))
        pose.aim(lower, pose.world(upper) @ pose.bind[lower], direction(sign, lower_reach, elbow))
        pose.aim(hand, pose.world(lower) @ pose.bind[hand], direction(sign, lower_reach, elbow + wrist))
        for bone in (upper, lower, hand):
            pose.rotations[bone] = idle_rotations[bone].slerp(pose.rotations[bone], strength)


def backflip(pose, frame, soles):
    idle(pose, 0, soles)
    if frame <= 0 or frame >= CLIP_FRAMES:
        return

    idle_rotations = pose.rotations.copy()
    base = pose.world('pelvis')
    base_angles = tuple(map(degrees, (base @ pose.rest['pelvis'].inverted()).to_euler()))
    shoe_pitch = _set_pelvis(pose, frame, base.translation, base_angles)

    for name, pitch in zip(('spine', 'chest', 'neck', 'head'), _sample(TORSO, frame)):
        pose.rotate(name, pitch=pitch)
        pose.rotations[name] = idle_rotations[name] @ pose.rotations[name]

    if LAUNCH[0] < frame < TOUCHDOWN[0]:
        _flight_legs(pose, frame, soles, base.translation, base_angles)
    else:
        _plant(pose, soles, shoe_pitch)
    _swing_arms(pose, frame, idle_rotations)
