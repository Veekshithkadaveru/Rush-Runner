"""Build the editable streetscape kit and its four GLB modules with Blender.

Run with Blender --background --python-exit-code 1 --python generate_city_streetscape.py.
Blender uses Z up. A sidewalk module covers Y = 0 to 30, which exports as Z = -30 to 0.
The props are authored at ground level and laid out beside the sidewalk in the source file.
"""

from math import cos, pi, sin
from pathlib import Path
from random import Random
from tempfile import TemporaryDirectory

import bmesh
import bpy
from mathutils import Quaternion, Vector


PROJECT_ROOT = Path(__file__).resolve().parents[2]
SOURCE = PROJECT_ROOT / "art/blender/city_streetscape.blend"
MODELS = PROJECT_ROOT / "app/src/main/assets/models/city"
COLOR_LAYER = "Streetscape Colors"
SECTION_LENGTH = 30.0
WALK_HEIGHT = 0.14
GROUND_HALF_WIDTH = 105.0
TEAL = "426668"
DARK_TEAL = "335759"
TRIM = "71928C"
BRASS = "C09B65"


def linear_color(code):
    channels = (channel / 255 for channel in bytes.fromhex(code))
    return tuple(c / 12.92 if c <= 0.04045 else ((c + 0.055) / 1.055) ** 2.4 for c in channels) + (1.0,)


class Part:
    def __init__(self, name):
        self.name = name
        self.vertices = []
        self.faces = []
        self.colors = []
        self.smooth = []

    def add(self, vertices, faces, colors, smooth=False):
        start = len(self.vertices)
        self.vertices.extend(vertices)
        self.faces.extend(tuple(start + i for i in face) for face in faces)
        self.colors.extend([colors] * len(faces) if isinstance(colors, str) else colors)
        self.smooth.extend([smooth] * len(faces) if isinstance(smooth, bool) else smooth)

    def rings(self, rings, color, smooth=False):
        width = len(rings[0])
        faces = [tuple(reversed(range(width)))]
        for ring in range(len(rings) - 1):
            lower, upper = ring * width, (ring + 1) * width
            for i in range(width):
                j = (i + 1) % width
                faces.append((lower + i, lower + j, upper + j, upper + i))
        faces.append(tuple(range((len(rings) - 1) * width, len(rings) * width)))
        self.add([vertex for ring in rings for vertex in ring], faces, color,
                 [False] + [smooth] * (len(faces) - 2) + [False])

    def box(self, x, y, z, width, length, height, color):
        """An axis-aligned box with its base at z."""
        outline = ((x - width / 2, y - length / 2), (x + width / 2, y - length / 2),
                   (x + width / 2, y + length / 2), (x - width / 2, y + length / 2))
        self.rings([[(a, b, level) for a, b in outline] for level in (z, z + height)], color)

    def lathe(self, x, y, profile, color, sides=8, smooth=False):
        angles = tuple((i + 0.5) * 2 * pi / sides for i in range(sides))
        self.rings([[(x + radius * cos(a), y + radius * sin(a), z) for a in angles]
                    for z, radius in profile], color, smooth)

    def tube(self, points, radii, color, sides=8):
        points = [Vector(point) for point in points]
        rings = []
        for i, (point, radius) in enumerate(zip(points, radii, strict=True)):
            axis = (points[min(i + 1, len(points) - 1)] - points[max(i - 1, 0)]).normalized()
            reference = Vector((0, 1, 0)) if abs(axis.y) < 0.9 else Vector((1, 0, 0))
            across = axis.cross(reference).normalized()
            radial = across.cross(axis)
            rings.append([tuple(point + radius * (radial * cos(a) + across * sin(a)))
                          for a in (j * 2 * pi / sides for j in range(sides))])
        self.rings(rings, color, smooth=True)


def paving_strip(part, side, inner, outer, start, end, color):
    """A strip between two (width, height) points, with normals facing the street or sky."""
    start, end = max(0.0, start), min(SECTION_LENGTH, end)
    if end <= start:
        return
    ax, az = inner
    bx, bz = outer
    vertices = [(side * ax, start, az), (side * bx, start, bz),
                (side * bx, end, bz), (side * ax, end, az)]
    indices = (0, 1, 2, 3) if side > 0 else (3, 2, 1, 0)
    part.add(vertices, [indices], color)


def sidewalk_parts():
    curb, paving, ground = Part("Beveled limestone curbs"), Part("Staggered paving"), Part("Building aprons")
    profiles = ((4.50, 0), (4.50, 0.095), (4.555, WALK_HEIGHT), (4.80, WALK_HEIGHT))
    curb_colors = ("BAA792", "E1CCB1", "F0DFC6")
    tile_colors = ("DCC7AA", "D2BCA3", "E1CDAF", "D6C1A6", "DBCAAE")
    for side in (-1, 1):
        for face, (inner, outer) in enumerate(zip(profiles, profiles[1:])):
            for start in range(0, int(SECTION_LENGTH), 3):
                paving_strip(curb, side, inner, outer, start, start + 0.023, "C3AF99")
                paving_strip(curb, side, inner, outer, start + 0.023, start + 3, curb_colors[face])

        for x0, x1, color in ((4.80, 4.91, "889889"), (5.735, 5.76, "B9AA99"),
                              (6.575, 6.60, "B9AA99"), (7.43, 7.60, "B88F72")):
            paving_strip(paving, side, (x0, WALK_HEIGHT), (x1, WALK_HEIGHT), 0, SECTION_LENGTH, color)

        for row, (inner, outer) in enumerate(((4.91, 5.735), (5.76, 6.575), (6.60, 7.43))):
            for tile in range(-1, 20):
                start = tile * 1.5 + (row % 2) * 0.75
                a, b = (inner, WALK_HEIGHT), (outer, WALK_HEIGHT)
                paving_strip(paving, side, a, b, start, start + 0.024, "B9AA99")
                paving_strip(paving, side, a, b, start + 0.024, start + 1.5,
                             tile_colors[(tile + row * 2) % len(tile_colors)])

        paving_strip(paving, side, (7.60, WALK_HEIGHT), (7.60, 0), 0, SECTION_LENGTH, "AE9E8E")
        paving_strip(ground, side, (7.60, 0), (8.70, 0), 0, SECTION_LENGTH, "C8BAA8")
        paving_strip(ground, side, (8.70, 0), (GROUND_HALF_WIDTH, 0), 0, SECTION_LENGTH, "D1C3AF")
    return [curb, paving, ground]


def railing_parts():
    feet, posts, rails, inlay = (Part(name) for name in (
        "Limestone post shoes", "Cast uprights", "Rail frame and balusters", "Bronze details"))
    for y in (-1.82, 0.0, 1.82):
        feet.lathe(0, y, ((0, 0.184), (0.082, 0.184), (0.12, 0.148)), "CABCAB")
        posts.lathe(0, y, ((0.12, 0.085), (0.20, 0.083), (0.82, 0.056),
                          (0.90, 0.061), (0.94, 0.045)), DARK_TEAL)
        inlay.lathe(0, y, ((0.854, 0.07), (0.885, 0.07)), BRASS)

    rails.box(0, 0, 0.80, 0.09, 3.86, 0.06, TEAL)
    rails.box(0, 0, 0.29, 0.064, 3.78, 0.048, DARK_TEAL)
    for center in (-0.91, 0.91):
        for offset in (-0.57, -0.30, 0.30, 0.57):
            rails.box(0, center + offset, 0.329, 0.043, 0.033, 0.474, TEAL)
        diamond = [(0, center, 0.80), (0, center + 0.21, 0.57), (0, center, 0.337),
                   (0, center - 0.21, 0.57), (0, center, 0.80)]
        for start, end in zip(diamond, diamond[1:]):
            inlay.tube((start, end), (0.022, 0.022), TRIM, sides=6)
        inlay.lathe(0, center, ((0.54, 0.053), (0.59, 0.053)), BRASS, sides=6)
    return [feet, posts, rails, inlay]


def lamp_parts():
    base, pole, brackets, caps, glass, details = (Part(name) for name in (
        "Stone footing", "Tapered street pole", "Curved brackets", "Lantern housing", "Frosted panes", "Brass trims"))
    base.lathe(0, 0, ((0, 0.26), (0.095, 0.26), (0.155, 0.197)), "D8CCB9")
    pole.lathe(0, 0, ((0.15, 0.175), (0.25, 0.168), (0.53, 0.128), (0.61, 0.108),
                      (2.20, 0.079), (3.55, 0.058), (4.18, 0.055)), DARK_TEAL, sides=10, smooth=True)
    for low, high, radius in ((0.235, 0.263, 0.174), (0.54, 0.571, 0.136), (3.41, 3.459, 0.070)):
        details.lathe(0, 0, ((low, radius), (high, radius)), BRASS, sides=10)

    brackets.tube(((0, 0, 4.08), (-0.05, 0, 4.224), (-0.16, 0, 4.30),
                   (-0.34, 0, 4.33), (-0.58, 0, 4.33)), (0.058, 0.052, 0.047, 0.045, 0.042), TEAL)
    brackets.tube(((0, 0, 3.66), (-0.09, 0, 3.88), (-0.17, 0, 4.04),
                   (-0.28, 0, 4.19), (-0.37, 0, 4.315)), (0.038, 0.032, 0.027, 0.024, 0.023), TEAL)

    x = -0.60
    caps.lathe(x, 0, ((3.86, 0.034), (3.91, 0.104), (3.97, 0.134), (4.017, 0.138)), DARK_TEAL)
    glass.lathe(x, 0, ((4.012, 0.108), (4.28, 0.181), (4.33, 0.182)), "F8E6BD")
    caps.lathe(x, 0, ((4.28, 0.228), (4.331, 0.228), (4.462, 0.149),
                      (4.526, 0.064), (4.57, 0.057)), TEAL)
    details.lathe(x, 0, ((4.275, 0.224), (4.292, 0.229)), BRASS)
    for i in range(8):
        angle = (i + 0.5) * pi / 4
        nx, ny = cos(angle), sin(angle)
        caps.tube(((x + 0.11 * nx, 0.11 * ny, 4.011), (x + 0.183 * nx, 0.183 * ny, 4.30)),
                  (0.016, 0.016), TEAL, sides=6)
    return [base, pole, brackets, caps, glass, details]


def foliage(name, center, radii, colors, seed, subdivisions=2):
    """A faceted crown with subtly varied corner colors and an irregular silhouette."""
    part = Part(name)
    bm = bmesh.new()
    bmesh.ops.create_icosphere(bm, subdivisions=subdivisions, radius=1.0)
    bm.verts.index_update()
    bm.normal_update()
    rng = Random(seed)
    vertices = [None] * len(bm.verts)
    for vertex in bm.verts:
        scale = rng.uniform(0.94, 1.02)
        vertices[vertex.index] = tuple(c + r * scale * v for c, r, v in zip(center, radii, vertex.co))
    faces = [tuple(vertex.index for vertex in face.verts) for face in bm.faces]
    shades = [colors[min(len(colors) - 1, int((face.normal.z + 1) * 1.5 + rng.random() * 0.52))]
              for face in bm.faces]
    bm.free()
    part.add(vertices, faces, shades)
    return part


def tree_parts():
    planter, rim, soil, branches = (Part(name) for name in (
        "Terracotta planter", "Planter rim", "Planting soil", "Trunk and branches"))
    planter.lathe(0, 0, ((0, 0.55), (0.07, 0.55), (0.12, 0.598), (0.39, 0.69)), "B97B60")
    rim.lathe(0, 0, ((0.367, 0.691), (0.421, 0.72), (0.462, 0.71), (0.47, 0.64)), "DFC19C")
    soil.lathe(0, 0, ((0.468, 0.593), (0.493, 0.593)), "857260")
    branches.tube(((0, 0, 0.47), (0.038, -0.05, 0.91), (-0.045, 0.016, 1.69),
                   (-0.125, 0.045, 2.64), (-0.105, -0.014, 3.75)), (0.125, 0.108, 0.090, 0.071, 0.043), "8B6A50")
    branches.tube(((-0.068, 0.028, 1.91), (0.23, 0.14, 2.52), (0.57, 0.19, 3.53)),
                  (0.071, 0.063, 0.031), "927459")
    branches.tube(((-0.10, 0.03, 2.34), (-0.28, -0.26, 2.76), (-0.42, -0.45, 3.47)),
                  (0.06, 0.047, 0.027), "927459")
    sage = ("4A7655", "61895C", "7DA367", "A6B975")
    laurel = ("406D57", "578567", "74A27A", "96B984")
    crowns = [
        foliage("Central crown", (-0.12, 0.02, 3.90), (0.94, 0.83, 1.14), sage, 12),
        foliage("Outer spray", (0.61, 0.15, 3.68), (0.65, 0.65, 0.85), sage, 16),
        foliage("Inner spray", (-0.62, -0.11, 3.57), (0.64, 0.69, 0.83), laurel, 19),
        foliage("Far spray", (0.02, 0.54, 3.72), (0.75, 0.68, 0.90), sage, 22),
        foliage("Near spray", (0.09, -0.55, 3.48), (0.71, 0.69, 0.79), laurel, 27),
        foliage("Crown tip", (-0.27, -0.25, 4.44), (0.65, 0.65, 0.66), sage, 31),
    ]
    flowers = []
    blossom_colors = (
        ("B74749", "D86660", "ED8D77", "F2A38B"),
        ("C78C45", "E0AD59", "F5CC78", "FBE0A0"),
        ("B38D6C", "D4B99F", "ECD6BC", "F6E5CA"),
    )
    for index in range(7):
        angle = index * 2 * pi / 7
        x, y = 0.42 * cos(angle), 0.42 * sin(angle)
        flowers.append(foliage("Planter leaves", (x, y, 0.50), (0.19, 0.18, 0.14), laurel,
                               100 + index, subdivisions=1))
        flowers.append(foliage("Planter blossoms", (x, y, 0.64 + 0.04 * (index % 2)), (0.13, 0.12, 0.085),
                               blossom_colors[index % len(blossom_colors)], 200 + index, subdivisions=1))
    return [planter, rim, soil, branches, *flowers, *crowns]


def make_material():
    material = bpy.data.materials.new("City Streetscape")
    material.use_nodes = True
    material.use_backface_culling = True
    nodes = material.node_tree.nodes
    shader = nodes.get("Principled BSDF")
    shader.inputs["Metallic"].default_value = 0.0
    shader.inputs["Roughness"].default_value = 0.88
    vertex_color = nodes.new("ShaderNodeVertexColor")
    vertex_color.layer_name = COLOR_LAYER
    vertex_color.location = (-310, 260)
    material.node_tree.links.new(vertex_color.outputs["Color"], shader.inputs["Base Color"])
    return material


def make_object(part, material, collection):
    mesh = bpy.data.meshes.new(part.name)
    mesh.from_pydata(part.vertices, [], part.faces)
    if mesh.validate():
        raise ValueError(f"Invalid mesh topology in {part.name}")
    mesh.materials.append(material)
    color_data = mesh.color_attributes.new(name=COLOR_LAYER, type="FLOAT_COLOR", domain="CORNER").data
    palette = {code: linear_color(code) for code in set(part.colors)}
    for polygon, color, smooth in zip(mesh.polygons, part.colors, part.smooth, strict=True):
        polygon.use_smooth = smooth
        for loop in polygon.loop_indices:
            color_data[loop].color = palette[color]
    mesh.update()
    obj = bpy.data.objects.new(part.name, mesh)
    collection.objects.link(obj)
    return obj


def export_module(name, parts, material, path):
    combined = Part(name.title() + " Module")
    for part in parts:
        combined.add(part.vertices, part.faces, part.colors, part.smooth)
    obj = make_object(combined, material, bpy.context.scene.collection)
    bpy.ops.object.select_all(action="DESELECT")
    obj.select_set(True)
    bpy.context.view_layer.objects.active = obj
    result = bpy.ops.export_scene.gltf(
        filepath=str(path), export_format="GLB", use_selection=True, export_yup=True,
        export_animations=False, export_normals=True, export_vertex_color="MATERIAL",
    )
    mesh = obj.data
    bpy.data.objects.remove(obj, do_unlink=True)
    bpy.data.meshes.remove(mesh)
    if "FINISHED" not in result:
        raise RuntimeError(f"Could not export {name}")


def main():
    bpy.ops.wm.read_factory_settings(use_empty=True)
    bpy.context.preferences.filepaths.save_version = 0
    material = make_material()
    modules = {
        "sidewalk": (sidewalk_parts(), (0, 0, 0)),
        "railing": (railing_parts(), (-4.1, -4.8, 0)),
        "lamp": (lamp_parts(), (0, -4.8, 0)),
        "tree": (tree_parts(), (4.1, -4.8, 0)),
    }
    for name, (parts, preview_location) in modules.items():
        collection = bpy.data.collections.new(name.title())
        bpy.context.scene.collection.children.link(collection)
        for part in parts:
            make_object(part, material, collection).location = preview_location

    for screen in bpy.data.screens:
        for area in screen.areas:
            if area.type != "VIEW_3D":
                continue
            view = area.spaces.active
            view.shading.color_type = "VERTEX"
            view.region_3d.view_location = (0, 2.8, 1.6)
            view.region_3d.view_distance = 26.0
            view.region_3d.view_rotation = Quaternion((0.930, 0.332, 0.055, 0.151)).normalized()

    MODELS.mkdir(parents=True, exist_ok=True)
    with TemporaryDirectory(prefix="streetscape-", dir=SOURCE.parent) as directory:
        staging = Path(directory)
        bpy.ops.wm.save_as_mainfile(filepath=str(staging / SOURCE.name))
        for name, (parts, _) in modules.items():
            export_module(name, parts, material, staging / f"{name}.glb")
        for name in modules:
            (staging / f"{name}.glb").replace(MODELS / f"{name}.glb")
        (staging / SOURCE.name).replace(SOURCE)


if __name__ == "__main__":
    main()
