"""Hurdle trips with a planted support foot and a forward fall onto the road."""

from mathutils import Matrix, Vector

from clip_crash import _animate, _shoe
from clip_headphone_adjust import _solve_arm_ik
from clip_hit import ease
from clip_jump_land import RUN_CONTACT_FRAME, jump
from runner_motion import run

HURDLE_HIT_FRAMES = 40
HURDLE_AIR_CONTACT_FRAME = 8
HURDLE_AIR_FRAMES = HURDLE_HIT_FRAMES + 3
HURDLE_HIT_REVIEW = (0, 4, 8, 13, 18, 23, 34, HURDLE_HIT_FRAMES)
HURDLE_AIR_REVIEW = (0, 4, HURDLE_AIR_CONTACT_FRAME, 16, 21, 26, 37, HURDLE_AIR_FRAMES)
KNEES_TOWARD_ROAD = Vector((0., -1., -3.))


def _plant_support_shoe(pose, soles):
    # Run's right midstance at frame 11. Keep the shoe at that world position as the hips pass it.
    _shoe(pose, soles['R'], 'R', -.157, .054, .004, 3)


def _lean(pose, x, height, depth, pitch, roll, yaw):
    pose.move_pelvis(x, height, depth)
    pose.rotate('pelvis', pitch=pitch, roll=roll, yaw=yaw)
    pose.rotate('spine', pitch=6, roll=1, yaw=-2)
    pose.rotate('chest', pitch=7, roll=-2, yaw=2)
    pose.rotate('neck', pitch=-.32 * pitch, yaw=-.20 * yaw)
    pose.rotate('head', pitch=-.28 * pitch, roll=-.50 * roll, yaw=-.30 * yaw)


def _reach_forward(pose, left_pitch, right_pitch):
    for side, sign, pitch in (('L', 1, left_pitch), ('R', -1, right_pitch)):
        pose.rotate(f'upper_arm.{side}', pitch=pitch, roll=sign * 12, yaw=sign * -4)
        pose.rotate(f'forearm.{side}', pitch=-46, roll=sign * 4)
        pose.rotate(f'hand.{side}', pitch=-5)


def _trip(pose, soles):
    # The swinging shoe checks against the rail while the support leg takes the weight.
    _lean(pose, -.018, .580, -.050, 25, -5, -5)
    _reach_forward(pose, -38, -47)
    _plant_support_shoe(pose, soles)
    _shoe(pose, soles['L'], 'L', .157, -.137, .118, 34)


def _air_touchdown(pose, soles):
    _lean(pose, -.022, .522, -.081, 30, -7, -6)
    _reach_forward(pose, -43, -48)
    _plant_support_shoe(pose, soles)
    _shoe(pose, soles['L'], 'L', .157, .034, .086, 31)


def _fold(pose, soles):
    _lean(pose, -.033, .449, -.126, 43, -9, -7)
    _reach_forward(pose, -48, -53)
    _plant_support_shoe(pose, soles)
    _shoe(pose, soles['L'], 'L', .165, .069, .041, 44)


def _catch(pose, soles):
    # Fold over the planted shoe until the knee and palm catch the fall.
    _lean(pose, -.039, .341, -.209, 57, -11, -7)
    pose.rotate('head', pitch=-12, roll=5, yaw=2)
    _reach_forward(pose, -42, -46)
    _plant_support_shoe(pose, soles)
    _shoe(pose, soles['L'], 'L', .170, .198, .005, 48)


def _roll_off_toe(pose, soles):
    _lean(pose, -.040, .328, -.235, 62, -10, -6)
    _shoe(pose, soles['L'], 'L', .170, .190, .006, 50, KNEES_TOWARD_ROAD)
    _shoe(pose, soles['R'], 'R', -.160, .100, .006, 40, KNEES_TOWARD_ROAD)


def _give_way(pose, soles):
    # The bracing knee folds, the supporting heel rolls off the road and the legs trail the hips.
    _lean(pose, -.041, .268, -.314, 71, -8, -6)
    pose.rotate('neck', pitch=-24, yaw=7)
    pose.rotate('head', pitch=-17, yaw=9)
    _shoe(pose, soles['L'], 'L', .171, .159, .010, 52, KNEES_TOWARD_ROAD)
    _shoe(pose, soles['R'], 'R', -.161, .151, .007, 67, KNEES_TOWARD_ROAD)


def _lie_on_road(pose, soles, settle):
    _lean(pose, -.043, .149 - .006 * settle, -.414 - .017 * settle,
          82.5 + .5 * settle, -4 + 2 * settle, -4)
    pose.rotate('spine', pitch=3, roll=1)
    pose.rotate('chest', pitch=2, roll=-2)
    # Lift the chin on contact, then let the head turn and lower with the chest.
    pose.rotate('neck', pitch=-27 + 10 * settle, yaw=7)
    pose.rotate('head', pitch=-19 + 15 * settle, roll=9, yaw=15 + 5 * settle)
    _shoe(pose, soles['L'], 'L', .187, .076 - .010 * settle, .011, 73, KNEES_TOWARD_ROAD)
    _shoe(pose, soles['R'], 'R', -.171, .109 - .024 * settle, .010, 74, KNEES_TOWARD_ROAD)


def _chest_contact(pose, soles):
    _lie_on_road(pose, soles, 0.)


def _settle(pose, soles):
    _lie_on_road(pose, soles, 1.)


def _catch_with_hands(pose, weight, slide):
    if weight == 0.:
        return
    for side, catch, rest in (('L', (.26, -.555, .171), (.31, -.900, .104)),
                               ('R', (-.295, -.549, .121), (-.31, -.949, .103))):
        sign = 1 if side == 'L' else -1
        joints = tuple(f'{joint}.{side}' for joint in ('upper_arm', 'forearm', 'hand'))
        previous = [pose.rotations[joint] for joint in joints]
        wrist = Vector(catch).lerp(Vector(rest), slide)
        palm = Vector((sign * .11, -.56, -.82)).lerp(Vector((sign * .13, -.99, .04)), slide)
        _solve_arm_ik(pose, side, wrist, Vector((sign * .91, .17, .32)), palm)
        for joint, start in zip(joints, previous):
            pose.rotations[joint] = start.slerp(pose.rotations[joint], weight)


def _fall(pose, frame, soles, approach, catch_frame):
    since_catch = frame - catch_frame
    knees = Vector((0., -1., -3. * ease(since_catch / 5.)))
    keys = (*approach, (catch_frame, _catch), (catch_frame + 2, _roll_off_toe), (catch_frame + 5, _give_way),
            (catch_frame + 10, _chest_contact), (catch_frame + 21, _settle))
    _animate(pose, frame, soles, keys, knees)
    _catch_with_hands(pose, ease((since_catch + 7.) / 7.), ease((since_catch - 2.) / 8.))


def hurdle_hit(pose, frame, soles):
    run(pose, RUN_CONTACT_FRAME, soles)
    _fall(pose, frame, soles, ((0, None), (4, _trip), (8, _fold)), catch_frame=13)


def hurdle_hit_left(pose, frame, soles):
    hurdle_hit(pose, frame, soles)
    # Reflect in the rig's sagittal plane and swap limbs, including their rest axes.
    reflection = Matrix.Diagonal((-1., 1., 1.))
    rotations = pose.rotations.copy()
    for name, rest in pose.rest.items():
        opposite = name
        if name.endswith('.L'):
            opposite = f'{name[:-2]}.R'
        elif name.endswith('.R'):
            opposite = f'{name[:-2]}.L'
        axes = pose.rest[opposite].to_3x3()
        rotation = axes @ rotations[opposite].to_matrix() @ axes.transposed()
        local_axes = rest.to_3x3()
        pose.rotations[name] = (local_axes.transposed() @ reflection @ rotation @ reflection @ local_axes).to_quaternion()
    pelvis = pose.rest['pelvis'].to_3x3()
    pose.pelvis_location = pelvis.transposed() @ reflection @ pelvis @ pose.pelvis_location


def hurdle_air_hit(pose, frame, soles):
    jump(pose, 7, soles)
    _fall(pose, frame, soles, ((0, None), (HURDLE_AIR_CONTACT_FRAME, _air_touchdown), (11, _fold)), catch_frame=16)
