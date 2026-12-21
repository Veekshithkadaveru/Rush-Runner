"""Check Victory's ground contact, ballistic hop, and right-arm fist pump."""

import math

from check_runner_rig import multiply, require


def check_victory(asset, clip, dense):
    extents = asset.vertical_extents(dense)
    floor = min(low for low, _ in extents)
    top = max(high for _, high in extents)
    require(floor >= -.015, f'Victory: mesh crosses the floor by {-floor * 1000:.1f} mm')

    feet = asset.sole_heights(dense)
    require(all(abs(y) <= .008 for y in feet[0] + feet[-1]), 'Victory: feet float at the clip boundaries')
    air = [i for i, pair in enumerate(feet) if min(pair) > .008]
    require(air and air == list(range(air[0], air[-1] + 1)), 'Victory: expected one continuous airborne phase')
    sample_step = clip.duration / (len(dense) - 1)
    airtime = len(air) * sample_step
    require(.35 <= airtime <= .50, f'Victory: airtime {airtime:.3f} s outside 0.35–0.50 s')

    hips = [pose['pelvis'][1][3] for pose in dense]
    apex = max(air, key=hips.__getitem__)
    rise = hips[apex] - asset.rest['pelvis'][1][3]
    require(.20 <= rise <= .35 and min(feet[apex]) > .05,
            f'Victory: apex rise {rise:.3f} m, sole clearance {min(feet[apex]):.3f} m')
    crouch = hips[0] - min(hips[:air[0]])
    absorption = hips[air[-1] + 1] - min(hips[air[-1] + 1:])
    require(.10 <= crouch <= .16 and absorption >= .07,
            f'Victory: anticipation drop {crouch:.3f} m, landing compression {absorption:.3f} m')

    peak = max(air, key=lambda i: dense[i]['hand.R'][1][3])
    pump = dense[peak]
    wrist = pump['hand.R'][1][3]
    require(wrist >= 1.65 and wrist > pump['head'][1][3],
            f'Victory: right wrist reaches only {wrist:.3f} m during the jump')
    shoulder, elbow, hand = (tuple(row[3] for row in pump[joint][:3])
                             for joint in ('upper_arm.R', 'forearm.R', 'hand.R'))
    upper = tuple(b - a for a, b in zip(shoulder, elbow))
    lower = tuple(b - a for a, b in zip(elbow, hand))
    cosine = sum(a * b for a, b in zip(upper, lower)) / (math.hypot(*upper) * math.hypot(*lower))
    bend = math.degrees(math.acos(max(-1., min(1., cosine))))
    require(bend >= 25, f'Victory: right elbow only bends {bend:.1f}° at the fist-pump peak')

    twist, pitch = [], []
    for pose in dense:
        pelvis = multiply(pose['pelvis'], asset.inverse_binds['pelvis'])
        chest = multiply(pose['chest'], asset.inverse_binds['chest'])
        unturn = [[pelvis[j][i] if i < 3 and j < 3 else float(i == j) for j in range(4)] for i in range(4)]
        torso = multiply(unturn, chest)
        twist.append(abs(math.degrees(math.atan2(torso[0][2], torso[2][2]))))
        pitch.append(math.degrees(math.atan2(torso[2][1], torso[1][1])))
    require(max(twist) <= 25 and -14 <= min(pitch) <= -6,
            f'Victory: chest lift {-min(pitch):.1f}°, max twist {max(twist):.1f}°')
    print(f'  Pelvis rise {rise:.3f} m | airtime {airtime:.3f} s | right wrist {wrist:.3f} m | '
          f'elbow bend {bend:.1f}° | chest lift {-min(pitch):.1f}° | twist {max(twist):.1f}° | '
          f'mesh Y {floor:+.4f}–{top:.3f} m')
