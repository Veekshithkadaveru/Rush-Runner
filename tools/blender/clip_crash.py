"""Grounded and airborne knockdowns after a frontal impact."""

from bisect import bisect_right
from copy import copy
from math import radians

from mathutils import Quaternion, Vector

from clip_headphone_adjust import _solve_arm_ik
from clip_hit import ease, hit_recoil
from clip_jump_land import jump

HIT_FRAMES = 32
HIT_REVIEW = (0, 4, 9, 14, 19, 23, 26, HIT_FRAMES)
AIR_CRASH_CONTACT_FRAME = 8
AIR_CRASH_FRAMES = 35
AIR_CRASH_REVIEW = (0, 3, AIR_CRASH_CONTACT_FRAME, 12, 17, 22, 29, AIR_CRASH_FRAMES)
KNEES_UP = Vector((0., -1., 3.))
KNEES_TO_SIDE = Vector((-2.6, -1., 1.))


def _shoe(pose, sole, side, x, y, clearance, pitch, knee_direction=None):
    turn = Quaternion((1, 0, 0), radians(pitch))
    sole_offset = min((turn @ point).z for point in sole)
    pose.leg(side, Vector((x, y, clearance - sole_offset)), turn, knee_direction)


def _recoil(pose, soles):
    # The lead leg buckles as the shoulders and both arms snap back.
    pose.move_pelvis(-.025, .612, .055)
    pose.rotate('pelvis', pitch=-20, roll=5, yaw=-12)
    pose.rotate('spine', pitch=-7, roll=-5, yaw=4)
    pose.rotate('chest', pitch=-7, roll=4, yaw=12)
    pose.rotate('neck', pitch=10, yaw=-7)
    pose.rotate('head', pitch=19, roll=-6, yaw=-10)
    pose.rotate('upper_arm.L', pitch=-71, roll=47, yaw=8)
    pose.rotate('forearm.L', pitch=-34, roll=4)
    pose.rotate('hand.L', pitch=15)
    pose.rotate('upper_arm.R', pitch=-31, roll=-67, yaw=-12)
    pose.rotate('forearm.R', pitch=-49, roll=-6)
    pose.rotate('hand.R', pitch=12)
    _shoe(pose, soles['L'], 'L', .155, -.085, .208, 26)
    _shoe(pose, soles['R'], 'R', -.177, .114, .005, 11)


def _air_recoil(pose, soles):
    _recoil(pose, soles)
    _shoe(pose, soles['R'], 'R', -.208, .182, .098, 37)


def _flail(pose, soles):
    pose.move_pelvis(-.039, .608, .037)
    pose.rotate('pelvis', pitch=6, roll=-11, yaw=-19)
    pose.rotate('spine', pitch=4, roll=-6, yaw=-6)
    pose.rotate('chest', pitch=9, roll=-2, yaw=-8)
    pose.rotate('neck', pitch=-7, yaw=8)
    pose.rotate('head', pitch=3, roll=5, yaw=16)
    pose.rotate('upper_arm.L', pitch=-57, roll=32, yaw=8)
    pose.rotate('forearm.L', pitch=-21, roll=8)
    pose.rotate('hand.L', pitch=8)
    pose.rotate('upper_arm.R', pitch=17, roll=-71, yaw=-8)
    pose.rotate('forearm.R', pitch=-28, roll=-3)
    pose.rotate('hand.R', pitch=3)
    _shoe(pose, soles['L'], 'L', .148, .131, .221, 44)
    _shoe(pose, soles['R'], 'R', -.234, -.123, .067, -17)


def _catch_step(pose, soles):
    _lean_back(pose, -.042, .548, .052, -9, -7)
    _spread_arms(pose, -36)
    _shoe(pose, soles['L'], 'L', .155, .235, .104, 41)
    _shoe(pose, soles['R'], 'R', -.215, -.158, .005, -5)


def _lean_back(pose, x, height, depth, pitch, roll):
    pose.move_pelvis(x, height, depth)
    pose.rotate('pelvis', pitch=pitch, roll=roll, yaw=-9)
    pose.rotate('spine', pitch=-4, roll=1, yaw=1)
    pose.rotate('chest', pitch=-3, roll=-2, yaw=-2)
    pose.rotate('neck', pitch=-.24 * pitch, yaw=6)
    pose.rotate('head', pitch=-.16 * pitch, roll=3, yaw=7)


def _spread_arms(pose, pitch):
    for side, sign in (('L', 1), ('R', -1)):
        pose.rotate(f'upper_arm.{side}', pitch=pitch, roll=sign * 35, yaw=-sign * 5)
        pose.rotate(f'forearm.{side}', pitch=-29, roll=sign * 7)
        pose.rotate(f'hand.{side}', pitch=8)


def _buckle(pose, soles):
    _lean_back(pose, -.051, .434, .173, -28, -8)
    _spread_arms(pose, 16)
    _shoe(pose, soles['L'], 'L', .198, .145, .023, 8)
    _shoe(pose, soles['R'], 'R', -.181, -.078, .005, -10)


def _hands_on_road(pose, left, right):
    for side, point, sign in (('L', left, 1), ('R', right, -1)):
        # Tuck the loaded elbow toward the torso as that shoulder rolls down.
        elbow = Vector((.92, .18, .23)) if side == 'L' else Vector((.90, -.10, .25))
        _solve_arm_ik(pose, side, Vector(point), elbow,
                      Vector((sign * .25, -.95, -.18)))


def _hips_down(pose, soles):
    _lean_back(pose, -.071, .183, .265, -45, -28)
    _hands_on_road(pose, (.31, .427, .102), (-.37, .485, .129))
    _shoe(pose, soles['L'], 'L', .214, .036, .005, 4, KNEES_UP)
    _shoe(pose, soles['R'], 'R', -.205, -.144, .006, -17, KNEES_UP)


def _back_on_road(pose, soles, settle):
    # Roll onto one shoulder as the hips go down. The pack follows the turn.
    _lean_back(pose, -.105, .255 - .007 * settle, .312 + .020 * settle, -77 - settle, -64 - settle)
    pose.rotate('neck', pitch=25 - 9 * settle, yaw=6)
    pose.rotate('head', pitch=15 - 7 * settle, roll=6, yaw=11)
    _hands_on_road(pose, (.17, .451, .150), (-.38, .505, .125))
    _shoe(pose, soles['L'], 'L', .058, -.113 - .014 * settle, .022, -19, KNEES_TO_SIDE)
    _shoe(pose, soles['R'], 'R', -.241, -.069 - .020 * settle, .006, -14, KNEES_TO_SIDE)


def _shoulder_contact(pose, soles):
    _back_on_road(pose, soles, 0.)


def _rest(pose, soles):
    _back_on_road(pose, soles, 1.)


def _shoe_pose(pose, sole, side):
    name = f'foot.{side}'
    matrix = pose.world(name)
    turn = (matrix @ pose.rest[name].inverted()).to_quaternion()
    ankle = matrix.translation
    clearance = ankle.z + min((turn @ point).z for point in sole)
    return ankle, turn, clearance


def _blend(pose, target, soles, weight, knee_direction=None):
    shoe_poses = {side: (_shoe_pose(pose, sole, side), _shoe_pose(target, sole, side))
                  for side, sole in soles.items()}
    pose.pelvis_location = pose.pelvis_location.lerp(target.pelvis_location, weight)
    for joint, rotation in target.rotations.items():
        pose.rotations[joint] = pose.rotations[joint].slerp(rotation, weight)
    for side, ((start, start_turn, start_height), (end, end_turn, end_height)) in shoe_poses.items():
        turn = start_turn.slerp(end_turn, weight)
        ankle = start.lerp(end, weight)
        clearance = (1. - weight) * start_height + weight * end_height
        ankle.z = clearance - min((turn @ point).z for point in soles[side])
        pose.leg(side, ankle, turn, knee_direction)


def _animate(pose, frame, soles, keys, knee_direction=None):
    index = bisect_right(keys, frame, key=lambda key: key[0]) - 1
    start, start_pose = keys[index]
    if start_pose is not None:
        start_pose(pose, soles)
    if frame == start or index == len(keys) - 1:
        return
    end, end_pose = keys[index + 1]
    target = copy(pose)
    target.rotations = pose.rotations.copy()
    end_pose(target, soles)
    _blend(pose, target, soles, ease((frame - start) / (end - start)), knee_direction)


def _fall_back(pose, frame, soles, approach, buckle_frame):
    knees = Vector((0., -1., 3. * ease((frame - buckle_frame) / 5.)))
    knees = knees.lerp(KNEES_TO_SIDE, ease((frame - buckle_frame - 5.) / 5.))
    _animate(pose, frame, soles, (*approach, (buckle_frame, _buckle), (buckle_frame + 5, _hips_down),
                                  (buckle_frame + 10, _shoulder_contact), (buckle_frame + 17, _rest)), knees)


def hit(pose, frame, soles):
    recoil_frame = 5
    hit_recoil(pose, min(frame, recoil_frame), soles)
    if frame > recoil_frame:
        _fall_back(pose, frame, soles, ((recoil_frame, None),), buckle_frame=9)


def air_crash(pose, frame, soles):
    jump(pose, 7, soles)
    _fall_back(pose, frame, soles, ((0, None), (2, _air_recoil), (5, _flail),
                                    (AIR_CRASH_CONTACT_FRAME, _catch_step)), buckle_frame=12)
