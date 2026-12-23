"""Build the four B2 façades with Blender's embedded Python.

Run Blender --background --factory-startup --python-exit-code 1 --python
tools/blender/generate_city_buildings.py. The rendered frontage faces −X.
Blender Z is up and glTF export converts it to Y up.
"""

from array import array
from math import cos, floor, pi, sin
from pathlib import Path
from tempfile import TemporaryDirectory

import bpy
from mathutils import Vector


PROJECT_ROOT = Path(__file__).resolve().parents[2]
BLEND_PATH = PROJECT_ROOT / "art/blender/city_buildings.blend"
MODELS = PROJECT_ROOT / "app/src/main/assets/models/city"
PAINT = "Facade paint"
TILE_SIZE = 384
WALL_WIDTH = 12.0
WALL_HEIGHT = 13.0
BRICK = (0, 0)
ASHLAR = (1, 0)
PLASTER = (0, 1)
PLAIN = (1, 1)

LIMESTONE = "C4AD90"
STONE = "9F8B72"
REVEAL = "42423D"
GLASS = "3D565F"
SKY_GLASS = "6E858A"
METAL = "364C48"
GREEN = "698565"
LEAF = "91A470"


def linear_color(hex_color):
    def channel(value):
        value /= 255
        return value / 12.92 if value <= 0.04045 else ((value + 0.055) / 1.055) ** 2.4

    return (*map(channel, bytes.fromhex(hex_color)), 1.0)


def variation(x, y, salt):
    value = (x * 374761393 + y * 668265263 + salt * 1442695041) & 0xffffffff
    value = ((value ^ (value >> 13)) * 1274126177) & 0xffffffff
    return (value ^ (value >> 16)) / 0xffffffff


def mottling(x, y):
    X, Y = floor(x), floor(y)
    fx, fy = x - X, y - Y
    a = variation(X, Y, 17) * (1 - fx) + variation(X + 1, Y, 17) * fx
    b = variation(X, Y + 1, 17) * (1 - fx) + variation(X + 1, Y + 1, 17) * fx
    return a * (1 - fy) + b * fy


def masonry(x, z, width, height, joint, face_tone, mortar_tone):
    row = floor(z / height)
    staggered = x + width * 0.5 * (row % 2)
    column = floor(staggered / width)
    along, up = staggered - column * width, z - row * height
    edge = min(along, width - along, up, height - up)
    face = face_tone + 0.24 * variation(column, row, 39)
    mix = max(0, min(1, (edge - joint * 0.5) / joint))
    return mortar_tone + (face - mortar_tone) * mix


def facade_atlas():
    """Bake neutral material detail once. Each wall supplies its own albedo tint."""
    size = TILE_SIZE * 2
    image = bpy.data.images.new("Brick, ashlar and lime plaster", size, size, alpha=False)
    pixels = array("f")
    for row in range(size):
        z = (row % TILE_SIZE + 0.5) * WALL_HEIGHT / TILE_SIZE
        for column in range(size):
            x = (column % TILE_SIZE + 0.5) * WALL_WIDTH / TILE_SIZE
            if row >= TILE_SIZE and column >= TILE_SIZE:
                shade = 1.0
            else:
                grain = 0.05 * (variation(column, row, 29) - 0.5)
                weathering = mottling(x * 1.35, z * 2.1) - 0.5
                if row >= TILE_SIZE:
                    shade = 0.88 + 0.23 * weathering + grain
                elif column < TILE_SIZE:
                    shade = masonry(x, z, 0.34, 0.145, 0.023, 0.66, 0.98) + 0.14 * weathering + grain
                else:
                    shade = masonry(x, z, 0.81, 0.35, 0.019, 0.71, 0.54) + 0.16 * weathering + grain
                shade = min(1.0, shade)
            pixels.extend((shade, shade, shade, 1.0))
    image.pixels.foreach_set(pixels)
    image.pack()
    return image


def facade_uv(co, normal, finish):
    if finish == PLAIN or abs(normal.z) > 0.65:
        return (0.75, 0.75)
    horizontal = co.y if abs(normal.x) > abs(normal.y) else co.x
    # Use world scale on both street-facing walls and returns, with a vertical guard
    # texel at the base of each tile to keep the neighboring finish out of the filter.
    u = horizontal / WALL_WIDTH + 0.5
    v = (co.z / WALL_HEIGHT * (TILE_SIZE - 2) + 1) / TILE_SIZE
    return ((finish[0] + u) / 2, (finish[1] + v) / 2)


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
        self.wall_finishes = {STONE: ASHLAR}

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
        self.box(x - 0.046, x + 0.005, mid - 0.034, mid + 0.034, bottom, top, METAL)
        self.box(x - 0.044, x + 0.005, left, right, bar - 0.034, bar + 0.034, METAL)

    def sash(self, facade, y, bottom, width, height, trim=LIMESTONE, glass=REVEAL):
        left, right = y - width / 2, y + width / 2
        top = bottom + height
        self.box(facade - 0.021, facade + 0.005, left, right, bottom, top, REVEAL)
        for edge in (left, right):
            self.box(facade - 0.132, facade + 0.005, edge - 0.065, edge + 0.065, bottom - 0.072, top + 0.07, trim)
        self.box(facade - 0.146, facade + 0.005, left - 0.093, right + 0.093, top - 0.028, top + 0.065, trim)
        self.box(facade - 0.20, facade + 0.015, left - 0.125, right + 0.125, bottom - 0.105, bottom + 0.022, trim)
        self.panes(facade - 0.027, left, right, bottom, top, glass)

    def arched_sash(self, facade, y, bottom, spring, radius, trim=LIMESTONE):
        def arch(r, base):
            return ((y - r, base), (y + r, base)) + tuple(
                (y + r * cos(pi * i / 10), spring + r * sin(pi * i / 10)) for i in range(11)
            )

        self.profile(facade - 0.032, facade + 0.004, arch(radius, bottom), GLASS)
        for side in (-1, 1):
            jamb = y + side * (radius + 0.043)
            self.box(facade - 0.134, facade + 0.005, jamb - 0.055, jamb + 0.055, bottom - 0.065, spring, trim)
        for block in range(10):
            a, b = pi * block / 10, pi * (block + 1) / 10
            outer = radius + 0.10
            outline = tuple((y + width * cos(angle), spring + width * sin(angle))
                            for width, angle in ((outer, a), (outer, b), (radius, b), (radius, a)))
            self.profile(facade - 0.134, facade + 0.005, outline, trim)
        self.box(facade - 0.079, facade - 0.027, y - 0.035, y + 0.035, bottom, spring + radius - 0.02, METAL)
        self.box(facade - 0.082, facade - 0.027, y - radius, y + radius, spring - 0.030, spring + 0.032, METAL)
        self.box(facade - 0.181, facade + 0.010, y - radius - 0.11, y + radius + 0.11, bottom - 0.09, bottom + 0.02, trim)

    def returns(self, sides, center, rows, trim=LIMESTONE):
        for y in sides:
            sign = -1 if y < 0 else 1
            side0, side1 = sorted((y, y + sign * 0.10))
            glass0, glass1 = sorted((y + sign * 0.10, y + sign * 0.115))
            sill0, sill1 = sorted((y, y + sign * 0.18))
            for row in rows:
                self.box(center - 0.55, center + 0.55, side0, side1, row - 0.07, row + 1.08, trim)
                self.box(center - 0.44, center + 0.44, glass0, glass1, row, row + 1, GLASS)
                self.box(center - 0.60, center + 0.60, sill0, sill1, row - 0.12, row - 0.035, trim)

    def balcony(self, facade, center, width, level, deck=LIMESTONE):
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

    def awning(self, facade, center, width, height, fabric, stripe=None, depth=0.74):
        front, back = facade - depth, facade + 0.012
        lip = height - 0.30
        panels = 9 if stripe else 1
        left = center - width / 2
        for index in range(panels):
            y0 = left + width * index / panels
            y1 = left + width * (index + 1) / panels
            color = stripe if index % 2 else fabric
            top = ((front, y0, lip), (back, y0, height), (back, y1, height), (front, y1, lip))
            self.shell([(x, y, z - 0.035) for x, y, z in top], top, color, color)
            self.box(front - 0.022, front + 0.017, y0, y1, lip - 0.16, lip, color)
        for y in (left + 0.075, left + width - 0.075):
            self.box(front + 0.015, back, y - 0.024, y + 0.024, lip - 0.06, lip - 0.025, METAL)

    def planter(self, x, y, z, pot, blossoms=()):
        self.box(x - 0.15, x + 0.15, y - 0.31, y + 0.31, z, z + 0.27, pot)
        self.box(x - 0.17, x + 0.17, y - 0.33, y + 0.33, z + 0.22, z + 0.30, pot)
        for index, (offset, height) in enumerate(((-0.18, 0.53), (0, 0.62), (0.16, 0.49))):
            self.loft(
                rectangle(x - 0.125, x + 0.125, y + offset - 0.12, y + offset + 0.12), z + 0.29,
                rectangle(x - 0.068, x + 0.075, y + offset - 0.07, y + offset + 0.08), z + height,
                GREEN, LEAF,
            )
            if blossoms:
                color = blossoms[index % len(blossoms)]
                cy = y + offset
                self.loft(
                    rectangle(x - 0.035, x + 0.035, cy - 0.043, cy + 0.043), z + height - 0.013,
                    ((x - 0.083, cy), (x, cy - 0.084), (x + 0.083, cy), (x, cy + 0.084)),
                    z + height + 0.065, color,
                )

    def make_object(self, name, material):
        mesh = bpy.data.meshes.new(name)
        mesh.from_pydata(self.vertices, [], self.faces)
        if mesh.validate():
            raise ValueError(f"{name} required structural mesh corrections")
        mesh.materials.append(material)
        mesh.update()
        paint = mesh.color_attributes.new(name=PAINT, type="FLOAT_COLOR", domain="CORNER")
        uv = mesh.uv_layers.new(name="Masonry UV")
        palette = {code: linear_color(code) for code in set(self.colors)}
        for polygon, code in zip(mesh.polygons, self.colors, strict=True):
            finish = self.wall_finishes.get(code, PLAIN)
            for loop in polygon.loop_indices:
                paint.data[loop].color = palette[code]
                vertex = mesh.vertices[mesh.loops[loop].vertex_index]
                uv.uv[loop].vector = facade_uv(vertex.co, polygon.normal, finish)
        mesh.calc_loop_triangles()
        obj = bpy.data.objects.new(name, mesh)
        bpy.context.scene.collection.objects.link(obj)
        return obj


def coral_loft(b):
    coral, brick, rose = "AB7058", "8B5847", "A67159"
    b.wall_finishes.update({coral: BRICK, brick: BRICK, rose: ASHLAR})
    facade = -3.10
    b.box(-3.17, 3.18, -4.9, 4.9, 0, 0.32, STONE)
    b.box(facade, 3.12, -4.82, 4.82, 0.30, 2.84, brick)
    b.box(facade, 3.12, -4.82, 4.82, 2.84, 7.55, coral)
    for level in (2.78, 5.17, 7.45):
        b.box(-3.25, 3.25, -4.94, 4.94, level, level + 0.13, LIMESTONE)
    for y in (-3.19, 0, 3.19):
        b.sash(facade, y, 0.43, 2.38, 1.97, "A98366", "314740")
        if y == 0:
            b.awning(facade, y, 2.95, 2.67, "3C685F", "D3C19F")
        else:
            b.awning(facade, y, 2.60, 2.63, "4B7775", depth=0.55)
    for y in (-1.61, 1.61):
        b.planter(-3.53, y, 0, "AA6757", ("EF986F", "F5D69A"))
    for level in (3.12, 5.48):
        for y in (-3.48, -1.16, 1.16, 3.48):
            b.sash(facade, y, level, 1.30, 1.43)
    for y in (-4.61, -2.34, 0, 2.34, 4.61):
        b.box(-3.155, -3.09, y - 0.068, y + 0.068, 2.93, 7.45, rose)
    b.balcony(facade, -2.31, 3.9, 5.43)
    b.planter(-3.54, -3.85, 5.44, rose, ("E28668", "F5C789"))
    b.returns((-4.82, 4.82), -0.9, (1.04, 3.48, 5.80))
    b.returns((-4.82, 4.82), 1.45, (3.48, 5.80))

    # The setback top floor leaves an open terrace along one half of the roof.
    b.box(-2.54, 2.94, -4.77, 1.55, 7.57, 9.89, coral)
    b.box(-2.68, 3.07, -4.89, 1.67, 9.85, 10.04, LIMESTONE)
    for y in (-3.74, -1.58, 0.58):
        b.sash(-2.54, y, 8.0, 1.19, 1.37)
    b.box(-3.14, -2.90, -4.91, 4.91, 7.58, 8.09, rose)
    b.box(-3.19, -2.85, -4.96, 4.96, 8.07, 8.18, LIMESTONE)
    b.box(-2.90, 3.09, 4.71, 4.91, 7.58, 8.09, rose)
    b.box(-2.90, 3.13, 4.66, 4.96, 8.07, 8.18, LIMESTONE)
    for y in (2.54, 3.89):
        b.planter(-1.96, y, 7.57, rose)
    b.box(0.9, 1.67, -3.45, -2.68, 10.03, 10.66, brick)
    b.box(0.81, 1.76, -3.53, -2.60, 10.64, 10.81, LIMESTONE)


def mint_arcade(b):
    mint, jade, roof, arcade = "87937C", "607762", "58675D", "A39677"
    b.wall_finishes.update({mint: PLASTER, arcade: ASHLAR})
    facade = -3.04
    b.box(-3.15, 3.22, -5.02, 5.02, 0, 0.24, STONE)
    b.box(-2.53, 3.08, -4.94, 4.94, 0.22, 3.05, arcade)
    b.box(facade, 3.08, -4.94, 4.94, 2.98, 7.34, mint)
    for level in (3.03, 5.17, 7.25):
        b.box(-3.20, 3.25, -5.08, 5.08, level, level + 0.12, LIMESTONE)
    for y in (-3.26, 0, 3.26):
        b.sash(-2.53, y, 0.43, 2.25, 2.24, "AF9D7E", "3F5950")
        for offset in (-1.38, 1.38):
            column = y + offset
            b.box(-3.23, -2.52, column - 0.16, column + 0.16, 0.22, 1.71, "B7A685")
            for level in (0.24, 1.62):
                b.box(-3.33, -2.51, column - 0.22, column + 0.22, level, level + 0.11, LIMESTONE)
        for block in range(12):
            angle0, angle1 = pi * block / 12, pi * (block + 1) / 12
            outline = tuple(
                (y + radius * cos(angle), 1.69 + radius * sin(angle))
                for radius, angle in ((1.17, angle0), (1.40, angle0), (1.40, angle1), (1.17, angle1))
            )
            b.profile(-3.25, -2.51, outline, LIMESTONE if block in (2, 5, 6, 9) else "B8A583")
        b.arched_sash(facade, y, 3.31, 4.33, 0.61)
        b.sash(facade, y, 5.48, 1.18, 1.24)
    b.awning(-2.53, 0, 1.91, 2.45, "A86550", "D8BE95", depth=0.59)
    for y in (-2.26, 2.26):
        b.planter(-3.51, y, 0, jade, ("F0CB77", "F7DFAB"))
    b.balcony(facade, 0, 2.5, 3.28)
    b.planter(-3.52, 0.88, 3.29, "BC9279")
    b.returns((-4.94, 4.94), -0.72, (0.98, 3.58, 5.65))
    b.returns((-4.94, 4.94), 1.61, (3.58, 5.65))
    b.loft(rectangle(-3.36, 3.37, -5.18, 5.18), 7.34,
           rectangle(-1.73, 1.86, -3.59, 3.59), 8.48, roof, "748075")
    b.box(-1.77, 1.90, -3.64, 3.64, 8.46, 8.58, jade)
    for y in (-2.31, 2.31):
        b.box(0.30, 1.01, y - 0.33, y + 0.33, 8.54, 8.97, "A2967B")
        b.box(0.23, 1.08, y - 0.40, y + 0.40, 8.93, 9.04, LIMESTONE)


def cream_tower(b):
    cream, gold, bronze, blue = "B79970", "9A7857", "88654F", "647D74"
    b.wall_finishes.update({cream: ASHLAR, gold: ASHLAR})
    facade = -3.03
    b.slab(clipped_corners(-3.15, 3.15, -3.99, 3.99, 0.47), 0, 0.33, STONE)
    b.slab(clipped_corners(facade, 3.05, -3.88, 3.88, 0.47), 0.31, 2.71, gold)
    b.slab(clipped_corners(facade, 3.05, -3.88, 3.88, 0.47), 2.71, 9.69, cream)
    for level in (2.66, 7.34, 9.60):
        b.slab(clipped_corners(-3.17, 3.19, -4.02, 4.02, 0.50), level, level + 0.12, LIMESTONE)
    b.sash(facade, 0, 0.43, 1.74, 2.12, "B9A080", "384D58")
    for y in (-2.36, 2.36):
        b.sash(facade, y, 0.68, 1.30, 1.55)
    b.awning(facade, 0, 2.97, 2.75, "3D647C", depth=0.77)
    b.box(-3.829, -3.811, -1.485, 1.485, 2.306, 2.344, "C9A470")
    for y in (-1.71, 1.71):
        b.planter(-3.55, y, 0, "698782", ("F1C07C", "ECA091"))

    # A projecting bay and its ribs rise through the shoulders to the stepped crown.
    b.box(-3.22, -3.01, -1.16, 1.16, 2.77, 9.52, blue)
    for y in (-1.22, 1.22):
        b.box(-3.32, -3.01, y - 0.085, y + 0.085, 2.77, 9.78, LIMESTONE)
    for level in (3.09, 5.37, 7.62):
        b.sash(-3.22, 0, level, 1.48, 1.53, "BEAE8E")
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
        b.slab(clipped_corners(x0 - 0.10, x1 + 0.10, -y - 0.10, y + 0.10, 0.39), height1, height1 + 0.13, LIMESTONE)
    for y in (-1.02, 0, 1.02):
        b.box(-1.995, -1.88, y - 0.095, y + 0.095, 11.18, 12.64, LIMESTONE)
    b.sash(-1.89, -0.52, 11.32, 0.42, 0.68)
    b.sash(-1.89, 0.52, 11.32, 0.42, 0.68)


def lilac_hall(b):
    lilac, mauve, roof, canopy = "858995", "6B717B", "4D5763", "495E77"
    b.wall_finishes.update({lilac: PLASTER, mauve: PLASTER})
    facade = -3.07
    b.box(-3.16, 3.20, -4.27, 3.66, 0, 0.31, STONE)
    b.box(facade, 3.09, -4.15, 3.54, 0.29, 7.23, lilac)
    b.box(-2.73, 2.98, 3.54, 5.12, 0, 5.38, mauve)
    b.box(-2.86, 3.05, 3.50, 5.25, 5.27, 5.51, LIMESTONE)
    b.box(-2.73, 2.98, 3.53, 4.96, 5.50, 5.85, mauve)
    for level in (2.49, 4.74):
        b.box(-3.17, 3.20, -4.21, 3.60, level, level + 0.12, LIMESTONE)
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
    b.box(-3.89, -3.84, -3.96, 3.34, 2.285, 2.425, canopy)
    b.box(-3.908, -3.882, -3.945, 3.325, 2.36, 2.407, "C9B78D")
    for y in (-3.77, -1.81, 1.00, 3.15):
        b.box(-3.84, -3.72, y - 0.062, y + 0.062, 0.20, 2.30, LIMESTONE)
    for y in (-3.32, 2.69):
        b.planter(-3.61, y, 0, "A26B70", ("D783A4", "F0C1B6"))

    # The main ridge runs into the lot so the triangular gable reads from the road.
    ridge = -0.305
    b.profile(facade, 3.08, ((-4.15, 7.23), (3.54, 7.23), (3.54, 7.42),
                             (ridge, 10.43), (-4.15, 7.42)), lilac)
    for left, bottom, right, top in ((-4.46, 7.17, ridge, 10.39), (ridge, 10.39, 3.85, 7.17)):
        b.profile(-3.36, 3.34, ((left, bottom), (right, top), (right, top + 0.16), (left, bottom + 0.16)), roof)
        b.profile(-3.405, -3.35, ((left, bottom), (right, top), (right, top + 0.064), (left, bottom + 0.064)), LIMESTONE)
    b.box(-3.37, 3.35, -0.41, -0.20, 10.42, 10.60, roof)
    b.arched_sash(facade, ridge, 7.63, 8.46, 0.68)
    for y in (-1.77, 1.17):
        b.sash(facade, y, 7.75, 0.50, 0.66)
    b.returns((-4.15,), -0.81, (0.94, 3.11, 5.45))
    b.returns((-4.15,), 1.48, (3.11, 5.45))
    b.returns((3.54,), -0.81, (5.99,))
    b.returns((5.12,), -0.81, (0.94, 3.11))
    b.box(1.24, 2.02, -2.40, -1.65, 8.55, 9.94, mauve)
    b.box(1.17, 2.09, -2.47, -1.58, 9.89, 10.06, LIMESTONE)


def facade_material():
    material = bpy.data.materials.new("City masonry and painted trim")
    material.use_backface_culling = True
    nodes = material.node_tree.nodes
    paint = nodes.new("ShaderNodeVertexColor")
    paint.layer_name = PAINT
    paint.location = (-360, 180)
    texture = nodes.new("ShaderNodeTexImage")
    texture.image = facade_atlas()
    texture.location = (-360, -60)
    texture.extension = "EXTEND"
    mix = nodes.new("ShaderNodeMix")
    mix.data_type = "RGBA"
    mix.blend_type = "MULTIPLY"
    mix.inputs["Factor"].default_value = 1.0
    mix.location = (-50, 180)
    shader = nodes.get("Principled BSDF")
    shader.location = (155, 180)
    shader.inputs["Roughness"].default_value = 0.90
    shader.inputs["Metallic"].default_value = 0.0
    a, b = [socket for socket in mix.inputs if socket.type == "RGBA"]
    links = material.node_tree.links
    links.new(paint.outputs["Color"], a)
    links.new(texture.outputs["Color"], b)
    links.new(next(socket for socket in mix.outputs if socket.type == "RGBA"), shader.inputs["Base Color"])
    return material


def export(obj, destination):
    for other in bpy.context.selected_objects:
        other.select_set(False)
    obj.select_set(True)
    bpy.context.view_layer.objects.active = obj
    result = bpy.ops.export_scene.gltf(
        filepath=str(destination), export_format="GLB", use_selection=True,
        export_yup=True, export_animations=False, export_materials="EXPORT",
        export_vertex_color="MATERIAL",
    )
    obj.select_set(False)
    if "FINISHED" not in result:
        raise RuntimeError(f"Could not export {destination.name}")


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
    designs = (
        ("coral_loft", coral_loft), ("mint_arcade", mint_arcade),
        ("cream_tower", cream_tower), ("lilac_hall", lilac_hall),
    )
    with TemporaryDirectory(prefix="city-buildings-", dir=BLEND_PATH.parent) as directory:
        staging = Path(directory)
        for index, (name, design) in enumerate(designs):
            building = Building()
            design(building)
            dimensions = tuple(zip(*building.vertices, strict=True))
            bounds = [(min(axis), max(axis)) for axis in dimensions]
            if not (-4 <= bounds[0][0] <= bounds[0][1] <= 4 and -5.7 <= bounds[1][0] <= bounds[1][1] <= 5.7
                    and bounds[2][0] == 0 and 7.5 <= bounds[2][1] <= 13):
                raise ValueError(f"{name} exceeds the city lot: {bounds}")
            obj = building.make_object(name.replace("_", " ").title(), material)
            export(obj, staging / f"{name}.glb")
            obj.location.y = (index - 1.5) * 12.0
            print(f"{name}: {len(obj.data.loop_triangles)} triangles, Blender bounds {bounds}")

        set_editor_view()
        bpy.ops.wm.save_as_mainfile(filepath=str(staging / BLEND_PATH.name))
        for name, _ in designs:
            (staging / f"{name}.glb").replace(MODELS / f"{name}.glb")
        (staging / BLEND_PATH.name).replace(BLEND_PATH)


if __name__ == "__main__":
    main()
