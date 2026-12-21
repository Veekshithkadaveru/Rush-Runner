"""Build the four B2 façades with Blender's embedded Python.

Run Blender --background --factory-startup --python-exit-code 1 --python
tools/blender/generate_city_buildings.py. The rendered frontage faces −X.
Blender Z is up and glTF export converts it to Y up.
"""

from math import cos, pi, sin
from pathlib import Path

import bpy
from mathutils import Vector


PROJECT_ROOT = Path(__file__).resolve().parents[2]
BLEND_PATH = PROJECT_ROOT / "art/blender/city_buildings.blend"
MODELS = PROJECT_ROOT / "app/src/main/assets/models/city"
PAINT = "Facade paint"

IVORY = "F1E4CF"
STONE = "C9B7A4"
REVEAL = "526875"
GLASS = "6D94A3"
SKY_GLASS = "AAC4C5"
METAL = "4D6968"
GREEN = "698565"
LEAF = "91A470"


def linear_color(hex_color):
    def channel(value):
        value /= 255
        return value / 12.92 if value <= 0.04045 else ((value + 0.055) / 1.055) ** 2.4

    return (*map(channel, bytes.fromhex(hex_color)), 1.0)


def rectangle(x0, x1, y0, y1):
    return ((x0, y0), (x1, y0), (x1, y1), (x0, y1))


def clipped_corners(x0, x1, y0, y1, cut):
    return (
        (x0 + cut, y0), (x1 - cut, y0), (x1, y0 + cut), (x1, y1 - cut),
        (x1 - cut, y1), (x0 + cut, y1), (x0, y1 - cut), (x0, y0 + cut),
    )


class Building:
    def __init__(self):
        self.vertices = []
        self.faces = []
        self.colors = []

    def face(self, indices, color):
        self.faces.append(tuple(indices))
        self.colors.append(color)

    def shell(self, lower, upper, color, cap):
        start = len(self.vertices)
        count = len(lower)
        self.vertices.extend(lower)
        self.vertices.extend(upper)
        self.face(range(start + count - 1, start - 1, -1), color)
        for i in range(count):
            current = start + i
            following = start + (i + 1) % count
            self.face((current, following, following + count, current + count), color)
        self.face(range(start + count, start + 2 * count), cap)

    def loft(self, footprint, bottom, crown, top, color, cap=None):
        self.shell(
            [(x, y, bottom) for x, y in footprint],
            [(x, y, top) for x, y in crown],
            color, cap or color,
        )

    def slab(self, footprint, bottom, top, color):
        self.loft(footprint, bottom, footprint, top, color)

    def box(self, x0, x1, y0, y1, z0, z1, color):
        self.slab(rectangle(x0, x1, y0, y1), z0, z1, color)

    def profile(self, x0, x1, outline, color):
        # A counterclockwise outline in the YZ plane faces +X.
        self.shell([(x0, y, z) for y, z in outline], [(x1, y, z) for y, z in outline], color, color)

    def panel(self, x, y0, y1, z0, z1, color):
        start = len(self.vertices)
        self.vertices.extend(((x, y0, z0), (x, y0, z1), (x, y1, z1), (x, y1, z0)))
        self.face(range(start, start + 4), color)

    def panes(self, x, left, right, bottom, top, glass):
        mid = (left + right) / 2
        bar = bottom + (top - bottom) * 0.61
        self.panel(x, left, mid - 0.033, bottom, bar - 0.033, glass)
        self.panel(x, mid + 0.033, right, bottom, bar - 0.033, GLASS)
        self.panel(x, left, mid - 0.033, bar + 0.033, top, GLASS)
        self.panel(x, mid + 0.033, right, bar + 0.033, top, SKY_GLASS)

    def sash(self, facade, y, bottom, width, height, trim=IVORY, glass=REVEAL):
        left, right = y - width / 2, y + width / 2
        top = bottom + height
        self.box(facade - 0.095, facade + 0.005, left - 0.10, right + 0.10, bottom - 0.085, top + 0.09, trim)
        self.box(facade - 0.20, facade + 0.015, left - 0.18, right + 0.18, bottom - 0.16, bottom - 0.07, trim)
        self.panes(facade - 0.102, left, right, bottom, top, glass)

    def arched_sash(self, facade, y, bottom, spring, radius, trim=IVORY):
        def arch(r, base):
            return ((y - r, base), (y + r, base)) + tuple(
                (y + r * cos(pi * i / 10), spring + r * sin(pi * i / 10)) for i in range(11)
            )

        self.profile(facade - 0.13, facade + 0.006, arch(radius + 0.12, bottom - 0.09), trim)
        self.profile(facade - 0.142, facade - 0.13, arch(radius, bottom), GLASS)
        self.box(facade - 0.16, facade - 0.140, y - 0.045, y + 0.045, bottom, spring + radius - 0.02, trim)
        self.box(facade - 0.16, facade - 0.140, y - radius, y + radius, spring - 0.035, spring + 0.04, trim)

    def returns(self, sides, center, rows, trim=IVORY):
        for y in sides:
            sign = -1 if y < 0 else 1
            side0, side1 = sorted((y, y + sign * 0.10))
            glass0, glass1 = sorted((y + sign * 0.10, y + sign * 0.115))
            sill0, sill1 = sorted((y, y + sign * 0.18))
            for row in rows:
                self.box(center - 0.55, center + 0.55, side0, side1, row - 0.07, row + 1.08, trim)
                self.box(center - 0.44, center + 0.44, glass0, glass1, row, row + 1, GLASS)
                self.box(center - 0.60, center + 0.60, sill0, sill1, row - 0.12, row - 0.035, trim)

    def balcony(self, facade, center, width, level, deck=IVORY):
        left, right = center - width / 2, center + width / 2
        front = facade - 0.73
        self.box(front, facade + 0.025, left, right, level - 0.15, level, deck)
        self.box(front + 0.03, front + 0.11, left + 0.01, right - 0.01, level + 0.77, level + 0.85, METAL)
        self.box(front + 0.04, front + 0.097, left + 0.05, right - 0.05, level + 0.23, level + 0.28, METAL)
        posts = round(width / 0.34)
        for i in range(posts + 1):
            y = left + 0.065 + (width - 0.13) * i / posts
            self.box(front + 0.047, front + 0.09, y - 0.025, y + 0.025, level, level + 0.80, METAL)
        for y in (left + 0.065, right - 0.065):
            self.box(front + 0.048, facade + 0.01, y - 0.03, y + 0.03, level + 0.77, level + 0.85, METAL)
            self.box(facade - 0.18, facade - 0.12, y - 0.025, y + 0.025, level, level + 0.78, METAL)

    def planter(self, x, y, z, pot):
        self.box(x - 0.15, x + 0.15, y - 0.31, y + 0.31, z, z + 0.27, pot)
        self.box(x - 0.17, x + 0.17, y - 0.33, y + 0.33, z + 0.22, z + 0.30, pot)
        for offset, height in ((-0.18, 0.53), (0, 0.62), (0.16, 0.49)):
            self.loft(
                rectangle(x - 0.125, x + 0.125, y + offset - 0.12, y + offset + 0.12), z + 0.29,
                rectangle(x - 0.068, x + 0.075, y + offset - 0.07, y + offset + 0.08), z + height,
                GREEN, LEAF,
            )

    def make_object(self, name, material):
        mesh = bpy.data.meshes.new(name)
        mesh.from_pydata(self.vertices, [], self.faces)
        if mesh.validate():
            raise ValueError(f"{name} required structural mesh corrections")
        mesh.materials.append(material)
        paint = mesh.color_attributes.new(name=PAINT, type="FLOAT_COLOR", domain="CORNER")
        palette = {code: linear_color(code) for code in set(self.colors)}
        for polygon, code in zip(mesh.polygons, self.colors, strict=True):
            for loop in polygon.loop_indices:
                paint.data[loop].color = palette[code]
        mesh.update()
        mesh.calc_loop_triangles()
        obj = bpy.data.objects.new(name, mesh)
        bpy.context.scene.collection.objects.link(obj)
        return obj


def coral_loft(b):
    coral, brick, rose = "E8AD96", "BC7869", "D7927D"
    facade = -3.10
    b.box(-3.17, 3.18, -4.9, 4.9, 0, 0.32, STONE)
    b.box(facade, 3.12, -4.82, 4.82, 0.30, 2.84, brick)
    b.box(facade, 3.12, -4.82, 4.82, 2.84, 7.55, coral)
    for level in (2.78, 5.17, 7.45):
        b.box(-3.25, 3.25, -4.94, 4.94, level, level + 0.13, IVORY)
    for y in (-3.19, 0, 3.19):
        b.sash(facade, y, 0.43, 2.38, 1.97, "E5BBA6")
        b.box(-3.57, -3.095, y - 1.24, y + 1.24, 2.43, 2.57, "52757A")
    for level in (3.12, 5.48):
        for y in (-3.48, -1.16, 1.16, 3.48):
            b.sash(facade, y, level, 1.30, 1.43)
    for y in (-4.61, -2.34, 0, 2.34, 4.61):
        b.box(-3.155, -3.09, y - 0.068, y + 0.068, 2.93, 7.45, rose)
    b.balcony(facade, -2.31, 3.9, 5.43)
    b.planter(-3.54, -3.85, 5.44, rose)
    b.returns((-4.82, 4.82), -0.9, (1.04, 3.48, 5.80))
    b.returns((-4.82, 4.82), 1.45, (3.48, 5.80))

    # The setback top floor leaves an open terrace along one half of the roof.
    b.box(-2.54, 2.94, -4.77, 1.55, 7.57, 9.89, coral)
    b.box(-2.68, 3.07, -4.89, 1.67, 9.85, 10.04, IVORY)
    for y in (-3.74, -1.58, 0.58):
        b.sash(-2.54, y, 8.0, 1.19, 1.37)
    b.box(-3.14, -2.90, -4.91, 4.91, 7.58, 8.09, rose)
    b.box(-3.19, -2.85, -4.96, 4.96, 8.07, 8.18, IVORY)
    b.box(-2.90, 3.09, 4.71, 4.91, 7.58, 8.09, rose)
    b.box(-2.90, 3.13, 4.66, 4.96, 8.07, 8.18, IVORY)
    for y in (2.54, 3.89):
        b.planter(-1.96, y, 7.57, rose)
    b.box(0.9, 1.67, -3.45, -2.68, 10.03, 10.66, brick)
    b.box(0.81, 1.76, -3.53, -2.60, 10.64, 10.81, IVORY)


def mint_arcade(b):
    mint, jade, roof = "A4CBB8", "7EA798", "6D8B80"
    facade = -3.04
    b.box(-3.15, 3.22, -5.02, 5.02, 0, 0.24, STONE)
    b.box(-2.53, 3.08, -4.94, 4.94, 0.22, 3.05, "B9C2AF")
    b.box(facade, 3.08, -4.94, 4.94, 2.98, 7.34, mint)
    for level in (3.03, 5.17, 7.25):
        b.box(-3.20, 3.25, -5.08, 5.08, level, level + 0.12, IVORY)
    for y in (-3.26, 0, 3.26):
        b.sash(-2.53, y, 0.43, 2.25, 2.24, "D4D2BD")
        for offset in (-1.38, 1.38):
            column = y + offset
            b.box(-3.23, -2.52, column - 0.16, column + 0.16, 0.22, 1.71, "E0D7BF")
            for level in (0.24, 1.62):
                b.box(-3.33, -2.51, column - 0.22, column + 0.22, level, level + 0.11, IVORY)
        for block in range(12):
            angle0, angle1 = pi * block / 12, pi * (block + 1) / 12
            outline = tuple(
                (y + radius * cos(angle), 1.69 + radius * sin(angle))
                for radius, angle in ((1.17, angle0), (1.40, angle0), (1.40, angle1), (1.17, angle1))
            )
            b.profile(-3.25, -2.51, outline, IVORY if block in (2, 5, 6, 9) else "DFD3B9")
        b.arched_sash(facade, y, 3.31, 4.33, 0.61)
        b.sash(facade, y, 5.48, 1.18, 1.24)
    b.balcony(facade, 0, 2.5, 3.28)
    b.planter(-3.52, 0.88, 3.29, "BC9279")
    b.returns((-4.94, 4.94), -0.72, (0.98, 3.58, 5.65))
    b.returns((-4.94, 4.94), 1.61, (3.58, 5.65))
    b.loft(rectangle(-3.36, 3.37, -5.18, 5.18), 7.34,
           rectangle(-1.73, 1.86, -3.59, 3.59), 8.48, roof, "83998C")
    b.box(-1.77, 1.90, -3.64, 3.64, 8.46, 8.58, jade)
    for y in (-2.31, 2.31):
        b.box(0.30, 1.01, y - 0.33, y + 0.33, 8.54, 8.97, "D4D2BD")
        b.box(0.23, 1.08, y - 0.40, y + 0.40, 8.93, 9.04, IVORY)


def cream_tower(b):
    cream, gold, bronze, blue = "F1D9A8", "D6B586", "AF8269", "82A6A0"
    facade = -3.03
    b.slab(clipped_corners(-3.15, 3.15, -3.99, 3.99, 0.47), 0, 0.33, STONE)
    b.slab(clipped_corners(facade, 3.05, -3.88, 3.88, 0.47), 0.31, 2.71, gold)
    b.slab(clipped_corners(facade, 3.05, -3.88, 3.88, 0.47), 2.71, 9.69, cream)
    for level in (2.66, 7.34, 9.60):
        b.slab(clipped_corners(-3.17, 3.19, -4.02, 4.02, 0.50), level, level + 0.12, IVORY)
    b.sash(facade, 0, 0.43, 1.74, 2.12)
    for y in (-2.36, 2.36):
        b.sash(facade, y, 0.68, 1.30, 1.55)
    b.box(-3.56, -3.02, -1.49, 1.49, 2.56, 2.72, bronze)

    # A projecting bay and its ribs rise through the shoulders to the stepped crown.
    b.box(-3.22, -3.01, -1.16, 1.16, 2.77, 9.52, blue)
    for y in (-1.22, 1.22):
        b.box(-3.32, -3.01, y - 0.085, y + 0.085, 2.77, 9.78, IVORY)
    for level in (3.09, 5.37, 7.62):
        b.sash(-3.22, 0, level, 1.48, 1.53, "F6ECD4")
        for y in (-2.44, 2.44):
            b.sash(facade, y, level + 0.16, 0.93, 1.28)
    b.balcony(facade, 2.39, 1.72, 5.50)
    b.planter(-3.50, 2.92, 5.51, bronze)
    b.returns((-3.88, 3.88), -1.08, (1.0, 3.42, 5.68, 7.96))
    b.returns((-3.88, 3.88), 1.48, (3.42, 5.68, 7.96))

    for x0, x1, y, height0, height1 in (
        (-2.70, 2.73, 3.20, 9.71, 10.42),
        (-2.38, 2.42, 2.62, 10.41, 11.15),
        (-1.89, 1.91, 1.69, 11.14, 12.32),
    ):
        b.slab(clipped_corners(x0, x1, -y, y, 0.35), height0, height1, gold)
        b.slab(clipped_corners(x0 - 0.10, x1 + 0.10, -y - 0.10, y + 0.10, 0.39), height1, height1 + 0.13, IVORY)
    for y in (-1.02, 0, 1.02):
        b.box(-1.995, -1.88, y - 0.095, y + 0.095, 11.18, 12.64, IVORY)
    b.sash(-1.89, -0.52, 11.32, 0.42, 0.68)
    b.sash(-1.89, 0.52, 11.32, 0.42, 0.68)


def lilac_hall(b):
    lilac, mauve, roof, canopy = "B9B4D3", "9690AF", "736A87", "607D95"
    facade = -3.07
    b.box(-3.16, 3.20, -4.27, 3.66, 0, 0.31, STONE)
    b.box(facade, 3.09, -4.15, 3.54, 0.29, 7.23, lilac)
    b.box(-2.73, 2.98, 3.54, 5.12, 0, 5.38, mauve)
    b.box(-2.86, 3.05, 3.50, 5.25, 5.27, 5.51, IVORY)
    b.box(-2.73, 2.98, 3.53, 4.96, 5.50, 5.85, mauve)
    for level in (2.49, 4.74):
        b.box(-3.17, 3.20, -4.21, 3.60, level, level + 0.12, IVORY)
    for y in (-2.77, -0.31, 2.15):
        b.arched_sash(facade, y, 0.42, 1.73, 0.65)
        b.sash(facade, y, 2.87, 1.14, 1.42)
        b.sash(facade, y, 5.19, 1.02, 1.49)
    b.sash(-2.73, 4.33, 0.52, 0.82, 1.68)
    b.sash(-2.73, 4.33, 2.98, 0.81, 1.34)
    for y in (-2.77, 2.15):
        b.balcony(facade, y, 1.70, 5.12)
    b.planter(-3.52, -3.30, 5.13, "B8816E")
    b.box(-3.85, facade + 0.02, -3.94, 3.32, 2.30, 2.47, canopy)
    for y in (-3.77, -1.81, 1.00, 3.15):
        b.box(-3.84, -3.72, y - 0.062, y + 0.062, 0.20, 2.30, IVORY)

    # The main ridge runs into the lot so the triangular gable reads from the road.
    ridge = -0.305
    b.profile(facade, 3.08, ((-4.15, 7.23), (3.54, 7.23), (3.54, 7.42),
                             (ridge, 10.43), (-4.15, 7.42)), lilac)
    for left, bottom, right, top in ((-4.46, 7.17, ridge, 10.39), (ridge, 10.39, 3.85, 7.17)):
        b.profile(-3.36, 3.34, ((left, bottom), (right, top), (right, top + 0.16), (left, bottom + 0.16)), roof)
        b.profile(-3.405, -3.35, ((left, bottom), (right, top), (right, top + 0.064), (left, bottom + 0.064)), IVORY)
    b.box(-3.37, 3.35, -0.41, -0.20, 10.42, 10.60, roof)
    b.arched_sash(facade, ridge, 7.63, 8.46, 0.68)
    for y in (-1.77, 1.17):
        b.sash(facade, y, 7.75, 0.50, 0.66)
    b.returns((-4.15,), -0.81, (0.94, 3.11, 5.45))
    b.returns((-4.15,), 1.48, (3.11, 5.45))
    b.returns((3.54,), -0.81, (5.99,))
    b.returns((5.12,), -0.81, (0.94, 3.11))
    b.box(1.24, 2.02, -2.40, -1.65, 8.55, 9.94, mauve)
    b.box(1.17, 2.09, -2.47, -1.58, 9.89, 10.06, IVORY)


def facade_material():
    material = bpy.data.materials.new("City façade paint")
    material.use_backface_culling = True
    nodes = material.node_tree.nodes
    paint = nodes.new("ShaderNodeVertexColor")
    paint.layer_name = PAINT
    paint.location = (-260, 240)
    shader = nodes.get("Principled BSDF")
    shader.inputs["Roughness"].default_value = 0.87
    shader.inputs["Metallic"].default_value = 0.0
    material.node_tree.links.new(paint.outputs["Color"], shader.inputs["Base Color"])
    return material


def export(obj, destination):
    for other in bpy.context.selected_objects:
        other.select_set(False)
    obj.select_set(True)
    bpy.context.view_layer.objects.active = obj
    bpy.ops.export_scene.gltf(
        filepath=str(destination), export_format="GLB", use_selection=True,
        export_yup=True, export_animations=False, export_materials="EXPORT",
        export_vertex_color="MATERIAL",
    )
    obj.select_set(False)


def set_editor_view():
    for screen in bpy.data.screens:
        for area in screen.areas:
            if area.type == "VIEW_3D":
                space = area.spaces.active
                space.shading.color_type = "VERTEX"
                space.region_3d.view_location = (0, 0, 5)
                space.region_3d.view_rotation = Vector((-7, -2.3, 3)).to_track_quat("Z", "Y")
                space.region_3d.view_distance = 40
                space.region_3d.view_perspective = "ORTHO"


def main():
    bpy.ops.wm.read_factory_settings(use_empty=True)
    bpy.context.preferences.filepaths.save_version = 0
    bpy.context.preferences.filepaths.file_preview_type = "NONE"
    MODELS.mkdir(parents=True, exist_ok=True)
    material = facade_material()
    objects = []
    for name, design in (
        ("coral_loft", coral_loft), ("mint_arcade", mint_arcade),
        ("cream_tower", cream_tower), ("lilac_hall", lilac_hall),
    ):
        building = Building()
        design(building)
        dimensions = tuple(zip(*building.vertices, strict=True))
        bounds = [(min(axis), max(axis)) for axis in dimensions]
        if not (-4 <= bounds[0][0] <= bounds[0][1] <= 4 and -5.7 <= bounds[1][0] <= bounds[1][1] <= 5.7
                and bounds[2][0] == 0 and 7.5 <= bounds[2][1] <= 13):
            raise ValueError(f"{name} exceeds the city lot: {bounds}")
        obj = building.make_object(name.replace("_", " ").title(), material)
        export(obj, MODELS / f"{name}.glb")
        objects.append(obj)
        print(f"{name}: {len(obj.data.loop_triangles)} triangles, Blender bounds {bounds}")

    for index, obj in enumerate(objects):
        obj.location.y = (index - 1.5) * 12.0
    set_editor_view()
    bpy.ops.wm.save_as_mainfile(filepath=str(BLEND_PATH))


if __name__ == "__main__":
    main()
