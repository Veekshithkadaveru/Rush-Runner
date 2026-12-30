"""Local quaternion poses for authored runner actions on the A2 skeleton."""

from bisect import bisect_right
from math import cos, radians, sin, sqrt, tau

from mathutils import Euler, Matrix, Vector


class RunnerPose:
    def __init__(self, rig):
        self.rest = {bone.name: bone.matrix_local.copy() for bone in rig.data.bones}
        self.parents = {bone.name: bone.parent.name if bone.parent else None for bone in rig.data.bones}
        self.bind = {name: self.rest[parent].inverted() @ self.rest[name] if parent else self.rest[name]
                     for name, parent in self.parents.items()}
        self.lengths = {bone.name: bone.length for bone in rig.data.bones}
        self.rotations = {name: Matrix.Identity(3).to_quaternion() for name in self.rest}
        self.pelvis_location = Vector((0, 0, 0))

    def rotate(self, name, pitch=0, roll=0, yaw=0):
        rest_axes = self.rest[name].to_3x3()
        turn = Euler(tuple(map(radians, (pitch, roll, yaw))), 'XYZ').to_matrix()
        self.rotations[name] = (rest_axes.transposed() @ turn @ rest_axes).to_quaternion()

    def world(self, name):
        parent = self.parents[name]
        basis = self.rotations[name].to_matrix().to_4x4()
        if name == 'pelvis':
            basis.translation = self.pelvis_location
        local = self.bind[name] @ basis
        return self.world(parent) @ local if parent else local

    def move_pelvis(self, x, height, y=0):
        offset = Vector((x, y, height - self.rest['pelvis'].translation.z))
        self.pelvis_location = self.rest['pelvis'].to_3x3().transposed() @ offset

    def leg(self, side, ankle, shoe_turn, knee_direction=None):
        """Solve a two-bone leg towards the ankle, bending towards the knee direction."""
        thigh, shin, foot = (f'{joint}.{side}' for joint in ('thigh', 'shin', 'foot'))
        base = self.world('pelvis') @ self.bind[thigh]
        delta = ankle - base.translation
        a, b = self.lengths[thigh], self.lengths[shin]
        reach = delta.length
        if not abs(a - b) < reach < a + b:
            raise ValueError(f'{side} ankle is out of reach: {reach:.4f} m (maximum {a + b:.4f} m)')
        line = delta / reach
        forward = Vector((0, -1, 0)) if knee_direction is None else knee_direction
        pole = (forward - line * forward.dot(line)).normalized()
        projected = (a*a - b*b + reach*reach) / (2 * reach)
        upper = line * projected + pole * sqrt(a*a - projected*projected)
        self.aim(thigh, base, upper)
        self.aim(shin, self.world(thigh) @ self.bind[shin], delta - upper)
        inherited = (self.world(shin) @ self.bind[foot]).to_quaternion()
        self.rotations[foot] = inherited.inverted() @ shoe_turn @ self.rest[foot].to_quaternion()

    def aim(self, name, inherited, direction):
        local = inherited.to_3x3().transposed() @ direction
        self.rotations[name] = Vector((0, 1, 0)).rotation_difference(local.normalized())


def idle(pose, frame, _soles):
    phase = tau * frame / 120
    breath = sin(phase) + .12 * sin(2 * phase - .35)
    shoulders = sin(phase - tau * 4 / 120)
    shift = sin(phase + .45)
    pose.move_pelvis(.021 * shift, .641 + .0035 * breath)
    pose.rotate('pelvis', pitch=.7, roll=2.2 * shift, yaw=2.5 * shift)
    pose.rotate('spine', pitch=-.8 * breath, roll=-.8 * shift, yaw=-1.8 * shift)
    pose.rotate('chest', pitch=-1.4 * breath, roll=-.7 * shift, yaw=-1.6 * shift)
    pose.rotate('neck', pitch=.65 * breath, yaw=1.0 * sin(phase - .7))
    pose.rotate('head', pitch=1.15 * sin(phase - 1.2), roll=1.3 * sin(phase + 1.4),
                yaw=2.4 * sin(phase - .95))
    for side, sign in (('L', 1), ('R', -1)):
        pose.rotate(f'upper_arm.{side}', pitch=-2 + sign * 2 * shift + shoulders,
                    roll=sign * (5 + 1.3 * shoulders), yaw=sign * 1.1 * shift)
        pose.rotate(f'forearm.{side}', pitch=-10 + sign * 2 * shoulders)
        pose.rotate(f'hand.{side}', pitch=2 + sign * shift, roll=sign * -2)
        pose.leg(side, pose.rest[f'foot.{side}'].translation, Matrix.Identity(3).to_quaternion())


RUN_FRAMES = 18
STEP_FRAMES = RUN_FRAMES // 2
TOE_OFF = 4.0
RUN_CONTACT_Y = -.214
RUN_GROUND_SPEED = .134
RUN_TOE_OFF_Y = RUN_CONTACT_Y + RUN_GROUND_SPEED * TOE_OFF
RUN_SWING_KEYS = (
    (TOE_OFF, RUN_TOE_OFF_Y, RUN_GROUND_SPEED),
    (5.2, .391, 0.0),
    (8.0, .303, -.074),
    (10.5, .045, -.127),
    (13.4, -.230, -.048),
    (15.8, -.264, 0.0),
    (RUN_FRAMES, RUN_CONTACT_Y, RUN_GROUND_SPEED),
)
# Compress on contact and reach the highest point after the foot has left the road.
RUN_HIP_HEIGHT = ((0, .624), (1.25, .612), (2.5, .622), (TOE_OFF, .632),
                  (5.7, .673), (6.5, .680), (7.4, .675), (8.4, .643))
SHOE_PITCH = ((0, -4), (1.0, 0), (2.0, 3), (3.0, 21), (TOE_OFF, 53), (5.6, 65),
              (7.5, 52), (9.6, 28), (12.1, 5), (14.8, -9), (17.0, -7))
# Millimeter-scale offsets during contact account for foot roll between the GLB's 30 fps keys.
SOLE_LIFT = ((0, .005), (1, .005), (2, .004), (3, .011), (TOE_OFF, .014),
             (4.8, .091), (5.8, .169), (7.3, .252), (8.1, .259),
             (9.5, .200), (11.1, .177), (12.9, .153), (14.8, .123), (16.6, .086), (17.45, .047))


def periodic_curve(keys, frame, period):
    """Monotone cubic segments, with the same tangent on both sides of a loop seam."""
    frame %= period
    i = bisect_right(keys, (frame, float('inf'))) - 1

    def key(index):
        cycle, offset = divmod(index, len(keys))
        time, value = keys[offset]
        return time + cycle * period, value

    def tangent(previous, following):
        return 2 * previous * following / (previous + following) if previous * following > 0 else 0

    before, a, b, after = (key(index) for index in range(i - 1, i + 3))
    width = b[0] - a[0]
    t = (frame - a[0]) / width
    secant = (b[1] - a[1]) / width
    m_a = tangent((a[1] - before[1]) / (a[0] - before[0]), secant) * width
    m_b = tangent(secant, (after[1] - b[1]) / (after[0] - b[0])) * width
    return ((1 + 2*t) * a[1] + t * m_a) * (1 - t)**2 + ((3 - 2*t) * b[1] + (t - 1) * m_b) * t*t


def _hermite(t, p0, m0, p1, m1):
    return (2*t**3 - 3*t**2 + 1) * p0 + (t**3 - 2*t**2 + t) * m0 + (-2*t**3 + 3*t**2) * p1 + (t**3 - t**2) * m1


def ankle_travel(frame):
    # Constant rearward travel during stance, then a trailing follow-through peak,
    # brisk swing recovery, and a late forward reach that paws back into contact.
    step = frame % RUN_FRAMES
    if step <= TOE_OFF:
        return RUN_CONTACT_Y + RUN_GROUND_SPEED * step
    for (t0, p0, m0), (t1, p1, m1) in zip(RUN_SWING_KEYS, RUN_SWING_KEYS[1:]):
        if step <= t1:
            span = t1 - t0
            return _hermite((step - t0) / span, p0, m0 * span, p1, m1 * span)
    return RUN_CONTACT_Y


def run(pose, frame, soles):
    phase = tau * frame / RUN_FRAMES
    weight_shift = cos(phase - .45)
    hips = cos(phase - .08)
    shoulders = cos(phase + .15)
    compression = cos(tau * (frame - 1.4) / STEP_FRAMES)
    pelvis_pitch, spine_pitch, chest_pitch = 12.5, 6.1, 7.2
    total_pitch = pelvis_pitch + spine_pitch + chest_pitch
    pose.move_pelvis(.010 * weight_shift, periodic_curve(RUN_HIP_HEIGHT, frame, STEP_FRAMES))
    pose.rotate('pelvis', pitch=pelvis_pitch + 1.0 * compression, roll=2.8 * weight_shift, yaw=-10.0 * hips)
    pose.rotate('spine', pitch=spine_pitch + .6 * compression, roll=-1.2 * weight_shift, yaw=6.2 * hips)
    pose.rotate('chest', pitch=chest_pitch + .6 * compression, roll=-1.6 * weight_shift, yaw=7.2 * shoulders)
    pose.rotate('neck', pitch=-total_pitch * .45 - .8 * compression, yaw=2.5 * hips - 4.0 * shoulders)
    pose.rotate('head', pitch=-total_pitch * .55 - 1.1 * compression, roll=-.5 * weight_shift, yaw=-1.5 * shoulders)

    for side, offset, sign in (('L', 0, 1), ('R', STEP_FRAMES, -1)):
        step = (frame + offset) % RUN_FRAMES
        arm_phase = tau * step / RUN_FRAMES
        swing = cos(arm_phase + .30)
        back = max(0., swing)
        forward = max(0., -swing)
        # Offset negative pitch to balance world arm swing against the forward torso lean,
        # flare outward on backswing to clear the backpack, and tuck slightly inward up front.
        pose.rotate(f'upper_arm.{side}', pitch=56 * swing - 15,
                    roll=sign * (5.0 + 11.0 * back),
                    yaw=sign * (7.0 * back - 10.0 * forward))
        # Elbow flex and wrist pitch open slightly on backswing and drive tighter up front.
        pose.rotate(f'forearm.{side}', pitch=-86 + 16 * cos(arm_phase - .35), roll=sign * 4)
        pose.rotate(f'hand.{side}', pitch=8 + 6 * cos(arm_phase - .80), roll=sign * -4)

        shoe_turn = Euler((radians(periodic_curve(SHOE_PITCH, step, RUN_FRAMES)), 0, 0)).to_quaternion()
        lift = periodic_curve(SOLE_LIFT, step, RUN_FRAMES)
        ground_offset = min((shoe_turn @ vertex).z for vertex in soles[side])
        ankle = Vector((pose.rest[f'foot.{side}'].translation.x, ankle_travel(step), lift - ground_offset))
        pose.leg(side, ankle, shoe_turn)


CLIPS = {'Idle': (120, idle), 'Run': (RUN_FRAMES, run)}
LOOP_CLIPS = {'Idle', 'Run'}
REVIEW_BEATS = {
    'Idle': tuple(range(0, 121, 30)),
    'Run': (0, 2, 4, 5, 7, 8, 9, 12, 16),
}

# Import standalone clip modules after the base pose functions are defined.
from clip_backflip import (CLIP_FRAMES as BACKFLIP_FRAMES, CLIP_NAME as BACKFLIP_NAME,
                           REVIEW_FRAMES as BACKFLIP_REVIEW, backflip)
from clip_headphone_adjust import (CLIP_FRAMES as HEADPHONE_ADJUST_FRAMES, CLIP_NAME as HEADPHONE_ADJUST_NAME,
                                   REVIEW_FRAMES as HEADPHONE_ADJUST_REVIEW, headphone_adjust)
from clip_crash import AIR_CRASH_FRAMES, AIR_CRASH_REVIEW, HIT_FRAMES, HIT_REVIEW, air_crash, hit
from clip_hurdle import (HURDLE_AIR_FRAMES, HURDLE_AIR_REVIEW, HURDLE_HIT_FRAMES, HURDLE_HIT_REVIEW,
                         hurdle_air_hit, hurdle_hit, hurdle_hit_left)
from clip_jump_land import JUMP_FRAMES, JUMP_REVIEW, LAND_FRAMES, LAND_REVIEW, jump, land
from clip_look_around import (CLIP_FRAMES as LOOK_AROUND_FRAMES, CLIP_NAME as LOOK_AROUND_NAME,
                              REVIEW_FRAMES as LOOK_AROUND_REVIEW, look_around)
from clip_slide import SLIDE_FRAMES, SLIDE_REVIEW, slide
from clip_stretch import (CLIP_FRAMES as STRETCH_FRAMES, CLIP_NAME as STRETCH_NAME,
                          REVIEW_FRAMES as STRETCH_REVIEW, stretch)
from clip_victory import (CLIP_FRAMES as VICTORY_FRAMES, CLIP_NAME as VICTORY_NAME,
                          REVIEW_FRAMES as VICTORY_REVIEW, victory)

CLIPS.update({
    HEADPHONE_ADJUST_NAME: (HEADPHONE_ADJUST_FRAMES, headphone_adjust),
    LOOK_AROUND_NAME: (LOOK_AROUND_FRAMES, look_around),
    STRETCH_NAME: (STRETCH_FRAMES, stretch),
    BACKFLIP_NAME: (BACKFLIP_FRAMES, backflip),
    VICTORY_NAME: (VICTORY_FRAMES, victory),
    'Jump': (JUMP_FRAMES, jump),
    'Land': (LAND_FRAMES, land),
    'Slide': (SLIDE_FRAMES, slide),
    'Hit': (HIT_FRAMES, hit),
    'HurdleHit': (HURDLE_HIT_FRAMES, hurdle_hit),
    'HurdleHitLeft': (HURDLE_HIT_FRAMES, hurdle_hit_left),
    'HurdleAirHit': (HURDLE_AIR_FRAMES, hurdle_air_hit),
    'AirCrash': (AIR_CRASH_FRAMES, air_crash),
})
REVIEW_BEATS.update({
    HEADPHONE_ADJUST_NAME: HEADPHONE_ADJUST_REVIEW,
    LOOK_AROUND_NAME: LOOK_AROUND_REVIEW,
    STRETCH_NAME: STRETCH_REVIEW,
    BACKFLIP_NAME: BACKFLIP_REVIEW,
    VICTORY_NAME: VICTORY_REVIEW,
    'Jump': JUMP_REVIEW,
    'Land': LAND_REVIEW,
    'Slide': SLIDE_REVIEW,
    'Hit': HIT_REVIEW,
    'HurdleHit': HURDLE_HIT_REVIEW,
    'HurdleHitLeft': HURDLE_HIT_REVIEW,
    'HurdleAirHit': HURDLE_AIR_REVIEW,
    'AirCrash': AIR_CRASH_REVIEW,
})
