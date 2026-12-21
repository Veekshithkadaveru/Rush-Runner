"""Workbench contact sheets and the A2 seam audit for the new clip."""

from math import ceil, cos, radians, sin
from tempfile import TemporaryDirectory
from pathlib import Path

import bpy
from mathutils import Vector
import numpy as np

from rig_runner import (EXPOSED_LIMIT, SOURCE, classify, configure_review_render, posed_positions,
                        prepare_deformation_mesh, read_source, require, seam_report)


def audit(rig, runner, frames):
    # The A1 mesh retains the selection groups needed by the A2 seam audit.
    # Reconstruct its bend loops in memory to recover the same islands by index.
    with bpy.data.libraries.load(str(SOURCE)) as (_, library):
        library.objects = ['Runner']
    reference, = library.objects
    prepare_deformation_mesh(reference, read_source(reference))
    rules, parts, _ = classify(reference, read_source(reference))
    rest = [vertex.co.copy() for vertex in reference.data.vertices]
    require(len(rest) == len(runner.data.vertices) and all((a - b.co).length < 1e-6
            for a, b in zip(rest, runner.data.vertices)), 'Review mesh does not match the A2 vertex order')
    polygons = [tuple(p.vertices) for p in reference.data.polygons]
    caps = [polygon for polygon in polygons if len(polygon) > 4]
    by_island = {}
    for islands in parts.values():
        for island in islands:
            members = set(island)
            by_island[id(island)] = [p for p in polygons if p[0] in members]

    equipment = {bone: [i for i, rule in enumerate(rules) if rule == ('rigid', bone)] for bone in ('head', 'chest')}
    scene = bpy.context.scene
    lift, rigid_drift = {}, 0.
    for frame in frames:
        scene.frame_set(frame)
        posed = posed_positions(runner)
        for name, error in seam_report(rest, posed, by_island, parts, caps).items():
            lift[name] = max(lift.get(name, (0., frame)), (error, frame))
        for bone, indices in equipment.items():
            joint = rig.pose.bones[bone]
            transform = rig.matrix_world @ joint.matrix @ joint.bone.matrix_local.inverted()
            rigid_drift = max(rigid_drift, max((posed[i] - transform @ rest[i]).length for i in indices))
    require(rigid_drift <= .001, f'Equipment deformation {rigid_drift * 1000:.2f} mm')
    print(f'Head and pack rigid drift {rigid_drift * 1000:.3f} mm')
    for name, (error, frame) in lift.items():
        print(f'  {name}: {error * 1000:.2f} mm (frame {frame})')
    require(all(error <= EXPOSED_LIMIT for error, _ in lift.values()), 'A seam or attachment exceeded the A2 limit')


def render_review(scene, clip, frames, directory):
    directory = directory.resolve()
    directory.mkdir(parents=True, exist_ok=True)
    rig, runner = bpy.data.objects['RunnerRig'], bpy.data.objects['Runner']
    audit_frames = frames if clip in ('Idle', 'Run') else range(0, max(frames) + 1)
    audit(rig, runner, audit_frames)
    configure_review_render(scene)
    scene.render.resolution_percentage = 100
    follow_hips = set()
    close_up_frames = {}
    views = [
        ('front', 0, 0, (0, 0, .880), 1.96), ('right', -90, 0, (0, 0, .880), 1.96),
        ('rear', 180, 12, (0, 0, .880), 1.96), ('three-quarter', 40, 6, (0, 0, .880), 1.96),
    ]
    if clip == 'Idle':
        views.extend([('left', 90, 0, (0, 0, .880), 1.96), ('feet', -67, 4, (0, 0, .16), .40),
                      ('head-and-pack', 135, 9, (0, 0, 1.27), 1.04)])
    elif clip == 'Run':
        views.extend([('knees', -90, 0, (0, 0, .35), .91), ('elbows', 65, 0, (0, 0, .91), .83),
                      ('pack', 140, 10, (0, 0, 1.00), .84)])
    elif clip == 'HeadphoneAdjust':
        views.extend([
            ('right-three-quarter', -40, 6, (0, 0, .880), 1.96),
            ('right-earcup-hand-front', -45, 6, (-.22, -.02, 1.32), .62),
            ('right-earcup-hand-side', -90, 2, (-.22, -.02, 1.32), .62),
            ('right-earcup-hand-rear', -140, 10, (-.22, -.02, 1.32), .62),
            ('right-elbow', -68, 4, (-.30, -.03, 1.05), .78),
        ])
    elif clip == 'LookAround':
        views.extend([
            ('left', 90, 0, (0, 0, .880), 1.96),
            ('neck-hood-front', 0, 4, (0, 0, 1.27), .72),
            ('neck-hood-left', 60, 4, (0, 0, 1.27), .72),
            ('neck-hood-right', -60, 4, (0, 0, 1.27), .72),
            ('neck-hood-rear', 180, 10, (0, 0, 1.27), .72),
            ('pack', 145, 10, (0, 0, 1.00), .84),
        ])
    elif clip == 'Stretch':
        views.extend([
            ('headphones-arms-front', 0, 4, (0, 0, 1.32), .78),
            ('headphones-arms-side', -90, 4, (0, 0, 1.32), .78),
            ('shoulders-hood', 145, 14, (0, 0, 1.10), .68),
            ('elbows', 65, 0, (0, 0, 1.05), .88),
            ('pack', 140, 10, (0, 0, .98), .78),
        ])
    elif clip == 'Backflip':
        views = [(name, azimuth, elevation, (0, 0, 1.02), 2.85)
                 for name, azimuth, elevation, _, _ in views]
        views.extend([
            ('takeoff-arms', -42, 5, (0, -.03, 1.38), 1.12),
            ('tuck-side', -90, 0, (0, 0, 1.05), 1.95),
            ('tuck-three-quarter', -135, 8, (0, 0, 1.05), 1.95),
        ])
        close_up_frames = {
            'takeoff-arms': (9, 10, 11, 12, 13, 14),
            'tuck-side': (17, 18, 20, 22, 24, 25),
            'tuck-three-quarter': (17, 18, 20, 22, 24, 25),
        }
    elif clip == 'Victory':
        views = [(name, azimuth, elevation, (0, 0, 1.05), 2.30)
                 for name, azimuth, elevation, _, _ in views]
        views.extend([
            ('fist-pump-front', 0, 4, (-.15, -.06, 1.31), 1.05),
            ('fist-pump-side', -90, 3, (-.17, -.08, 1.29), 1.05),
            ('elbow-headphones', -44, 4, (-.16, -.05, 1.29), 1.05),
            ('backpack', -155, 10, (0, 0, 1.06), .91),
            ('shoe-landing', -90, 0, (0, 0, .26), .73),
        ])
        follow_hips.update(('fist-pump-front', 'fist-pump-side', 'elbow-headphones', 'backpack'))

    scene.frame_set(frames[0])
    pelvis = rig.pose.bones['pelvis']
    initial_hip_height = pelvis.head.z

    with TemporaryDirectory() as temp:
        tile = Path(temp) / 'tile.png'
        for name, azimuth, elevation, center, height in views:
            camera = scene.camera
            a, e = radians(azimuth), radians(elevation)
            target = Vector(center)
            offset = 6 * Vector((sin(a) * cos(e), -cos(a) * cos(e), sin(e)))
            camera.rotation_euler = (-offset).to_track_quat('-Z', 'Y').to_euler()
            width, pixels_high = (360, 440) if height > 1.5 else (420, 340)
            scene.render.resolution_x, scene.render.resolution_y = width, pixels_high
            camera.data.ortho_scale = height * max(1, width / pixels_high)
            columns = 5 if clip == 'Idle' else 3
            shot_frames = close_up_frames.get(name, frames)
            rows = ceil(len(shot_frames) / columns)
            sheet = np.zeros((rows * pixels_high, columns * width, 4), dtype=np.float32)
            for i, frame in enumerate(shot_frames):
                scene.frame_set(frame)
                camera.location = target + offset
                if name in follow_hips:
                    camera.location.z += pelvis.head.z - initial_hip_height
                scene.render.filepath = str(tile)
                bpy.ops.render.render(write_still=True)
                image = bpy.data.images.load(str(tile))
                pixels = np.empty(width * pixels_high * 4, dtype=np.float32)
                image.pixels.foreach_get(pixels)
                bpy.data.images.remove(image)
                row, column = divmod(i, columns)
                bottom = (rows - row - 1) * pixels_high
                sheet[bottom:bottom + pixels_high, column * width:(column + 1) * width] = pixels.reshape(
                    pixels_high, width, 4)
            path = directory / f'{clip}_{name}.png'
            output = bpy.data.images.new(path.stem, columns * width, rows * pixels_high, alpha=True)
            output.pixels.foreach_set(sheet.ravel())
            output.filepath_raw, output.file_format = str(path), 'PNG'
            output.save()
            bpy.data.images.remove(output)
            print(f'Wrote {path} (frames {", ".join(map(str, shot_frames))}, left to right, top to bottom)')
