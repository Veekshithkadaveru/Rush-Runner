"""Check the packaged rig and sampled clips with Python 3, without Blender."""

import argparse
from bisect import bisect_right
import math
from pathlib import Path
import struct

from check_backflip import check_backflip
from check_runner_rig import (PARENTS, RIGGED, STATIC, check as check_rig, local_matrix,
                              multiply, primitive, read_glb, require, unpack)
from check_victory import check_victory

FPS = 30
LOOP_CLIPS = ('Idle', 'Run')
HURDLE_CLIPS = ('HurdleHit', 'HurdleHitLeft', 'HurdleAirHit')
EXPECTED_CLIPS = ('Idle', 'Run', 'HeadphoneAdjust', 'LookAround', 'Stretch', 'Backflip', 'Victory',
                  'Jump', 'Land', 'Slide', 'Hit', 'AirCrash', *HURDLE_CLIPS)
CHANNEL_SIZE = {'translation': 3, 'rotation': 4, 'scale': 3}


def unit(values):
    length = math.hypot(*values)
    return tuple(value / length for value in values)


def lerp(a, b, t):
    return tuple(x + (y - x) * t for x, y in zip(a, b))


def slerp(a, b, t):
    dot = sum(x*y for x, y in zip(a, b))
    if dot < 0:
        b, dot = tuple(-value for value in b), -dot
    if dot >= .9995:
        return unit(lerp(a, b, t))
    angle = math.acos(dot)
    return tuple((x * math.sin((1 - t) * angle) + y * math.sin(t * angle)) / math.sin(angle)
                 for x, y in zip(a, b))


class Clip:
    def __init__(self, doc, binary, animation, joints):
        self.name = animation['name']
        samplers = animation['samplers']
        self.channels = {}
        for channel in animation['channels']:
            target, sampler = channel['target'], samplers[channel['sampler']]
            node, path = target['node'], target['path']
            require(node in joints and path in CHANNEL_SIZE, f'{self.name}: unexpected target {target}')
            require((node, path) not in self.channels, f'{self.name}: duplicate {target}')
            interpolation = sampler.get('interpolation', 'LINEAR')
            require(interpolation in ('LINEAR', 'STEP'), f'{self.name}: expected sampled animation keys')
            times = [t[0] for t in unpack(doc, binary, sampler['input'])]
            values = unpack(doc, binary, sampler['output'])
            require(len(times) == len(values) >= 2 and abs(times[0]) < 1e-6
                    and all(math.isfinite(t) for t in times) and all(b > a for a, b in zip(times, times[1:])),
                    f'{self.name}: invalid time keys for {target}')
            require(all(len(value) == CHANNEL_SIZE[path] and all(map(math.isfinite, value)) for value in values),
                    f'{self.name}: invalid {path} keys for {target}')
            if path == 'rotation':
                require(all(abs(math.hypot(*v) - 1) < .001 for v in values), f'{self.name}: non-unit quaternion')
                values = [unit(value) for value in values]
            if path == 'scale':
                require(all(math.dist(value, (1, 1, 1)) < 1e-4 for value in values),
                        f'{self.name}: the motion must preserve unit scale')
            self.channels[node, path] = times, values, interpolation
        require(self.channels, f'{self.name}: no animated joints')
        self.duration = max(times[-1] for times, _, _ in self.channels.values())
        # Include each sampler's authored keys so a short excursion cannot hide between frames.
        self.key_times = {time for times, _, _ in self.channels.values() for time in times}

    def local_transforms(self, time):
        transforms = {}
        for (node, path), (times, values, interpolation) in self.channels.items():
            i = bisect_right(times, time) - 1
            if i < 0 or i == len(times) - 1 or interpolation == 'STEP':
                value = values[max(0, i)]
            else:
                fraction = (time - times[i]) / (times[i + 1] - times[i])
                interpolate = slerp if path == 'rotation' else lerp
                value = interpolate(values[i], values[i + 1], fraction)
            transforms.setdefault(node, {})[path] = value
        return transforms


class RunnerAsset:
    def __init__(self, path):
        self.doc, self.binary = read_glb(path)
        self.nodes = self.doc['nodes']
        self.parents = {child: i for i, node in enumerate(self.nodes) for child in node.get('children', ())}
        skin = self.doc['skins'][0]
        self.joints = {self.nodes[i]['name']: i for i in skin['joints']}
        self.clips = {}
        for animation in self.doc.get('animations', ()):
            clip = Clip(self.doc, self.binary, animation, set(self.joints.values()))
            require(clip.name and clip.name not in self.clips, f'Duplicate or empty clip name {clip.name!r}')
            self.clips[clip.name] = clip
        self.rest = self.world_pose({})
        self.inverse_binds = {
            self.nodes[i]['name']: [[flat[column * 4 + row] for column in range(4)] for row in range(4)]
            for i, flat in zip(skin['joints'], unpack(self.doc, self.binary, skin['inverseBindMatrices']))
        }

    def world_pose(self, local):
        world = {}

        def matrix(index):
            if index not in world:
                value = local_matrix(self.nodes[index] | local.get(index, {}))
                parent = self.parents.get(index)
                world[index] = value if parent is None else multiply(matrix(parent), value)
            return world[index]

        return {name: matrix(index) for name, index in self.joints.items()}

    def pose(self, clip, time):
        return self.world_pose(clip.local_transforms(time))

    def sole_vertices(self):
        _, data, _ = primitive(self.doc, self.binary)
        names = list(self.joints)
        soles = {f'foot.{side}': [] for side in 'LR'}
        for point, joints, weights in zip(data['POSITION'], data['JOINTS_0'], data['WEIGHTS_0']):
            if point[1] > .060:
                continue
            for joint, weight in zip(joints, weights):
                if weight >= .999 and names[joint] in soles:
                    soles[names[joint]].append(point)
        require(all(soles.values()), 'Could not identify both rigid sole meshes')
        return soles

    def sole_heights(self, poses):
        soles = self.sole_vertices()
        heights = []
        for pose in poses:
            feet = []
            for joint, vertices in soles.items():
                skin = multiply(pose[joint], self.inverse_binds[joint])
                feet.append(min(transform_point(skin, vertex)[1] for vertex in vertices))
            heights.append(tuple(feet))
        return heights

    def vertical_extents(self, poses):
        """Compute world-space height bounds from every skinned vertex in each pose."""
        _, data, _ = primitive(self.doc, self.binary)
        vertices = []
        for (x, y, z), joints, weights in zip(data['POSITION'], data['JOINTS_0'], data['WEIGHTS_0']):
            vertices.append(tuple((joint, x * w, y * w, z * w, w)
                                  for joint, w in zip(joints, weights) if w > 0))
        bounds = []
        for pose in poses:
            rows = [multiply(pose[name], self.inverse_binds[name])[1] for name in self.joints]
            heights = []
            for vertex in vertices:
                height = 0.
                for joint, x, y, z, w in vertex:
                    a, b, c, d = rows[joint]
                    height += a * x + b * y + c * z + d * w
                heights.append(height)
            bounds.append((min(heights), max(heights)))
        return bounds

    def bone_vertices(self, bone_names, min_weight=.999):
        _, data, _ = primitive(self.doc, self.binary)
        names = list(self.joints)
        wanted = set(bone_names)
        result = {name: [] for name in bone_names}
        for point, joints, weights in zip(data['POSITION'], data['JOINTS_0'], data['WEIGHTS_0']):
            for joint, weight in zip(joints, weights):
                if weight >= min_weight and names[joint] in wanted:
                    result[names[joint]].append(point)
        return result


def position(matrix):
    return tuple(row[3] for row in matrix[:3])


def rotation_delta(a, b):
    axes_a = [unit(tuple(a[i][j] for i in range(3))) for j in range(3)]
    axes_b = [unit(tuple(b[i][j] for i in range(3))) for j in range(3)]
    trace = sum(x * y for axis_a, axis_b in zip(axes_a, axes_b) for x, y in zip(axis_a, axis_b))
    return math.degrees(math.acos(max(-1, min(1, (trace - 1) / 2))))


def transform_point(matrix, point):
    return tuple(sum(a*b for a, b in zip(row, point)) + row[3] for row in matrix[:3])


def check_loop(clip, frames):
    tolerance = .25 if clip.name == 'Idle' else .5
    for joint in PARENTS:
        first, last = frames[0][joint], frames[-1][joint]
        require(math.dist(position(first), position(last)) <= .001 and rotation_delta(first, last) <= tolerance,
                f'{clip.name}: loop poses differ at {joint}')
        # Compare the incoming and outgoing frame steps at the loop boundary.
        # The relative transforms encode translation and rotation in the same basis.
        steps = [[[b[i][j] - a[i][j] for j in range(4)] for i in range(3)]
                 for a, b in zip((pose[joint] for pose in frames), (pose[joint] for pose in frames[1:]))]
        for columns in (range(3), (3,)):
            def norm(rows):
                return math.hypot(*(row[j] for row in rows for j in columns))

            seam = [[b - a for a, b in zip(first_row, last_row)]
                    for first_row, last_row in zip(steps[0], steps[-1])]
            jump, peak = norm(seam), max(map(norm, steps))
            require(jump <= peak + 1e-5, f'{clip.name}: velocity jumps at {joint} ({jump:.4f} vs {peak:.4f})')


def check_motion(asset, clip, frames, dense):
    soles = asset.sole_vertices()
    heights = []
    slide, pitch, twist = 0., [], []
    for pose in dense:
        skin = {joint: multiply(pose[joint], asset.inverse_binds[joint]) for joint in PARENTS}
        lowest = []
        for joint, vertices in soles.items():
            points = [transform_point(skin[joint], vertex) for vertex in vertices]
            lowest.append(min(p[1] for p in points))
            if clip.name == 'Idle':
                slide = max(slide, max(math.hypot(a[0] - b[0], a[2] - b[2]) for a, b in zip(points, vertices)))
        heights.append(lowest)
        # Remove pelvis rotation to measure the combined spine/chest motion.
        pelvis_inverse = [[skin['pelvis'][j][i] if i < 3 and j < 3 else float(i == j)
                           for j in range(4)] for i in range(4)]
        torso = multiply(pelvis_inverse, skin['chest'])
        pitch.append(math.degrees(math.atan2(torso[2][1], torso[1][1])))
        twist.append(abs(math.degrees(math.atan2(torso[0][2], torso[2][2]))))
        if clip.name == 'Run':
            head = skin['head']
            require(abs(math.degrees(math.atan2(head[2][1], head[1][1]))) <= 5, 'Run: eyes tilt away from track')

    limit = 10 if clip.name == 'Idle' else 30
    require(max(twist) <= limit, f'{clip.name}: torso twist reaches {max(twist):.2f}°')
    if clip.name == 'Idle':
        require(max(abs(y) for feet in heights for y in feet) <= .010 and slide <= .010,
                'Idle: the soles lift, sink or slide')
        sway = [position(pose['pelvis'])[0] for pose in frames]
        require(.030 <= max(sway) - min(sway) <= .060, 'Idle: missing or excessive weight shift')
        print(f'  Sole slide {slide * 1000:.2f} mm | torso twist {max(twist):.2f}°')
        return

    require(8 <= min(pitch) <= max(pitch) <= 15, f'Run: torso pitch {min(pitch):.2f}° to {max(pitch):.2f}°')
    half = (len(frames) - 1) // 2
    require(min(y for feet in heights for y in feet) >= -.015, 'Run: sole sinks below the floor')
    # dense is sampled at half-frame intervals, so the second stance is half*2 samples later.
    for side, offset in enumerate((0, half * 2)):
        step = heights[offset:offset + half * 2]
        stance = [i for i, feet in enumerate(step) if abs(feet[side]) <= .015]
        require(len(stance) >= 4, 'Run: missing stance contact')
        joint = ('foot.L', 'foot.R')[side]
        lateral = [position(dense[offset + i][joint])[0] for i in stance]
        require(max(lateral) - min(lateral) <= .010, 'Run: sideways foot slide during stance')
        require(any(min(feet) > .010 for feet in step), 'Run: missing flight in one half of the cycle')
        other = heights[(offset + half):offset + half * 2]
        require(max(feet[1 - side] for feet in other) >= .10, 'Run: swing foot does not clear the ground')
    bob = [position(pose['pelvis'])[1] for pose in frames]
    require(.04 <= max(bob) - min(bob) <= .08, 'Run: pelvis bounce is out of range')

    worst_distance, worst_angle = 0., 0.
    mirror = (-1, 1, 1)
    for i, a in enumerate(frames[:-1]):
        b = frames[(i + half) % (2 * half)]
        for joint in PARENTS:
            other = joint[:-1] + ('R' if joint.endswith('.L') else 'L') if '.' in joint else joint
            a_delta = multiply(a[joint], asset.inverse_binds[joint])
            b_delta = multiply(b[other], asset.inverse_binds[other])
            reflected = [[a_delta[r][c] * mirror[r] * mirror[c] for c in range(3)] for r in range(3)]
            worst_angle = max(worst_angle, rotation_delta(reflected, b_delta))
            mirrored = tuple(value * sign for value, sign in zip(position(a[joint]), mirror))
            worst_distance = max(worst_distance, math.dist(mirrored, position(b[other])))
    require(worst_distance <= .015 and worst_angle <= 3,
            f'Run: mirrored pose error {worst_distance * 1000:.2f} mm / {worst_angle:.2f}°')
    print(f'  Mirrored error {worst_distance * 1000:.2f} mm / {worst_angle:.2f}° | '
          f'pitch {min(pitch):.1f}–{max(pitch):.1f}° | twist {max(twist):.1f}° | contact and flight on both sides')


def compare_preserved(previous, candidate, *, replacing=()):
    """Compare independent GLB samples, including all original key times."""
    for name, clip in previous.clips.items():
        if name in replacing:
            continue
        exported = candidate.clips.get(name)
        require(exported is not None, f'Previously exported clip {name} is missing')
        require(abs(clip.duration - exported.duration) <= .002, f'{name}: previous duration changed')
        times = clip.key_times | exported.key_times | {i/FPS for i in range(round(clip.duration * FPS))}
        for time in times:
            before, after = previous.pose(clip, time), candidate.pose(exported, time)
            for joint in PARENTS:
                require(math.dist(position(before[joint]), position(after[joint])) <= .001
                        and rotation_delta(before[joint], after[joint]) <= .1,
                        f'{name}: previous pose changed at {joint}, {time:.3f} s')


def check_idle_boundaries(asset, clip, frames, idle_start):
    for label, pose in (('start', frames[0]), ('end', frames[-1])):
        worst_d, worst_a = 0., 0.
        for joint in PARENTS:
            worst_d = max(worst_d, math.dist(position(idle_start[joint]), position(pose[joint])))
            worst_a = max(worst_a, rotation_delta(idle_start[joint], pose[joint]))
        require(worst_d <= .005 and worst_a <= 1.0,
                f'{clip.name}: {label} differs from Idle frame 0 by {worst_d * 1000:.2f} mm / {worst_a:.2f}°')


def check_planted_and_torso(asset, clip, dense):
    soles = asset.sole_vertices()
    heights, slide, pitch, twist, head_yaw = [], 0., [], [], []
    for pose in dense:
        skin = {joint: multiply(pose[joint], asset.inverse_binds[joint]) for joint in PARENTS}
        lowest = []
        for joint, vertices in soles.items():
            points = [transform_point(skin[joint], vertex) for vertex in vertices]
            lowest.append(min(p[1] for p in points))
            slide = max(slide, max(math.hypot(a[0] - b[0], a[2] - b[2]) for a, b in zip(points, vertices)))
        heights.append(lowest)
        pelvis_inverse = [[skin['pelvis'][j][i] if i < 3 and j < 3 else float(i == j)
                           for j in range(4)] for i in range(4)]
        torso = multiply(pelvis_inverse, skin['chest'])
        pitch.append(math.degrees(math.atan2(torso[2][1], torso[1][1])))
        twist.append(abs(math.degrees(math.atan2(torso[0][2], torso[2][2]))))
        head_yaw.append(math.degrees(math.atan2(skin['head'][0][2], skin['head'][2][2])))
    require(max(abs(y) for feet in heights for y in feet) <= .010 and slide <= .010,
            f'{clip.name}: soles lift, sink or slide (max slide {slide * 1000:.2f} mm)')
    return slide, pitch, twist, head_yaw


def check_headphone_adjust(asset, clip, frames, dense, idle_start):
    check_idle_boundaries(asset, clip, frames, idle_start)
    slide, _, twist, _ = check_planted_and_torso(asset, clip, dense)
    require(max(twist) <= 20, f'HeadphoneAdjust: torso twist reaches {max(twist):.2f}°')
    by_bone = asset.bone_vertices(('head', 'hand.R'), min_weight=.5)
    # Right earcup sits on the rigid head shell at negative X in GLB rest coordinates.
    earcup = [p for p in by_bone['head'] if p[0] < -.22 and 1.30 < p[1] < 1.56]
    hand_r = by_bone['hand.R']
    require(earcup and hand_r, 'HeadphoneAdjust: could not locate right earcup or hand vertices')
    min_gap = float('inf')
    for pose in dense:
        head_skin = multiply(pose['head'], asset.inverse_binds['head'])
        hand_skin = multiply(pose['hand.R'], asset.inverse_binds['hand.R'])
        cup_pts = [transform_point(head_skin, p) for p in earcup]
        hand_pts = [transform_point(hand_skin, p) for p in hand_r]
        # Stride subsample for fast stdlib check while preserving tight surface proximity.
        frame_min = min(math.dist(a, b) for a in hand_pts[::2] for b in cup_pts[::2])
        min_gap = min(min_gap, frame_min)
    require(min_gap <= .025, f'HeadphoneAdjust: hand.R stays {min_gap * 1000:.1f} mm away from right earcup')
    print(f'  Sole slide {slide * 1000:.2f} mm | torso twist {max(twist):.2f}° | min earcup gap {min_gap * 1000:.2f} mm')


def check_look_around(asset, clip, frames, dense, idle_start):
    check_idle_boundaries(asset, clip, frames, idle_start)
    slide, _, twist, head_yaw = check_planted_and_torso(asset, clip, dense)
    require(max(twist) <= 25, f'LookAround: torso twist reaches {max(twist):.2f}°')
    peak_left, peak_right = max(head_yaw), min(head_yaw)
    require(35 <= peak_left <= 60, f'LookAround: left head yaw {peak_left:.2f}° outside 35–60°')
    require(-60 <= peak_right <= -35, f'LookAround: right head yaw {peak_right:.2f}° outside -60° to -35°')
    sway = [position(pose['pelvis'])[0] for pose in frames]
    require(.020 <= max(sway) - min(sway) <= .050,
            f'LookAround: pelvis shift span {(max(sway) - min(sway)) * 1000:.1f} mm outside 20–50 mm')
    half_hz = 2 * FPS
    left_hold = sum(1 for y in head_yaw if y >= .9 * peak_left) / half_hz
    right_hold = sum(1 for y in head_yaw if y <= .9 * peak_right) / half_hz
    require(abs(right_hold - left_hold) >= .08,
            f'LookAround: holds too symmetric ({left_hold:.3f} s left vs {right_hold:.3f} s right)')
    # Lead-lag check: head/neck relative to chest vs chest relative to pelvis during initial left turn.
    def crossing(series, level):
        for i in range(len(series) - 1):
            a, b = series[i], series[i + 1]
            if a <= level <= b and b > a:
                return (i + (level - a) / (b - a)) / 2
        return None

    local_head, local_torso = [], []
    for pose in dense:
        skin = {joint: multiply(pose[joint], asset.inverse_binds[joint]) for joint in PARENTS}
        def rel_yaw(parent_name, child_name):
            p = skin[parent_name]
            inv = [[p[j][i] if i < 3 and j < 3 else float(i == j) for j in range(4)] for i in range(4)]
            rel = multiply(inv, skin[child_name])
            return math.degrees(math.atan2(rel[0][2], rel[2][2]))
        local_head.append(rel_yaw('chest', 'head'))
        local_torso.append(rel_yaw('pelvis', 'chest'))
    head_t = crossing(local_head, .5 * max(local_head))
    torso_t = crossing(local_torso, .5 * max(local_torso))
    require(head_t is not None and torso_t is not None and 1.5 <= torso_t - head_t <= 5.0,
            f'LookAround: unexpected head-to-chest lag ({head_t} -> {torso_t} frames)')
    print(f'  Yaw {peak_left:+.1f}° / {peak_right:+.1f}° | twist {max(twist):.1f}° | '
          f'holds {left_hold:.2f}s / {right_hold:.2f}s | lag {torso_t - head_t:.2f} f | slide {slide * 1000:.2f} mm')


def check_stretch(asset, clip, frames, dense, idle_start):
    check_idle_boundaries(asset, clip, frames, idle_start)
    slide, pitch, twist, _ = check_planted_and_torso(asset, clip, dense)
    require(max(twist) <= 20, f'Stretch: torso twist reaches {max(twist):.2f}°')
    require(-14 <= min(pitch) <= -6, f'Stretch: backward arch {min(pitch):.2f}° outside -14° to -6°')
    by_bone = asset.bone_vertices(('head', 'hand.L', 'hand.R'), min_weight=.5)
    cups = {side: [p for p in by_bone['head']
                   if (p[0] > .20 if side == 'L' else p[0] < -.20) and 1.30 < p[1] < 1.62]
            for side in 'LR'}
    max_joint_lift = {'L': 0., 'R': 0.}
    max_tip_y = {'L': 0., 'R': 0.}
    min_cup_gap = {'L': float('inf'), 'R': float('inf')}
    for pose in dense:
        head_skin = multiply(pose['head'], asset.inverse_binds['head'])
        for side in 'LR':
            lift = position(pose[f'hand.{side}'])[1] - position(pose[f'upper_arm.{side}'])[1]
            max_joint_lift[side] = max(max_joint_lift[side], lift)
            hand_skin = multiply(pose[f'hand.{side}'], asset.inverse_binds[f'hand.{side}'])
            hand_pts = [transform_point(hand_skin, p) for p in by_bone[f'hand.{side}']]
            max_tip_y[side] = max(max_tip_y[side], max(p[1] for p in hand_pts))
            if position(pose[f'hand.{side}'])[1] > 1.15:
                cup_pts = [transform_point(head_skin, p) for p in cups[side]]
                gap = min(math.dist(a, b) for a in hand_pts[::2] for b in cup_pts[::2])
                min_cup_gap[side] = min(min_cup_gap[side], gap)
    for side in 'LR':
        require(max_joint_lift[side] >= .25, f'Stretch: hand.{side} lifts only {max_joint_lift[side]:.3f} m over shoulder')
        require(max_tip_y[side] >= 1.45, f'Stretch: {side} fingertips reach only {max_tip_y[side]:.3f} m')
        require(min_cup_gap[side] >= .015, f'Stretch: hand.{side} too close to headphone ({min_cup_gap[side] * 1000:.1f} mm)')
    print(f'  Arch {min(pitch):.1f}° | twist {max(twist):.1f}° | tips {max_tip_y["L"]:.3f}/{max_tip_y["R"]:.3f} m | '
          f'cup gap {min_cup_gap["L"] * 1000:.1f}/{min_cup_gap["R"] * 1000:.1f} mm | slide {slide * 1000:.2f} mm')


def check_jump_land(asset, clip, frame_count):
    poses = [asset.pose(clip, min(clip.duration, i / (4 * FPS))) for i in range(4 * frame_count + 1)]
    soles = asset.sole_heights(poses)
    hips = [position(pose['pelvis'])[1] for pose in poses]
    contact = [right for _, right in soles]
    require(min(y for feet in soles for y in feet) >= -.008, f'{clip.name}: shoe sinks below the floor')
    require(abs(contact[0]) <= .012 and abs(contact[-1]) <= .012,
            f'{clip.name}: the right shoe misses contact at a boundary')

    run = asset.clips.get('Run')
    run_contact = asset.pose(run, 11 / FPS) if run else None
    if clip.name == 'Jump':
        rise = max(hips) - hips[0]
        require(rise <= .04 and max(hips) - min(hips) <= .07, 'Jump: the pose adds flight height')
        require(soles[len(soles) // 2][0] >= .22, 'Jump: the left knee does not tuck at the apex')
        boundaries = [('Run to Jump', run_contact, poses[0])]
        print(f'  Pelvis rise {1000 * rise:.1f} mm | left tuck {1000 * max(left for left, _ in soles):.1f} mm')
    else:
        compression = hips[0] - min(hips)
        require(compression >= .045, 'Land: missing hip compression on impact')
        require(max(contact) <= .012, 'Land: the right shoe loses contact during recovery')
        jump = asset.clips.get('Jump')
        jump_contact = asset.pose(jump, jump.duration) if jump else None
        boundaries = [('Jump to Land', jump_contact, poses[0]), ('Land to Run', poses[-1], run_contact)]
        print(f'  Pelvis compression {1000 * compression:.1f} mm | right sole {1000 * min(contact):.1f}'
              f' to {1000 * max(contact):.1f} mm at 120 Hz')

    for label, before, after in boundaries:
        if before is not None and after is not None:
            check_handoff(label, before, after)


def check_handoff(label, before, after):
    for joint in PARENTS:
        require(math.dist(position(before[joint]), position(after[joint])) <= .001
                and rotation_delta(before[joint], after[joint]) <= .1, f'{label}: {joint} pose changes')


def check_slide(asset, clip, frame_count):
    sample_rate = 4 * FPS
    times = sorted({min(clip.duration, i / sample_rate) for i in range(4 * frame_count + 1)} | clip.key_times)
    poses = [asset.pose(clip, time) for time in times]
    bounds = asset.vertical_extents(poses)
    low_mesh_height = max(top for time, (_, top) in zip(times, bounds) if time <= .60)
    require(low_mesh_height <= 1.20, f'Slide: the low silhouette reaches {low_mesh_height:.3f} m')
    require(max(top for _, top in bounds) <= 1.85, 'Slide: recovery exceeds the upright collider')
    require(min(bottom for bottom, _ in bounds) >= -.008, 'Slide: the mesh sinks below the road')

    right_sole = [right for _, right in asset.sole_heights(poses)]
    require(max(map(abs, right_sole)) <= .012, 'Slide: the lead heel loses road contact')
    lead = [position(pose['foot.R'])[2] - position(pose['pelvis'])[2]
            for time, pose in zip(times, poses) if time <= .40]
    require(min(lead) >= .38, 'Slide: the lead leg does not extend forward')
    run = asset.clips['Run']
    check_handoff('Slide to Run', poses[-1], asset.pose(run, 11 / FPS))
    print(f'  Low silhouette {low_mesh_height:.3f} m through 0.60 s | '
          f'right sole {1000 * min(right_sole):.1f} to {1000 * max(right_sole):.1f} mm at 120 Hz')


def check_knockdown(asset, clip, frame_count):
    airborne = clip.name == 'AirCrash'
    source = asset.clips['Jump' if airborne else 'Run']
    source_frame = 7 if airborne else 11
    times = [min(clip.duration, i / (4 * FPS)) for i in range(4 * frame_count + 1)]
    poses = [asset.pose(clip, time) for time in times]
    check_handoff(f'{source.name} to {clip.name}', asset.pose(source, source_frame / FPS), poses[0])
    floor = min(bottom for bottom, _ in asset.vertical_extents(poses))
    require(floor >= -.008, f'{clip.name}: a mesh point sinks {1000 * -floor:.1f} mm below the road')

    contact = poses[8 * 4:8 * 4 + 1] if airborne else poses[:5 * 4 + 1]
    require(max(abs(right) for _, right in asset.sole_heights(contact)) <= .012,
            f'{clip.name}: the near shoe misses the road at contact')
    end = poses[-1]
    pelvis = position(end['pelvis'])
    chest = position(end['chest'])
    chest_skin = multiply(end['chest'], asset.inverse_binds['chest'])
    chest_height = min(transform_point(chest_skin, point)[1] for point in asset.bone_vertices(['chest'], .85)['chest'])
    require(pelvis[1] <= .28 and abs(chest[1] - pelvis[1]) <= .08 and pelvis[2] - chest[2] >= .18
            and chest_height <= .025, f'{clip.name}: the runner does not fall back onto the road')
    for pose in poses[-25:]:
        check_handoff(f'{clip.name} final hold', pose, end)
    print(f'  Down on the shoulder | {1000 * chest_height:.1f} mm chest clearance | held for 0.20 s')


def check_hurdle_trip(asset, clip, frame_count):
    airborne = clip.name == 'HurdleAirHit'
    mirrored = clip.name == 'HurdleHitLeft'
    source = asset.clips['Jump' if airborne else 'Run']
    source_frame = 7 if airborne else (2 if mirrored else 11)
    times = [min(clip.duration, frame / (4 * FPS)) for frame in range(4 * frame_count + 1)]
    poses = [asset.pose(clip, time) for time in times]
    check_handoff(f'{source.name} to {clip.name}', asset.pose(source, source_frame / FPS), poses[0])

    foot = 'foot.L' if mirrored else 'foot.R'
    bracing = poses[8 * 4:16 * 4 + 1] if airborne else poses[:13 * 4 + 1]
    plant = position(bracing[0][foot])
    travel = max(math.dist(plant, position(pose[foot])) for pose in bracing)
    soles = asset.sole_heights(bracing)
    require(travel <= .004 and max(abs(pair[0 if mirrored else 1]) for pair in soles) <= .010,
            f'{clip.name}: the support foot slides or lifts off the road')

    lowest = min(bottom for bottom, _ in asset.vertical_extents(poses))
    require(lowest >= -.006, f'{clip.name}: the mesh sinks {1000 * -lowest:.1f} mm below the road')
    end = poses[-1]
    pelvis = position(end['pelvis'])
    chest = position(end['chest'])
    chest_skin = multiply(end['chest'], asset.inverse_binds['chest'])
    chest_height = min(transform_point(chest_skin, point)[1] for point in asset.bone_vertices(['chest'], .85)['chest'])
    toes = asset.sole_heights([end])[0]
    ankles = [position(end[f'foot.{side}'])[2] for side in 'LR']
    require(pelvis[1] <= .17 and abs(chest[1] - pelvis[1]) <= .05 and chest_height <= .020,
            f'{clip.name}: the torso does not settle flat on the road')
    require(min(pelvis[2] - ankle for ankle in ankles) >= .40 and max(map(abs, toes)) <= .015,
            f'{clip.name}: the legs do not straighten and settle behind the hips')
    for pose in poses[-25:]:
        check_handoff(f'{clip.name} final hold', pose, end)
    print(f'  Planted foot travels {1000 * travel:.1f} mm before release | '
          f'chest {1000 * chest_height:.1f} mm above road | held flat for 0.20 s')


def check(path, expected=EXPECTED_CLIPS, *, static=STATIC):
    check_rig(path, static, allow_animations=True)
    asset = RunnerAsset(path)
    require(set(expected) <= asset.clips.keys(), f'Missing clips {sorted(set(expected) - asset.clips.keys())}')
    idle_start = asset.pose(asset.clips['Idle'], 0.) if 'Idle' in asset.clips else None
    duration_limits = {
        'HeadphoneAdjust': (2.00, 3.50),
        'LookAround': (2.50, 4.50),
        'Stretch': (2.80, 4.50),
        'Backflip': (1.20, 2.00),
        'Victory': (1.60, 2.60),
        'Jump': (.60, .60),
        'Land': (.20, .20),
        'Slide': (.80, .80),
        'Hit': (32 / FPS, 32 / FPS),
        'AirCrash': (35 / FPS, 35 / FPS),
        'HurdleHit': (40 / FPS, 40 / FPS),
        'HurdleHitLeft': (40 / FPS, 40 / FPS),
        'HurdleAirHit': (43 / FPS, 43 / FPS),
    }
    for clip in asset.clips.values():
        frame_count = round(clip.duration * FPS)
        if clip.name == 'Idle':
            require(abs(clip.duration - 4) < 1e-5, f'Idle: expected 4.00 s, found {clip.duration:.5f} s')
        elif clip.name == 'Run':
            require(18 <= frame_count <= 24 and frame_count % 2 == 0 and abs(clip.duration - frame_count/FPS) < 1e-5,
                    f'Run: expected an even number of frames over 0.60–0.80 s, found {clip.duration:.5f} s')
        elif clip.name in duration_limits:
            lo, hi = duration_limits[clip.name]
            require(lo - 1e-5 <= clip.duration <= hi + 1e-5 and abs(clip.duration - frame_count / FPS) < 1e-5,
                    f'{clip.name}: expected {lo:.2f}–{hi:.2f} s on 30 fps frame boundary, found {clip.duration:.5f} s')
        samples = [asset.pose(clip, min(i / (2 * FPS), clip.duration)) for i in range(2 * frame_count + 1)]
        root = asset.rest['root']
        for pose in samples + [asset.pose(clip, time) for time in clip.key_times]:
            require(math.dist(position(root), position(pose['root'])) <= .0001
                    and rotation_delta(root, pose['root']) <= .05, f'{clip.name}: root moves')
        start, end = (position(asset.pose(clip, time)['pelvis']) for time in (0, clip.duration))
        if clip.name in HURDLE_CLIPS:
            pelvis_travel_limit = .46
        elif clip.name in ('Hit', 'AirCrash'):
            pelvis_travel_limit = .37
        else:
            pelvis_travel_limit = .0001
        require(math.hypot(start[0] - end[0], start[2] - end[2]) <= pelvis_travel_limit,
                f'{clip.name}: horizontal drift')
        print(f'PASS | {clip.name} | {clip.duration:.3f} s | {frame_count} intervals at {FPS} fps | fixed root')
        if clip.name in LOOP_CLIPS:
            check_loop(clip, samples[::2])
            check_motion(asset, clip, samples[::2], samples)
        elif clip.name == 'HeadphoneAdjust' and idle_start is not None:
            check_headphone_adjust(asset, clip, samples[::2], samples, idle_start)
        elif clip.name == 'LookAround' and idle_start is not None:
            check_look_around(asset, clip, samples[::2], samples, idle_start)
        elif clip.name == 'Stretch' and idle_start is not None:
            check_stretch(asset, clip, samples[::2], samples, idle_start)
        elif clip.name == 'Backflip' and idle_start is not None:
            check_idle_boundaries(asset, clip, samples[::2], idle_start)
            check_backflip(asset, clip, samples[::2], samples)
        elif clip.name == 'Victory' and idle_start is not None:
            check_idle_boundaries(asset, clip, samples[::2], idle_start)
            check_victory(asset, clip, samples)
        elif clip.name in ('Jump', 'Land'):
            check_jump_land(asset, clip, frame_count)
        elif clip.name == 'Slide':
            check_slide(asset, clip, frame_count)
        elif clip.name in ('Hit', 'AirCrash'):
            check_knockdown(asset, clip, frame_count)
        elif clip.name in HURDLE_CLIPS:
            check_hurdle_trip(asset, clip, frame_count)
    return asset


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('asset', nargs='?', type=Path, default=RIGGED)
    parser.add_argument('--expect', nargs='+', default=EXPECTED_CLIPS, help='Required names for a partial export')
    parser.add_argument('--previous', type=Path, help='Also compare clips from a previous export')
    arguments = parser.parse_args()
    try:
        candidate = check(arguments.asset, arguments.expect)
        if arguments.previous:
            compare_preserved(RunnerAsset(arguments.previous), candidate)
            print(f'PASS | Preserved clips from {arguments.previous.name}')
    except (OSError, ValueError, IndexError, KeyError, struct.error) as problem:
        raise SystemExit(f'Runner animation check failed | {problem}')
