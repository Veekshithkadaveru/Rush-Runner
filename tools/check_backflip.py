"""Validate the baked Backflip with GLB coordinates (+Y up, +Z forward)."""

from math import acos, atan2, degrees, remainder

from check_runner_rig import multiply, require


def _pitch(transform):
    return degrees(atan2(transform[2][1], transform[1][1]))


def check_backflip(asset, clip, frames, dense):
    sample_rate = (len(dense) - 1) / clip.duration
    soles = asset.sole_heights(dense)
    in_flight = [i for i, pair in enumerate(soles) if min(pair) > .015]
    require(in_flight and in_flight == list(range(in_flight[0], in_flight[-1] + 1)),
            'Backflip: expected one continuous window with both feet off the floor')
    takeoff, landing = in_flight[0] - 1, in_flight[-1] + 1
    require(takeoff > 0 and landing < len(dense) - 1, 'Backflip: missing grounded preparation or landing')
    airtime = (landing - takeoff) / sample_rate
    require(.50 <= airtime <= .75, f'Backflip: airtime {airtime:.3f} s is outside 0.50–0.75 s')
    grounded = soles[:takeoff + 1] + soles[landing:]
    require(max(abs(y) for pair in grounded for y in pair) <= .015,
            'Backflip: shoes do not maintain ground contact during preparation or recovery')

    pelvis_index = asset.joints['pelvis']
    keys = clip.channels.get((pelvis_index, 'rotation'))
    require(keys is not None, 'Backflip: the pelvis has no rotation keys')
    _, rotations, interpolation = keys
    max_key_turn = max(degrees(2 * acos(min(1, abs(sum(x * y for x, y in zip(a, b))))))
                       for a, b in zip(rotations, rotations[1:]))
    require(interpolation == 'LINEAR' and max_key_turn <= 90,
            f'Backflip: quaternion interpolation or key spacing ({max_key_turn:.1f}°) can reverse the flip')
    airborne = dense[takeoff:landing + 1]
    pelvis_bind = asset.inverse_binds['pelvis']
    pitches = [_pitch(multiply(pose['pelvis'], pelvis_bind)) for pose in airborne]
    steps = [remainder(a - b, 360) for a, b in zip(pitches, pitches[1:])]
    turn = sum(steps)
    require(min(steps) >= -.01 and 357 <= turn <= 363,
            f'Backflip: backward turn is {turn:.2f}° with a smallest step of {min(steps):.2f}°')

    pelvis = [pose['pelvis'][1][3] for pose in airborne]
    apex = max(pelvis) - asset.rest['pelvis'][1][3]
    require(.50 <= apex <= .75, f'Backflip: pelvis rises {apex:.3f} m above rest')
    # For a ballistic arc, the height in excess of the line connecting both
    # contacts follows a parabola. Check the curve through the full flight.
    middle = (len(pelvis) - 1) // 2
    count = len(pelvis) - 1
    fraction = middle / count
    bow = (pelvis[middle] - ((1 - fraction) * pelvis[0] + fraction * pelvis[-1])) / (
        4 * fraction * (1 - fraction))
    arc_error = 0.
    for i, height in enumerate(pelvis):
        t = i / count
        expected = (1 - t) * pelvis[0] + t * pelvis[-1] + 4 * bow * t * (1 - t)
        arc_error = max(arc_error, abs(expected - height))
    require(bow > 0 and arc_error <= .025, f'Backflip: flight strays {arc_error * 1000:.1f} mm from a parabola')

    stand_y = frames[0]['pelvis'][1][3]
    crouch = stand_y - min(pose['pelvis'][1][3] for pose in dense[:takeoff + 1])
    cushion = stand_y - min(pose['pelvis'][1][3] for pose in dense[landing:])
    require(.18 <= crouch <= .28 and .15 <= cushion <= .24,
            f'Backflip: crouch {crouch:.3f} m or landing compression {cushion:.3f} m is out of range')
    # A toe-first landing has the foot tilted down at contact and flat by the
    # subsequent absorption. The skin transform removes the foot bind angle.
    for side in 'LR':
        name = f'foot.{side}'
        bind = asset.inverse_binds[name]
        touch_pitch, final_pitch = (_pitch(multiply(pose[name], bind)) for pose in (dense[landing], dense[-1]))
        require(10 <= touch_pitch <= 40 and abs(final_pitch) <= 1,
                f'Backflip: {side} shoe does not land toes-first and settle flat')

    half_samples = [asset.pose(clip, (i + .5) / sample_rate) for i in range(len(dense) - 1)]
    bounds = asset.vertical_extents(dense + half_samples)
    floor, ceiling = min(low for low, _ in bounds), max(high for _, high in bounds)
    require(floor >= -.015, f'Backflip: lowest vertex is {floor * 1000:.2f} mm relative to the floor')
    print(f'  Flip {turn:.2f}° | quaternion key turn ≤ {max_key_turn:.2f}° | flight {airtime:.3f} s | '
          f'apex +{apex:.3f} m | arc error {arc_error * 1000:.1f} mm | '
          f'mesh Y {floor * 1000:.2f} mm to {ceiling:.3f} m')
