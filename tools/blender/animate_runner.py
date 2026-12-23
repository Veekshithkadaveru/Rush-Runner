"""Author runner Actions and validate the complete GLB before publishing it.

    blender --background --python-exit-code 1 --python tools/blender/animate_runner.py -- Idle
    blender --background --python-exit-code 1 --python tools/blender/animate_runner.py -- Run
    blender --background --python-exit-code 1 --python tools/blender/animate_runner.py -- Jump Land
"""

import argparse
from contextlib import contextmanager
from fcntl import LOCK_EX, flock
from math import atan2, degrees, hypot
from pathlib import Path
import shutil
import sys
import tempfile

import bpy
from mathutils.kdtree import KDTree

HERE = Path(__file__).resolve().parent
sys.dont_write_bytecode = True
sys.path[:0] = [str(HERE), str(HERE.parent)]
from check_runner_animations import FPS, RunnerAsset, check, compare_preserved
from rig_runner import BASE, MODEL, RIGGED, apply_pose, posed_positions, require
from runner_motion import CLIPS, LOOP_CLIPS, REVIEW_BEATS, RunnerPose


def sole_offsets(runner, pose):
    groups = {runner.vertex_groups[f'foot.{side}'].index: side for side in 'LR'}
    soles = {side: [] for side in 'LR'}
    for vertex in runner.data.vertices:
        if vertex.co.z > .060:
            continue
        for influence in vertex.groups:
            side = groups.get(influence.group)
            if side and influence.weight >= .999:
                soles[side].append(vertex.co - pose.rest[f'foot.{side}'].translation)
    require(all(soles.values()), 'Expected two rigid shoe soles')
    return soles


def add_curve(channelbag, bone, path, axis, values, cyclic=True):
    curve = channelbag.fcurves.new(bone.path_from_id(path), index=axis, group_name=bone.name)
    curve.keyframe_points.add(len(values))
    end = len(values) - 1
    for frame, key in enumerate(curve.keyframe_points):
        value = values[frame]
        if cyclic:
            tangent = (values[(frame + 1) % end] - values[(frame - 1) % end]) / 2
        elif frame == 0 or frame == end:
            tangent = 0.0
        else:
            tangent = (values[frame + 1] - values[frame - 1]) / 2
        key.co = frame, value
        key.interpolation = 'BEZIER'
        key.handle_left_type = key.handle_right_type = 'FREE'
        key.handle_left = frame - 1/3, value - tangent/3
        key.handle_right = frame + 1/3, value + tangent/3
    curve.update()
    if cyclic:
        curve.modifiers.new('CYCLES')


def author(rig, runner, name):
    end, animate = CLIPS[name]
    cyclic = name in LOOP_CLIPS
    poses = []
    soles = sole_offsets(runner, RunnerPose(rig))
    count = end if cyclic else end + 1
    for frame in range(count):
        pose = RunnerPose(rig)
        try:
            animate(pose, frame, soles)
        except ValueError as error:
            raise ValueError(f'{name} frame {frame}: {error}') from error
        if poses:
            for joint, quaternion in pose.rotations.items():
                quaternion.make_compatible(poses[-1].rotations[joint])
        poses.append(pose)
    if cyclic:
        poses.append(poses[0])

    data = rig.animation_data_create()
    require(not data.use_tweak_mode, 'Exit NLA tweak mode before authoring a clip')
    track = data.nla_tracks.get(name)
    old_action = bpy.data.actions.get(name)
    had_active_action = old_action is not None and data.action == old_action
    if track is None:
        require(old_action is None, f'{name}: action exists outside its NLA track')
        track = data.nla_tracks.new()
        track.name = name
        track.mute = name != 'Idle'
    else:
        require(old_action and len(track.strips) == 1 and track.strips[0].action == old_action,
                f'{name}: expected the original action in a single NLA strip')
        if had_active_action:
            data.action = None
        track.strips.remove(track.strips[0])
        require(old_action.users == int(old_action.use_fake_user), f'{name}: action is also used outside its track')
        bpy.data.actions.remove(old_action)

    action = bpy.data.actions.new(name)
    slot = action.slots.new(rig.id_type, rig.name)
    layer = action.layers.new(name)
    channelbag = layer.strips.new(type='KEYFRAME').channelbag(slot, ensure=True)
    for bone in rig.pose.bones:
        require(bone.rotation_mode == 'QUATERNION', f'{bone.name} needs quaternion rotation')
        rotations = [pose.rotations[bone.name] for pose in poses]
        for axis, values in enumerate(zip(*rotations)):
            add_curve(channelbag, bone, 'rotation_quaternion', axis, values, cyclic=cyclic)
    for axis, values in enumerate(zip(*(pose.pelvis_location for pose in poses))):
        add_curve(channelbag, rig.pose.bones['pelvis'], 'location', axis, values, cyclic=cyclic)
    action.use_frame_range = True
    action.frame_start, action.frame_end = 0, end
    action.use_cyclic = cyclic
    strip = track.strips.new(name, 0, action)
    strip.action_slot = slot
    strip.blend_type = 'REPLACE'
    strip.extrapolation = 'NOTHING'
    if had_active_action:
        data.action, data.action_slot = action, slot
    return end


@contextmanager
def play_track(rig, name):
    """Evaluate one NLA track, then restore the author's preview settings."""
    data = rig.animation_data
    require(data is not None and name in data.nla_tracks, f'Missing Blender NLA track {name}')
    track = data.nla_tracks[name]
    solo = next((item for item in data.nla_tracks if item.is_solo), None)
    action, slot, use_nla, muted = data.action, data.action_slot, data.use_nla, track.mute
    scene = bpy.context.scene
    frame, subframe = scene.frame_current, scene.frame_subframe
    try:
        data.action = None
        data.use_nla, track.mute, track.is_solo = True, False, True
        apply_pose(rig, {})
        yield track
    finally:
        track.is_solo, track.mute = False, muted
        if solo is not None:
            solo.is_solo = True
        data.use_nla, data.action = use_nla, action
        if action is not None:
            data.action_slot = slot
        scene.frame_set(frame, subframe=subframe)


def sample(rig, name, duration, runner=None, mesh_frames=()):
    scene = bpy.context.scene
    rest_inverse = {bone.name: bone.matrix_local.inverted() for bone in rig.data.bones}
    stride = round(duration * FPS)
    joint_frames, meshes = [], {}
    with play_track(rig, name) as track:
        require(abs(track.strips[-1].frame_end - track.strips[0].frame_start - duration * FPS) <= .06,
                f'{name}: duration in Blender differs from {duration:.3f} s')
        start = round(track.strips[0].frame_start)
        for frame in range(stride + 1):
            scene.frame_set(start + frame)
            joint_frames.append({bone.name: (rig.matrix_world @ bone.head,
                                 (rig.matrix_world @ bone.matrix @ rest_inverse[bone.name]).to_quaternion())
                                 for bone in rig.pose.bones})
            if frame in mesh_frames:
                meshes[frame] = posed_positions(runner)
    return joint_frames, meshes


def compare_joints(expected, observed, name):
    require(len(expected) == len(observed), f'{name}: sample count changed')
    distance, angle = 0., 0.
    for a, b in zip(expected, observed):
        require(a.keys() == b.keys(), f'{name}: joint names changed')
        for joint, (position, rotation) in a.items():
            other_position, other_rotation = b[joint]
            distance = max(distance, (position - other_position).length)
            difference = rotation.inverted() @ other_rotation
            angle = max(angle, degrees(2 * atan2(hypot(*difference[1:]), abs(difference.w))))
    require(distance <= .001 and angle <= .1,
            f'{name}: joint error {distance * 1000:.3f} mm / {angle:.3f}°')
    print(f'{name}: joint error {distance * 1000:.3f} mm / {angle:.3f}°')


def compare_meshes(rest, expected, runner, observed):
    tree = KDTree(len(rest))
    for i, co in enumerate(rest):
        tree.insert(co, i)
    tree.balance()
    candidates = [[i for _, i, _ in tree.find_range(runner.matrix_world @ vertex.co, .0001)]
                  for vertex in runner.data.vertices]
    require(all(candidates), 'An imported vertex has no matching rest point in the Blender rig')
    error = max(min((co - expected[frame][i]).length for i in near)
                for frame, positions in observed.items() for co, near in zip(positions, candidates))
    require(error <= .001, f'GLB vs Blender skin error {error * 1000:.3f} mm')
    print(f'GLB vs Blender skin error {error * 1000:.3f} mm across {len(expected)} frames')


def import_glb(path):
    bpy.ops.wm.read_factory_settings(use_empty=True)
    scene = bpy.context.scene
    scene.render.fps, scene.render.fps_base, scene.frame_start = FPS, 1, 0
    bpy.ops.import_scene.gltf(filepath=str(path), disable_bone_shape=True)
    rigs = [ob for ob in scene.objects if ob.type == 'ARMATURE']
    meshes = [ob for ob in scene.objects if ob.type == 'MESH']
    require(len(rigs) == 1 and len(meshes) == 1, 'Expected one runner mesh and armature after GLB reimport')
    rig, runner = rigs[0], meshes[0]
    require(any(mod.type == 'ARMATURE' and mod.object == rig for mod in runner.modifiers), 'Reimport lost skinning')
    return rig, runner


def export(rig, runner, path):
    for obj in bpy.context.view_layer.objects:
        obj.select_set(obj in (rig, runner))
    bpy.context.view_layer.objects.active = rig
    bpy.ops.export_scene.gltf(
        filepath=str(path), export_format='GLB', use_selection=True,
        export_yup=True, export_materials='EXPORT', export_normals=True, export_vertex_color='MATERIAL',
        export_skins=True, export_influence_nb=4, export_all_influences=False,
        export_def_bones=False, export_rest_position_armature=True,
        export_animations=True, export_animation_mode='NLA_TRACKS', export_force_sampling=True,
        export_frame_step=1, export_frame_range=False, export_anim_slide_to_zero=True,
        export_optimize_animation_keep_anim_armature=True, export_morph=False,
    )


def asset_version(path):
    stat = path.stat()
    return stat.st_ino, stat.st_size, stat.st_mtime_ns


def publish(blend, glb, original_blend, source_stats):
    with (BASE / 'build/runner-animation.lock').open('a') as lock:
        flock(lock, LOCK_EX)
        require(tuple(map(asset_version, (RIGGED, MODEL))) == source_stats,
                'The source assets changed during export. Run again.')
        blend.replace(RIGGED)
        try:
            glb.replace(MODEL)
        except OSError:
            original_blend.replace(RIGGED)
            raise


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('clips', nargs='+', choices=CLIPS)
    parser.add_argument('--renders', type=Path, help='Render Workbench contact sheets to this directory')
    args = parser.parse_args(sys.argv[sys.argv.index('--') + 1:] if '--' in sys.argv else [])
    require(bpy.app.background, 'Run in a new Blender process with --background')
    require(len(set(args.clips)) == len(args.clips), 'List each clip once')

    stats = tuple(map(asset_version, (RIGGED, MODEL)))
    old_asset = RunnerAsset(MODEL)
    prior = {name: clip for name, clip in old_asset.clips.items() if name not in args.clips}
    prior_joints = {}
    if prior:
        imported_rig, _ = import_glb(MODEL)
        for name, clip in prior.items():
            prior_joints[name], _ = sample(imported_rig, name, clip.duration)

    bpy.ops.wm.open_mainfile(filepath=str(RIGGED), load_ui=False)
    bpy.context.preferences.filepaths.save_version = 0
    scene = bpy.context.scene
    scene.render.fps, scene.render.fps_base = FPS, 1
    rig, runner = bpy.data.objects['RunnerRig'], bpy.data.objects['Runner']
    tracks = rig.animation_data.nla_tracks if rig.animation_data else ()
    if any(name != 'Idle' for name in args.clips):
        require('Idle' in old_asset.clips and 'Idle' in tracks, 'Author and verify Idle before the other clips')
    if not tracks:
        scene.frame_start, scene.frame_end = 0, CLIPS[args.clips[0]][0]
    for name in args.clips:
        author(rig, runner, name)
    scene.frame_set(scene.frame_start)
    expected_names = {track.name for track in rig.animation_data.nla_tracks if track.strips}
    require(prior.keys() <= expected_names, 'The Blender source is missing a previously exported clip')
    authored = {name: sample(rig, name, CLIPS[name][0] / FPS, runner, REVIEW_BEATS[name]) for name in args.clips}
    rest = [runner.matrix_world @ vertex.co for vertex in runner.data.vertices]

    # Keep staged files on the project volume and outside Gradle's asset inputs.
    staging = BASE / 'build'
    staging.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='runner-animation-', dir=staging) as temporary:
        folder = Path(temporary)
        blend = folder / RIGGED.name
        previous_blend = folder / 'previous.blend'
        shutil.copy2(RIGGED, previous_blend)
        bpy.ops.wm.save_as_mainfile(filepath=str(blend), copy=True, relative_remap=False)
        glb = folder / MODEL.name
        export(rig, runner, glb)
        candidate = check(glb, expected_names)
        require(candidate.clips.keys() == expected_names, 'The GLB clip names differ from the NLA track names')
        compare_preserved(old_asset, candidate, replacing=args.clips)
        if args.renders:
            from review_runner_motion import render_review
            for name in args.clips:
                with play_track(rig, name):
                    render_review(scene, name, REVIEW_BEATS[name], args.renders)

        imported_rig, imported_runner = import_glb(glb)
        for name, (expected, mesh_samples) in authored.items():
            observed, imported_meshes = sample(imported_rig, name, candidate.clips[name].duration,
                                               imported_runner, REVIEW_BEATS[name])
            compare_joints(expected, observed, name)
            compare_meshes(rest, mesh_samples, imported_runner, imported_meshes)
        for name in prior:
            after, _ = sample(imported_rig, name, candidate.clips[name].duration)
            compare_joints(prior_joints[name], after, f'Preserved {name}')
        publish(blend, glb, previous_blend, stats)

    print(f'Wrote {RIGGED.name} and {MODEL.name} with {", ".join(sorted(expected_names))}')


if __name__ == '__main__':
    main()
