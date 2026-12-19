"""Build RushRunner's coin with Blender's embedded Python interpreter.

Run with Blender --background --factory-startup --python-exit-code 1 --python generate_coin.py.
The output paths are relative to the project root, independent of the working directory.
"""

from math import cos, pi, sin
from pathlib import Path

import bpy
from bpy_extras.anim_utils import action_get_channelbag_for_slot
from mathutils import Vector


PROJECT_ROOT = Path(__file__).resolve().parents[2]
BLEND_PATH = PROJECT_ROOT / "art/blender/coin.blend"
GLB_PATH = PROJECT_ROOT / "app/src/main/assets/models/coin.glb"

SIDES = 48
FPS = 30
START_FRAME = 1
END_FRAME = START_FRAME + 2 * FPS
BODY, POLISHED, ACCENT = range(3)


def gold_material(name, color, metallic, roughness):
    material = bpy.data.materials.new(name)
    material.diffuse_color = (*color, 1.0)
    shader = material.node_tree.nodes.get("Principled BSDF")
    shader.inputs["Base Color"].default_value = material.diffuse_color
    shader.inputs["Metallic"].default_value = metallic
    shader.inputs["Roughness"].default_value = roughness
    return material


def add_coin_body(vertices, faces, materials):
    # Radii and depths from the recessed face to the outside of the bevel.
    front_profile = [(0.780, 0.126), (0.822, 0.126), (0.863, 0.171),
                     (0.929, 0.171), (0.977, 0.130), (1.0, 0.077)]
    front_materials = [ACCENT, POLISHED, POLISHED, POLISHED, BODY]
    rim_start = len(front_profile)
    profile = front_profile + [(1.0, 0.052), (1.0, -0.052)]
    profile += [(radius, -depth) for radius, depth in reversed(front_profile)]
    band_materials = front_materials + [BODY, BODY, BODY] + front_materials[::-1]

    for ring, (radius, depth) in enumerate(profile):
        for side in range(SIDES):
            angle = 2 * pi * side / SIDES
            in_groove = ring in (rim_start, rim_start + 1) and side % 4 in (1, 2)
            edge_radius = radius - 0.023 if in_groove else radius
            vertices.append((edge_radius * cos(angle), depth, edge_radius * sin(angle)))

    faces.append(tuple(reversed(range(SIDES))))
    materials.append(BODY)
    for ring, material in enumerate(band_materials):
        row = ring * SIDES
        next_row = row + SIDES
        for side in range(SIDES):
            next_side = (side + 1) % SIDES
            faces.append((row + side, row + next_side, next_row + next_side, next_row + side))
            materials.append(ACCENT if ring == rim_start and side % 4 == 1 else material)
    faces.append(tuple(range(len(vertices) - SIDES, len(vertices))))
    materials.append(BODY)
    return rim_start


def add_bolt(vertices, faces, materials, face_side):
    outline = tuple(Vector(point) for point in (
        (0.12, 0.59), (-0.35, -0.055), (-0.035, -0.055), (-0.19, -0.59),
        (0.37, 0.14), (0.065, 0.14), (0.29, 0.59),
    ))
    count = len(outline)
    inset = []
    for index, point in enumerate(outline):
        incoming = (point - outline[index - 1]).normalized()
        outgoing = (outline[(index + 1) % count] - point).normalized()
        normal_a = Vector((-incoming.y, incoming.x))
        normal_b = Vector((-outgoing.y, outgoing.x))
        inset.append(point + 0.014 * (normal_a + normal_b) / (1 + normal_a.dot(normal_b)))

    start = len(vertices)
    for shape, depth in ((outline, 0.119), (outline, 0.159), (inset, 0.185)):
        # Mirror the back so the relief reads the same from either face.
        vertices.extend((-face_side * x, face_side * depth, z) for x, z in shape)

    faces.append(tuple(reversed(range(start, start + count))))
    materials.append(ACCENT)
    for ring, material in enumerate((ACCENT, POLISHED)):
        row = start + ring * count
        next_row = row + count
        for index in range(count):
            next_index = (index + 1) % count
            faces.append((row + index, row + next_index, next_row + next_index, next_row + index))
            materials.append(material)
    faces.append(tuple(range(start + 2 * count, start + 3 * count)))
    materials.append(POLISHED)


def build_coin(scene):
    vertices, faces, materials = [], [], []
    rim_start = add_coin_body(vertices, faces, materials)
    body_face_count = len(faces)
    body_vertex_count = len(vertices)
    add_bolt(vertices, faces, materials, -1)
    add_bolt(vertices, faces, materials, 1)

    mesh = bpy.data.meshes.new("Coin Mesh")
    mesh.from_pydata(vertices, [], faces)
    mesh.materials.append(gold_material("Sun Gold", (0.95, 0.50, 0.045), 0.48, 0.32))
    mesh.materials.append(gold_material("Polished Gold", (1.0, 0.72, 0.15), 0.60, 0.27))
    mesh.materials.append(gold_material("Burnished Gold", (0.39, 0.145, 0.017), 0.48, 0.38))

    for polygon, material in zip(mesh.polygons, materials, strict=True):
        polygon.material_index = material
        if 0 < polygon.index < body_face_count - 1:
            band = (polygon.index - 1) // SIDES
            polygon.use_smooth = band not in (rim_start - 1, rim_start, rim_start + 1)
    # Smooth around each ring while keeping distinct bevels in the profile.
    for edge in mesh.edges:
        first, second = edge.vertices
        if first < body_vertex_count and first // SIDES == second // SIDES:
            edge.use_edge_sharp = True

    if mesh.validate():
        raise ValueError("Coin mesh required structural corrections")
    mesh.update()
    coin = bpy.data.objects.new("RushRunner Coin", mesh)
    scene.collection.objects.link(coin)
    bpy.context.view_layer.objects.active = coin
    coin.select_set(True)
    return coin


def animate_coin(scene, coin):
    scene.render.fps = FPS
    scene.render.fps_base = 1.0
    scene.frame_start = START_FRAME
    scene.frame_end = END_FRAME
    scene.use_preview_range = True
    scene.frame_preview_end = END_FRAME - 1
    scene.frame_preview_start = START_FRAME

    # Blender Z becomes glTF Y. Linear Euler keys give a constant spin speed.
    coin.rotation_mode = "XYZ"
    coin.rotation_euler.z = 0.0
    coin.keyframe_insert(data_path="rotation_euler", index=2, frame=START_FRAME)
    coin.rotation_euler.z = 2 * pi
    coin.keyframe_insert(data_path="rotation_euler", index=2, frame=END_FRAME)
    animation = coin.animation_data
    animation.action.name = "Coin Spin"
    channelbag = action_get_channelbag_for_slot(animation.action, animation.action_slot)
    for curve in channelbag.fcurves:
        for keyframe in curve.keyframe_points:
            keyframe.interpolation = "LINEAR"
    scene.frame_set(START_FRAME)


def set_editor_view():
    look_direction = Vector((3, -8, 2.5))
    view_rotation = look_direction.to_track_quat("Z", "Y")
    for screen in bpy.data.screens:
        for area in screen.areas:
            if area.type == "VIEW_3D":
                space = area.spaces.active
                space.shading.color_type = "MATERIAL"
                space.region_3d.view_rotation = view_rotation
                space.region_3d.view_distance = 3.8
                space.region_3d.view_perspective = "ORTHO"


def main():
    bpy.ops.wm.read_factory_settings(use_empty=True)
    scene = bpy.context.scene
    coin = build_coin(scene)
    animate_coin(scene, coin)
    set_editor_view()

    GLB_PATH.parent.mkdir(parents=True, exist_ok=True)
    bpy.ops.export_scene.gltf(
        filepath=str(GLB_PATH),
        export_format="GLB",
        export_yup=True,
        export_animations=True,
        export_force_sampling=True,
        export_anim_slide_to_zero=True,
    )

    BLEND_PATH.parent.mkdir(parents=True, exist_ok=True)
    bpy.context.preferences.filepaths.save_version = 0
    bpy.context.preferences.filepaths.file_preview_type = "NONE"
    bpy.ops.wm.save_as_mainfile(filepath=str(BLEND_PATH))
    coin.data.calc_loop_triangles()
    print(f"Generated {len(coin.data.loop_triangles)} triangles with a 2-second spin")


if __name__ == "__main__":
    main()
