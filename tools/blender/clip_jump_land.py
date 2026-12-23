"""Jump and impact recovery poses. Gameplay supplies the flight height."""

from bisect import bisect_right
from copy import copy
from math import degrees, radians

from mathutils import Quaternion, Vector

from runner_motion import run

JUMP_FRAMES = 18
LAND_FRAMES = 6
JUMP_REVIEW = (0, 4, 9, 14, 18)
LAND_REVIEW = (0, 1, 2, 4, 6)

# Both clips meet the run at right-foot midstance.
RUN_CONTACT_FRAME = 11
RECOVERY_FRAME = JUMP_FRAMES + LAND_FRAMES

# Frame, hip height, pelvis pitch, upper torso pitch, left and right shoulder pitch.
BODY_KEYS = (
    (4, .644, 10, 11, -9, -66),
    (9, .627, 5, 10, -23, -61),
    (14, .618, 8, 11, -44, -35),
    (18, .600, 13, 14, -57, -12),
    (20, .539, 18, 16, -45, -25),
    (22, .564, 15, 13, -44, -10),
)

# Frame, ankle depth, sole clearance and shoe pitch. Y increases toward the rear.
SHOE_KEYS = {
    'L': (
        (4, -.158, .228, -4),
        (9, -.215, .277, -9),
        (14, .058, .169, 20),
        (18, .201, .084, 31),
        (20, .231, .131, 29),
        (22, .124, .167, 18),
    ),
    'R': (
        (4, .271, .091, 35),
        (9, .241, .172, 31),
        (14, .054, .092, 6),
        (18, -.183, .004, -8),
        (20, -.112, .004, 0),
        (22, -.045, .004, 2),
    ),
}


def _sample_shoe(keys, frame):
    """Interpolate ankle depth, clearance and pitch without overshoot."""
    i = bisect_right(keys, frame, key=lambda key: key[0]) - 1
    a, b = keys[i:i + 2]
    width = b[0] - a[0]
    t = (frame - a[0]) / width

    def tangent(a, b):
        return 2 * a * b / (a + b) if a * b > 0 else 0.

    values = []
    for channel in range(1, len(a)):
        start, end = a[channel], b[channel]
        slope = (end - start) / width
        previous = (start - keys[i - 1][channel]) / (a[0] - keys[i - 1][0]) if i > 0 else slope
        following = (keys[i + 2][channel] - end) / (keys[i + 2][0] - b[0]) if i + 2 < len(keys) else slope
        m_a, m_b = tangent(previous, slope) * width, tangent(slope, following) * width
        values.append((2*t**3 - 3*t*t + 1)*start + (t**3 - 2*t*t + t)*m_a
                      + (-2*t**3 + 3*t*t)*end + (t**3 - t*t)*m_b)
    return values


def _body_key(reference, key):
    if key is None:
        return reference
    _, height, hips, upper_body, left_arm, right_arm = key
    pose = copy(reference)
    pose.rotations = reference.rotations.copy()
    twist = (left_arm - right_arm) * .102
    pose.move_pelvis(reference.world('pelvis').translation.x, height)
    pose.rotate('pelvis', pitch=hips, yaw=twist)
    pose.rotate('spine', pitch=.53 * upper_body, yaw=-.35 * twist)
    pose.rotate('chest', pitch=.47 * upper_body, yaw=-.80 * twist)
    pose.rotate('neck', pitch=-.44 * (hips + upper_body))
    pose.rotate('head', pitch=-.56 * (hips + upper_body))
    for side, sign, arm in (('L', 1, left_arm), ('R', -1, right_arm)):
        pose.rotate(f'upper_arm.{side}', pitch=arm, roll=sign * (13 + .10 * arm), yaw=sign * -4)
        pose.rotate(f'forearm.{side}', pitch=-77 - .15 * arm, roll=sign * 3)
        pose.rotate(f'hand.{side}', pitch=7, roll=sign * -4)
    return pose


def _motion(pose, frame, soles):
    run(pose, RUN_CONTACT_FRAME, soles)
    if frame in (0, RECOVERY_FRAME):
        return

    frames = (0, *(key[0] for key in BODY_KEYS), RECOVERY_FRAME)
    keys = (None, *BODY_KEYS, None)
    i = bisect_right(frames, frame) - 1
    t = (frame - frames[i]) / (frames[i + 1] - frames[i])
    weight = t * t * (3 - 2*t)
    a, b = (_body_key(pose, key) for key in keys[i:i + 2])

    # Read the current Run shoe contacts before changing the hips underneath them.
    run_shoes = {}
    for side in 'LR':
        name = f'foot.{side}'
        foot = pose.world(name)
        turn = (foot @ pose.rest[name].inverted()).to_quaternion()
        height = foot.translation.z + min((turn @ point).z for point in soles[side])
        run_shoes[side] = foot.translation.y, height, degrees(turn.to_euler().x)

    pose.pelvis_location = a.pelvis_location.lerp(b.pelvis_location, weight)
    for joint in ('pelvis', 'spine', 'chest', 'neck', 'head',
                  'upper_arm.L', 'forearm.L', 'hand.L', 'upper_arm.R', 'forearm.R', 'hand.R'):
        pose.rotations[joint] = a.rotations[joint].slerp(b.rotations[joint], weight)

    for side, sole in soles.items():
        endpoint = run_shoes[side]
        keys = ((0, *endpoint), *SHOE_KEYS[side], (RECOVERY_FRAME, *endpoint))
        depth, height, pitch = _sample_shoe(keys, frame)
        turn = Quaternion((1, 0, 0), radians(pitch))
        ankle_height = height - min((turn @ point).z for point in sole)
        ankle = Vector((pose.rest[f'foot.{side}'].translation.x, depth, ankle_height))
        pose.leg(side, ankle, turn)


def jump(pose, frame, soles):
    _motion(pose, frame, soles)


def land(pose, frame, soles):
    _motion(pose, JUMP_FRAMES + frame, soles)
