"""Impact recoil, a braking step and a braced pose on the existing runner rig."""

from mathutils import Quaternion, Vector

from clip_jump_land import RUN_CONTACT_FRAME
from runner_motion import run

HIT_FRAMES = 20
HIT_REVIEW = (0, 2, 4, 8, 12, 16, HIT_FRAMES)


def ease(progress):
    t = max(0., min(1., progress))
    return t * t * (3. - 2. * t)


def hit(pose, frame, soles):
    run(pose, RUN_CONTACT_FRAME, soles)
    if frame == 0:
        return

    contact = pose.world('pelvis').translation
    run_rotations = pose.rotations.copy()
    run_shoes = {side: pose.world(f'foot.{side}') for side in 'LR'}

    enter = ease(frame / 3.)
    recoil = ease(frame / 4.) * (1. - ease((frame - 4.) / 7.))
    brace = ease((frame - 3.) / 13.)
    # Shift back on the impact, then bring the hips over the planted feet.
    pose.move_pelvis(contact.x - .032 * recoil, contact.z - .034 * recoil - .139 * brace,
                     contact.y + .062 * recoil)
    pose.rotate('pelvis', pitch=-19 * recoil + 15 * brace, roll=6 * recoil, yaw=-8 * recoil)
    pose.rotate('spine', pitch=-9 * recoil + 8 * brace, roll=-8 * recoil, yaw=4 * recoil)
    pose.rotate('chest', pitch=-6 * recoil + 10 * brace, roll=-4 * recoil, yaw=9 * recoil)
    pose.rotate('neck', pitch=11 * recoil - 7 * brace)
    pose.rotate('head', pitch=8 * recoil - 9 * brace, roll=5 * recoil, yaw=-4 * recoil)

    # The arms catch the recoil and then drop into an asymmetric brace.
    pose.rotate('upper_arm.L', pitch=-17 - 52 * recoil - 14 * brace, roll=14 + 23 * recoil, yaw=6 * recoil)
    pose.rotate('forearm.L', pitch=-29 - 13 * recoil - 27 * brace, roll=7 * recoil)
    pose.rotate('hand.L', pitch=12 * recoil - 5 * brace)
    pose.rotate('upper_arm.R', pitch=-9 - 28 * recoil - 6 * brace, roll=-17 - 23 * recoil, yaw=-4 * recoil)
    pose.rotate('forearm.R', pitch=-42 - 21 * recoil + 8 * brace, roll=-5 * recoil)
    pose.rotate('hand.R', pitch=9 * recoil)
    for joint, rotation in pose.rotations.items():
        pose.rotations[joint] = run_rotations[joint].slerp(rotation, enter)

    for side, sole in soles.items():
        shoe = run_shoes[side]
        sole_rotation = (shoe @ pose.rest[f'foot.{side}'].inverted()).to_quaternion()
        sole_height = shoe.translation.z + min((sole_rotation @ point).z for point in sole)
        # Keep weight on the right shoe. The airborne left shoe catches the backward shift.
        plant = ease(frame / (6. if side == 'L' else 8.))
        turn = sole_rotation.slerp(Quaternion(), plant)
        ankle = Vector((shoe.translation.x, shoe.translation.y, 0.))
        if side == 'L':
            ankle.x += .053 * plant
            ankle.y += (.145 - ankle.y) * plant
        ankle.z = (1. - plant) * sole_height + .005 * plant - min((turn @ point).z for point in sole)
        pose.leg(side, ankle, turn)
