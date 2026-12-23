"""A grounded, right-heel slide and recovery to the run contact pose."""

from math import degrees, radians

from mathutils import Quaternion, Vector

from clip_jump_land import RUN_CONTACT_FRAME
from runner_motion import run

SLIDE_FRAMES = 24
RECOVERY_START = 18
SLIDE_REVIEW = (0, 4, 9, 14, RECOVERY_START, 21, SLIDE_FRAMES)


def ease(progress):
    t = max(0., min(1., progress))
    return t * t * (3 - 2*t)


def mix(a, b, weight):
    return a + (b - a) * weight


def slide(pose, frame, soles):
    run(pose, RUN_CONTACT_FRAME, soles)
    if frame == SLIDE_FRAMES:
        return

    settle = ease(frame / 5)
    gather = ease((frame - 10) / (RECOVERY_START - 10))
    rise = ease((frame - RECOVERY_START) / (SLIDE_FRAMES - RECOVERY_START))
    contact = pose.world('pelvis').translation
    run_location = pose.pelvis_location.copy()
    run_rotations = pose.rotations.copy()
    run_shoes = {}
    for side, sole in soles.items():
        name = f'foot.{side}'
        foot = pose.world(name)
        turn = (foot @ pose.rest[name].inverted()).to_quaternion()
        clearance = foot.translation.z + min((turn @ point).z for point in sole)
        run_shoes[side] = foot.translation.y, clearance, degrees(turn.to_euler().x)

    hip_pitch = -39 - 6 * settle + 5 * gather
    spine_pitch, chest_pitch = -10, -13
    body_pitch = hip_pitch + spine_pitch + chest_pitch
    pose.move_pelvis(contact.x, .252 - .044 * settle + .032 * gather, contact.y)
    pose.rotate('pelvis', pitch=hip_pitch, roll=3, yaw=5)
    pose.rotate('spine', pitch=spine_pitch, yaw=-4)
    pose.rotate('chest', pitch=chest_pitch, roll=-4, yaw=-6)
    pose.rotate('neck', pitch=-.42 * body_pitch)
    pose.rotate('head', pitch=-.50 * body_pitch, roll=2)
    # One hand counters the extended leg. The rear arm hangs low to brace the slide.
    pose.rotate('upper_arm.L', pitch=-39 + 8 * gather, roll=17, yaw=1)
    pose.rotate('forearm.L', pitch=-48 - 8 * gather, roll=-9)
    pose.rotate('hand.L', pitch=8)
    pose.rotate('upper_arm.R', pitch=89 - 17 * gather, roll=-23, yaw=-8)
    pose.rotate('forearm.R', pitch=-63 - 8 * gather)
    pose.rotate('hand.R', pitch=-6, roll=6)

    pose.pelvis_location = pose.pelvis_location.lerp(run_location, rise)
    for joint, rotation in pose.rotations.items():
        pose.rotations[joint] = rotation.slerp(run_rotations[joint], rise)

    # The lead heel skims the road. Keep the trailing foot forward until the hips
    # rise so the knee stays flexed without folding tightly under the pelvis.
    slide_shoes = {
        'L': (-.265 - .035 * settle + .030 * gather, .006 + .018 * gather, 3 + 4 * gather),
        'R': (-.435 - .041 * settle + .123 * gather, .005, -22 + 12 * gather),
    }
    for side, sole in soles.items():
        depth, clearance, pitch = (mix(a, b, rise) for a, b in zip(slide_shoes[side], run_shoes[side]))
        turn = Quaternion((1, 0, 0), radians(pitch))
        ankle_height = clearance - min((turn @ point).z for point in sole)
        ankle = Vector((pose.rest[f'foot.{side}'].translation.x, depth, ankle_height))
        pose.leg(side, ankle, turn)
