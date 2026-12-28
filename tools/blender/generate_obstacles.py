"""Build RushRunner's three Phase D1 stylized low-poly obstacle GLBs with Blender.

Run with:
  /Applications/Blender.app/Contents/MacOS/Blender --background --factory-startup \\
      --python-exit-code 1 --python tools/blender/generate_obstacles.py

Blender uses Z up and -Y toward the chase camera; glTF exports +Y up and +Z toward
the chase camera (x, y, z) -> (x, z, -y).
"""

from math import cos, pi, sin, sqrt
from pathlib import Path
from tempfile import TemporaryDirectory

import bpy
from mathutils import Quaternion, Vector


PROJECT_ROOT = Path(__file__).resolve().parents[2]
SOURCE = PROJECT_ROOT / "art/blender/obstacles.blend"
MODELS = PROJECT_ROOT / "app/src/main/assets/models/obstacles"
COLOR_LAYER = "Obstacle Colors"
MATERIAL_NAME = "City Obstacles"

# Palette aligned with generate_runner.py, generate_road.py, and generate_city_streetscape.py.
CORAL = "FF6922"
OCHRE = "D64112"
AMBER = "FFBD43"
AMBER_LIGHT = "FFE082"
CREAM = "FFF0CD"
NAVY = "233340"
STEEL_DARK = "2B3F4C"
CONCRETE_DARK = "283845"
CONCRETE = "4B5E6D"
CONCRETE_LIGHT = "677C8C"
TEAL = "426668"
DARK_TEAL = "335759"
TRIM = "71928C"


def linear_color(code):
    channels = (channel / 255.0 for channel in bytes.fromhex(code))
    return tuple(c / 12.92 if c <= 0.04045 else ((c + 0.055) / 1.055) ** 2.4 for c in channels) + (1.0,)


def clip_polygon(poly, a, b, c):
    """Clip a 2D polygon to the half-plane a*u + b*v + c >= 0."""
    if not poly:
        return []
    out = []
    eps = 1e-9
    count = len(poly)
    for i in range(count):
        p0 = poly[i]
        p1 = poly[(i + 1) % count]
        d0 = a * p0[0] + b * p0[1] + c
        d1 = a * p1[0] + b * p1[1] + c
        in0 = d0 >= -eps
        in1 = d1 >= -eps
        if in0:
            out.append(p0)
        if in0 != in1:
            t = d0 / (d0 - d1)
            out.append((p0[0] + t * (p1[0] - p0[0]), p0[1] + t * (p1[1] - p0[1])))
    cleaned = []
    for p in out:
        if not cleaned or (p[0] - cleaned[-1][0]) ** 2 + (p[1] - cleaned[-1][1]) ** 2 > 1e-12:
            cleaned.append(p)
    if len(cleaned) >= 2 and (cleaned[0][0] - cleaned[-1][0]) ** 2 + (cleaned[0][1] - cleaned[-1][1]) ** 2 <= 1e-12:
        cleaned.pop()
    return cleaned if len(cleaned) >= 3 else []


def poly_area_2d(poly):
    total = 0.0
    for i in range(len(poly)):
        u0, v0 = poly[i]
        u1, v1 = poly[(i + 1) % len(poly)]
        total += u0 * v1 - u1 * v0
    return 0.5 * total


def ensure_ccw(poly):
    return poly if poly_area_2d(poly) >= 0.0 else list(reversed(poly))


def band_slices(rect, a, b, step, phase=0.0):
    """Slice a 2D convex polygon into ordered strips along a*u + b*v."""
    values = [a * u + b * v for u, v in rect]
    lo, hi = min(values), max(values)
    first = int((lo - phase) // step) - 1
    last = int((hi - phase) // step) + 2
    slices = []
    for idx in range(first, last):
        s0 = phase + idx * step
        s1 = s0 + step
        poly = clip_polygon(rect, a, b, -s0)
        poly = clip_polygon(poly, -a, -b, s1)
        if poly and abs(poly_area_2d(poly)) > 1e-6:
            slices.append((idx, ensure_ccw(poly)))
    return slices


def stripe_rect(u0, u1, v0, v1):
    return [(u0, v0), (u1, v0), (u1, v1), (u0, v1)]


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

    def box_bounds(self, x0, x1, y0, y1, z0, z1, color):
        """An axis-aligned box covering [x0, x1] x [y0, y1] x [z0, z1]."""
        if not (x0 < x1 and y0 < y1 and z0 < z1):
            raise ValueError(f"Degenerate box in {self.name}: {(x0, x1, y0, y1, z0, z1)}")
        outline = ((x0, y0), (x1, y0), (x1, y1), (x0, y1))
        self.rings([[(a, b, level) for a, b in outline] for level in (z0, z1)], color)

    def sloped_box(self, x0, x1, y_bot0, y_bot1, y_top0, y_top1, z0, z1, color):
        """A box whose Y span varies linearly from z0 to z1."""
        bottom = [(x0, y_bot0, z0), (x1, y_bot0, z0), (x1, y_bot1, z0), (x0, y_bot1, z0)]
        top = [(x0, y_top0, z1), (x1, y_top0, z1), (x1, y_top1, z1), (x0, y_top1, z1)]
        self.rings([bottom, top], color)

    def lathe(self, x, y, profile, color, sides=8, smooth=False):
        angles = tuple((i + 0.5) * 2 * pi / sides for i in range(sides))
        self.rings([[(x + radius * cos(a), y + radius * sin(a), z) for a in angles]
                    for z, radius in profile], color, smooth)

    def lathe_colors(self, x, y, profile, ring_colors, bottom_color=None, top_color=None, sides=8, smooth=False):
        angles = tuple((i + 0.5) * 2 * pi / sides for i in range(sides))
        rings = [[(x + radius * cos(a), y + radius * sin(a), z) for a in angles]
                 for z, radius in profile]
        faces = [tuple(reversed(range(sides)))]
        colors = [bottom_color or ring_colors[0]]
        smooth_flags = [False]
        for ring in range(len(rings) - 1):
            lower, upper = ring * sides, (ring + 1) * sides
            for i in range(sides):
                j = (i + 1) % sides
                faces.append((lower + i, lower + j, upper + j, upper + i))
                colors.append(ring_colors[ring])
                smooth_flags.append(smooth)
        faces.append(tuple(range((len(rings) - 1) * sides, len(rings) * sides)))
        colors.append(top_color or ring_colors[-1])
        smooth_flags.append(False)
        self.add([v for r in rings for v in r], faces, colors, smooth_flags)

    def face_xz(self, y, poly_ccw, outward_y, color):
        """Emit a planar polygon on constant Y with outward normal (0, outward_y, 0)."""
        poly = ensure_ccw(poly_ccw)
        ordered = poly if outward_y < 0 else list(reversed(poly))
        verts = [(u, y, v) for u, v in ordered]
        tris = [(0, i, i + 1) for i in range(1, len(verts) - 1)]
        # Sanity check outward normal direction.
        p0, p1, p2 = Vector(verts[0]), Vector(verts[1]), Vector(verts[2])
        n = (p1 - p0).cross(p2 - p0)
        if n.y * outward_y <= 0:
            raise ValueError(f"Inverted XZ face normal in {self.name}: {n}")
        self.add(verts, tris, color, smooth=False)

    def face_xy(self, z, poly_ccw, outward_z, color):
        """Emit a planar polygon on constant Z with outward normal (0, 0, outward_z)."""
        poly = ensure_ccw(poly_ccw)
        ordered = poly if outward_z > 0 else list(reversed(poly))
        verts = [(u, v, z) for u, v in ordered]
        tris = [(0, i, i + 1) for i in range(1, len(verts) - 1)]
        p0, p1, p2 = Vector(verts[0]), Vector(verts[1]), Vector(verts[2])
        n = (p1 - p0).cross(p2 - p0)
        if n.z * outward_z <= 0:
            raise ValueError(f"Inverted XY face normal in {self.name}: {n}")
        self.add(verts, tris, color, smooth=False)

    def face_yz(self, x, poly_ccw, outward_x, color):
        """Emit a planar polygon on constant X with outward normal (outward_x, 0, 0)."""
        # In (y, z), CCW gives +X outward normal.
        poly = ensure_ccw(poly_ccw)
        ordered = poly if outward_x > 0 else list(reversed(poly))
        verts = [(x, u, v) for u, v in ordered]
        tris = [(0, i, i + 1) for i in range(1, len(verts) - 1)]
        p0, p1, p2 = Vector(verts[0]), Vector(verts[1]), Vector(verts[2])
        n = (p1 - p0).cross(p2 - p0)
        if n.x * outward_x <= 0:
            raise ValueError(f"Inverted YZ face normal in {self.name}: {n}")
        self.add(verts, tris, color, smooth=False)


def add_diagonal_box_faces(part, x0, x1, y0, y1, z0, z1, side_color, top_color, bottom_color,
                           stripe_colors, slope_a, slope_b, step, phase=0.0, mirror_v=False,
                           stripe_top=False, stripe_bottom=False, bottom_colors=None, bottom_step=None):
    """Add a closed box whose -Y/+Y faces carry crisp clipped diagonal/chevron stripes."""
    rect_xz = stripe_rect(x0, x1, z0, z1)
    # Build front (-Y) and back (+Y) striped faces.
    if mirror_v:
        half_rects = [
            (-1.0, stripe_rect(x0, 0.0, z0, z1)),
            (1.0, stripe_rect(0.0, x1, z0, z1)),
        ]
    else:
        half_rects = [(1.0, rect_xz)]

    for sign, rect in half_rects:
        for idx, poly in band_slices(rect, sign * slope_a, slope_b, step, phase):
            color = stripe_colors[idx % len(stripe_colors)]
            part.face_xz(y0, poly, -1.0, color)
            part.face_xz(y1, poly, 1.0, color)

    # Top face (+Z)
    if stripe_top:
        rect_xy = stripe_rect(x0, x1, y0, y1)
        for idx, poly in band_slices(rect_xy, slope_a, 0.0, step, phase):
            part.face_xy(z1, poly, 1.0, stripe_colors[idx % len(stripe_colors)])
    else:
        part.face_xy(z1, stripe_rect(x0, x1, y0, y1), 1.0, top_color)

    # Bottom face (-Z)
    if stripe_bottom:
        rect_xy = stripe_rect(x0, x1, y0, y1)
        b_cols = bottom_colors or stripe_colors
        b_step = bottom_step or step
        for idx, poly in band_slices(rect_xy, 1.0, 0.0, b_step, x0):
            part.face_xy(z0, poly, -1.0, b_cols[idx % len(b_cols)])
    else:
        part.face_xy(z0, stripe_rect(x0, x1, y0, y1), -1.0, bottom_color)

    # Left (-X) and right (+X) ends
    rect_yz = stripe_rect(y0, y1, z0, z1)
    part.face_yz(x0, rect_yz, -1.0, side_color)
    part.face_yz(x1, rect_yz, 1.0, side_color)


def blocker_parts():
    """Full-height construction barrier wall.
    GLB bounds: X in [-1.05, +1.05], Y in [0.00, 2.40], Z in [-0.40, +0.40].
    """
    plinth = Part("Barrier concrete plinth")
    frame = Part("Barrier steel frame")
    panel = Part("Barrier hazard panel")
    beacons = Part("Barrier warning beacons")

    # Stepped concrete plinth defining the full footprint [-1.05, +1.05] x [-0.40, +0.40].
    plinth_rings = [
        [(-1.05, -0.40, 0.00), (1.05, -0.40, 0.00), (1.05, 0.40, 0.00), (-1.05, 0.40, 0.00)],
        [(-1.05, -0.40, 0.06), (1.05, -0.40, 0.06), (1.05, 0.40, 0.06), (-1.05, 0.40, 0.06)],
        [(-1.05, -0.40, 0.16), (1.05, -0.40, 0.16), (1.05, 0.40, 0.16), (-1.05, 0.40, 0.16)],
        [(-0.99, -0.33, 0.28), (0.99, -0.33, 0.28), (0.99, 0.33, 0.28), (-0.99, 0.33, 0.28)],
        [(-0.99, -0.33, 0.34), (0.99, -0.33, 0.34), (0.99, 0.33, 0.34), (-0.99, 0.33, 0.34)],
    ]
    # Build plinth with grounded dark foot, slate body, beveled shoulder, and crisp collar.
    width = 4
    faces = [tuple(reversed(range(width)))]
    colors = [CONCRETE_DARK]
    ring_cols = (CONCRETE_DARK, CONCRETE, CONCRETE_LIGHT, TRIM)
    for ring in range(len(plinth_rings) - 1):
        lower, upper = ring * width, (ring + 1) * width
        for i in range(width):
            j = (i + 1) % width
            faces.append((lower + i, lower + j, upper + j, upper + i))
            colors.append(ring_cols[ring])
    faces.append(tuple(range((len(plinth_rings) - 1) * width, len(plinth_rings) * width)))
    colors.append(CONCRETE_LIGHT)
    plinth.add([v for r in plinth_rings for v in r], faces, colors, smooth=False)

    # Heavy left & right steel upright posts, bottom sill, and top cap rail.
    for side in (-1.0, 1.0):
        x0, x1 = (side * 0.87, side * 1.01) if side > 0 else (side * 1.01, side * 0.87)
        frame.box_bounds(x0, x1, -0.30, 0.30, 0.34, 2.14, STEEL_DARK)
        # Subtle steel mounting collar bands on outer posts
        bx0, bx1 = (side * 0.86, side * 1.02) if side > 0 else (side * 1.02, side * 0.86)
        frame.box_bounds(bx0, bx1, -0.315, 0.315, 0.42, 0.48, TRIM)
        frame.box_bounds(bx0, bx1, -0.315, 0.315, 1.24, 1.30, TRIM)

    # Lower sill rail and top heavy cap beam.
    frame.box_bounds(-0.87, 0.87, -0.28, 0.28, 0.34, 0.44, NAVY)
    frame.box_bounds(-1.02, 1.02, -0.31, 0.31, 2.14, 2.24, STEEL_DARK)
    # Slim bright cream/ochre crown warning trim along front/back upper rim edge
    frame.box_bounds(-0.98, 0.98, -0.32, 0.32, 2.10, 2.14, OCHRE)

    # Unbroken bold diagonal /// construction barrier panel (reads clearly as solid/unjumpable).
    add_diagonal_box_faces(
        panel,
        x0=-0.87, x1=0.87,
        y0=-0.24, y1=0.24,
        z0=0.44, z1=2.10,
        side_color=NAVY,
        top_color=NAVY,
        bottom_color=NAVY,
        stripe_colors=(CORAL, CREAM),
        slope_a=1.0,
        slope_b=-0.62,
        step=0.34,
        phase=0.05,
        mirror_v=False,
    )

    # Two slim amber warning beacons reaching exactly z = 2.40.
    for x in (-0.64, 0.64):
        beacons.lathe_colors(
            x, 0.0,
            profile=((2.24, 0.102), (2.29, 0.088), (2.37, 0.084), (2.40, 0.050)),
            ring_colors=(NAVY, AMBER, AMBER_LIGHT),
            bottom_color=NAVY,
            top_color=AMBER_LIGHT,
            sides=8,
            smooth=False,
        )

    return [plinth, frame, panel, beacons]


def hurdle_parts():
    """Low street/track sawhorse hurdle.
    GLB bounds: X in [-1.05, +1.05], Y in [0.00, 0.85], Z in [-0.18, +0.18].
    """
    legs = Part("Hurdle A-frame legs")
    bar = Part("Hurdle jump bar")
    caps = Part("Hurdle bar end caps and clamps")

    for side in (-1.0, 1.0):
        xc = side * 0.78
        # Ground skid at exact z = 0.00, full depth y in [-0.18, +0.18].
        skid_rings = [
            [(xc - 0.055, -0.18, 0.00), (xc + 0.055, -0.18, 0.00), (xc + 0.055, 0.18, 0.00), (xc - 0.055, 0.18, 0.00)],
            [(xc - 0.055, -0.18, 0.042), (xc + 0.055, -0.18, 0.042), (xc + 0.055, 0.18, 0.042), (xc - 0.055, 0.18, 0.042)],
            [(xc - 0.046, -0.16, 0.072), (xc + 0.046, -0.16, 0.072), (xc + 0.046, 0.16, 0.072), (xc - 0.046, 0.16, 0.072)],
        ]
        width = 4
        faces = [tuple(reversed(range(width)))]
        colors = [NAVY]
        for ring, col in enumerate((NAVY, TRIM)):
            lower, upper = ring * width, (ring + 1) * width
            for i in range(width):
                j = (i + 1) % width
                faces.append((lower + i, lower + j, upper + j, upper + i))
                colors.append(col)
        faces.append(tuple(range((len(skid_rings) - 1) * width, len(skid_rings) * width)))
        colors.append(TRIM)
        legs.add([v for r in skid_rings for v in r], faces, colors, smooth=False)

        # Two angled A-frame struts converging smoothly toward the crossbar clamp.
        legs.sloped_box(xc - 0.036, xc + 0.036, -0.145, -0.095, -0.062, -0.015, 0.07, 0.56, TEAL)
        legs.sloped_box(xc - 0.036, xc + 0.036, 0.095, 0.145, 0.015, 0.062, 0.07, 0.56, TEAL)
        # Side brace keeping the A-frame rigid without obstructing the central jump gap.
        legs.box_bounds(xc - 0.024, xc + 0.024, -0.105, 0.105, 0.24, 0.28, TRIM)

        # Dark-slate saddle clamp wrapping underside of the jump bar.
        caps.box_bounds(xc - 0.048, xc + 0.048, -0.076, 0.076, 0.535, 0.625, DARK_TEAL)

    # Crisp horizontal striped jump bar spanning x in [-1.01, +1.01], z in [0.56, 0.85].
    add_diagonal_box_faces(
        bar,
        x0=-1.01, x1=1.01,
        y0=-0.056, y1=0.056,
        z0=0.56, z1=0.85,
        side_color=STEEL_DARK,
        top_color=CORAL,
        bottom_color=OCHRE,
        stripe_colors=(CORAL, CREAM),
        slope_a=1.0,
        slope_b=-0.45,
        step=0.29,
        phase=-0.02,
        mirror_v=False,
        stripe_top=True,
    )

    # Compact molded outer end caps bringing total X span to exact [-1.05, +1.05] and height to 0.85.
    caps.box_bounds(-1.05, -1.01, -0.066, 0.066, 0.56, 0.85, STEEL_DARK)
    caps.box_bounds(1.01, 1.05, -0.066, 0.066, 0.56, 0.85, STEEL_DARK)

    return [legs, bar, caps]


def overhead_bar_parts():
    """Tall gantry arch with suspended overhead warning beam.
    GLB outer bounds: X in [-1.24, +1.24], Y in [0.00, 2.42], Z in [-0.22, +0.22].
    Beam bounds:      X in [-1.05, +1.05], Y in [1.38, 2.30], Z in [-0.22, +0.22].
    Slide corridor:   |X| <= 1.00 strictly clear below Y = 1.38.
    """
    bases = Part("Gantry base plates")
    legs = Part("Gantry vertical legs")
    brackets = Part("Gantry corner brackets")
    beam = Part("Overhead warning beam")

    for side in (-1.0, 1.0):
        bx0, bx1 = (side * 1.04, side * 1.24) if side > 0 else (side * 1.24, side * 1.04)
        # Beveled compact ground base plates at exact z = 0.00..0.06, y in [-0.22, +0.22].
        base_rings = [
            [(bx0, -0.22, 0.00), (bx1, -0.22, 0.00), (bx1, 0.22, 0.00), (bx0, 0.22, 0.00)],
            [(bx0, -0.22, 0.038), (bx1, -0.22, 0.038), (bx1, 0.22, 0.038), (bx0, 0.22, 0.038)],
            [(bx0 + (0.01 if side < 0 else 0.01), -0.20, 0.06),
             (bx1 - 0.01, -0.20, 0.06),
             (bx1 - 0.01, 0.20, 0.06),
             (bx0 + 0.01, 0.20, 0.06)],
        ]
        width = 4
        faces = [tuple(reversed(range(width)))]
        colors = [NAVY]
        for ring, col in enumerate((NAVY, CONCRETE)):
            lower, upper = ring * width, (ring + 1) * width
            for i in range(width):
                j = (i + 1) % width
                faces.append((lower + i, lower + j, upper + j, upper + i))
                colors.append(col)
        faces.append(tuple(range((len(base_rings) - 1) * width, len(base_rings) * width)))
        colors.append(CONCRETE_LIGHT)
        bases.add([v for r in base_rings for v in r], faces, colors, smooth=False)

        # Slim vertical gantry legs strictly at |x| in [1.06, 1.24], y in [-0.18, +0.18], z in [0.06, 2.42].
        lx0, lx1 = (side * 1.06, side * 1.24) if side > 0 else (side * 1.24, side * 1.06)
        legs.box_bounds(lx0, lx1, -0.18, 0.18, 0.06, 0.14, CONCRETE)
        legs.box_bounds(lx0, lx1, -0.18, 0.18, 0.14, 0.80, STEEL_DARK)
        # Waist-height amber scale band helps depth & arch readability.
        legs.box_bounds(lx0, lx1, -0.18, 0.18, 0.80, 0.94, AMBER)
        legs.box_bounds(lx0, lx1, -0.18, 0.18, 0.94, 2.34, STEEL_DARK)
        legs.box_bounds(lx0, lx1, -0.18, 0.18, 2.34, 2.42, TRIM)

        # Mounting brackets bridging the beam ends (|x| = 1.05) into the inner gantry post faces (|x| = 1.06).
        # Positioned well above the 1.38 m slide clearance line and outside |x| <= 1.00.
        kx0, kx1 = (side * 1.045, side * 1.07) if side > 0 else (side * 1.07, side * 1.045)
        brackets.box_bounds(kx0, kx1, -0.15, 0.15, 1.56, 1.72, TRIM)
        brackets.box_bounds(kx0, kx1, -0.16, 0.16, 2.08, 2.30, TRIM)

    # Lower crisp clearance edge strip at exact z = 1.38..1.47 (symmetric amber & navy ticks).
    tick_count = 9
    tick_w = 2.10 / tick_count
    for i in range(tick_count):
        tx0 = -1.05 + i * tick_w
        tx1 = tx0 + tick_w
        color = AMBER if i % 2 == 0 else NAVY
        beam.face_xz(0.22, stripe_rect(tx0, tx1, 1.38, 1.47), 1.0, color)
        beam.face_xz(-0.22, stripe_rect(tx0, tx1, 1.38, 1.47), -1.0, color)
        beam.face_xy(1.38, stripe_rect(tx0, tx1, -0.22, 0.22), -1.0, color)
    beam.face_yz(-1.05, stripe_rect(-0.22, 0.22, 1.38, 1.47), -1.0, NAVY)
    beam.face_yz(1.05, stripe_rect(-0.22, 0.22, 1.38, 1.47), 1.0, NAVY)

    # Main downward-V chevron warning fascia (z = 1.47..2.19) directing attention straight under the beam.
    # For x > 0: x - 0.58 * z = const -> z rises as x increases => bold 'V' pointing down.
    # For x < 0: -x - 0.58 * z = const -> symmetric mirror.
    rect_left = stripe_rect(-1.05, 0.0, 1.47, 2.19)
    rect_right = stripe_rect(0.0, 1.05, 1.47, 2.19)
    for sign, rect in ((-1.0, rect_left), (1.0, rect_right)):
        for idx, poly in band_slices(rect, sign * 1.0, -0.58, 0.26, phase=-1.04):
            color = AMBER if idx % 2 == 0 else NAVY
            beam.face_xz(-0.22, poly, -1.0, color)
            beam.face_xz(0.22, poly, 1.0, color)
    beam.face_yz(-1.05, stripe_rect(-0.22, 0.22, 1.47, 2.19), -1.0, STEEL_DARK)
    beam.face_yz(1.05, stripe_rect(-0.22, 0.22, 1.47, 2.19), 1.0, STEEL_DARK)

    # Coral-orange top fascia header cap bringing the beam to exact z = 2.30.
    beam.box_bounds(-1.05, 1.05, -0.22, 0.22, 2.19, 2.30, CORAL)

    return [bases, legs, brackets, beam]


# --- Car palette (stylized urban sport sedan & slate-teal compact SUV) ---
TIRE = "181C24"
RIM = "CBD5DD"
RIM_DARK = "3A4350"
CHARCOAL = "252C36"
CLAD_DARK = "222933"
WELL_DARK = "14181F"
GRILLE_DARK = "181E26"
CHROME = "AAB6C2"
SKID_SILVER = "8B9BA8"
HEADLIGHT = "FFF6CC"
TAILLIGHT = "F02C2C"
AMBER_MARKER = "FFB830"
PLATE = "EAEFF2"

SEDAN_DARK = "B83328"
SEDAN_MID = "D94436"
SEDAN_LIGHT = "E65D4C"
SEDAN_GLASS_DARK = "1F3042"
SEDAN_GLASS_MID = "2E445A"
SEDAN_GLASS_REFLECT = "5E7C94"

SUV_DARK = "255370"
SUV_MID = "316B8A"
SUV_LIGHT = "4784A3"
SUV_GLASS_DARK = "1B2A38"
SUV_GLASS_MID = "2A3E52"
SUV_GLASS_REFLECT = "5B7A91"


def quad_out(part, p0, p1, p2, p3, outward_hint, color, smooth=False):
    """Emit a quad oriented so its normal agrees with outward_hint."""
    v0, v1, v2 = Vector(p0), Vector(p1), Vector(p2)
    n = (v1 - v0).cross(v2 - v0)
    if n.length_squared < 1e-12:
        return
    if n.dot(Vector(outward_hint)) >= 0.0:
        part.add([p0, p1, p2, p3], [(0, 1, 2, 3)], color, smooth=smooth)
    else:
        part.add([p0, p3, p2, p1], [(0, 1, 2, 3)], color, smooth=smooth)


def tri_out(part, p0, p1, p2, outward_hint, color, smooth=False):
    v0, v1, v2 = Vector(p0), Vector(p1), Vector(p2)
    n = (v1 - v0).cross(v2 - v0)
    if n.length_squared < 1e-12:
        return
    if n.dot(Vector(outward_hint)) >= 0.0:
        part.add([p0, p1, p2], [(0, 1, 2)], color, smooth=smooth)
    else:
        part.add([p0, p2, p1], [(0, 1, 2)], color, smooth=smooth)


def lerp(a, b, t):
    return a + (b - a) * t


def eval_curve(pts, y):
    if y <= pts[0][0]:
        return pts[0][1]
    for i in range(len(pts) - 1):
        y0, v0 = pts[i]
        y1, v1 = pts[i + 1]
        if y <= y1:
            t = (y - y0) / (y1 - y0) if y1 > y0 else 0.0
            return lerp(v0, v1, t)
    return pts[-1][1]


def add_plate_on_y(part, x0, x1, y_face, z0, z1, out_y, color):
    """Emit a crisp single outward-facing quad (saves wasted interior box tris)."""
    if out_y < 0:
        quad_out(part, (x0, y_face, z0), (x1, y_face, z0), (x1, y_face, z1), (x0, y_face, z1), (0.0, -1.0, 0.0), color, False)
    else:
        quad_out(part, (x1, y_face, z0), (x0, y_face, z0), (x0, y_face, z1), (x1, y_face, z1), (0.0, 1.0, 0.0), color, False)


def add_cap_box(part, x0, x1, y0, y1, z0, z1, color, skip_face=None):
    """Lightweight box omitting one hidden back face (e.g. 'y_pos' or 'y_neg')."""
    if skip_face != "y_neg":
        quad_out(part, (x0, y0, z0), (x1, y0, z0), (x1, y0, z1), (x0, y0, z1), (0.0, -1.0, 0.0), color, False)
    if skip_face != "y_pos":
        quad_out(part, (x1, y1, z0), (x0, y1, z0), (x0, y1, z1), (x1, y1, z1), (0.0, 1.0, 0.0), color, False)
    if skip_face != "x_neg":
        quad_out(part, (x0, y1, z0), (x0, y0, z0), (x0, y0, z1), (x0, y1, z1), (-1.0, 0.0, 0.0), color, False)
    if skip_face != "x_pos":
        quad_out(part, (x1, y0, z0), (x1, y1, z0), (x1, y1, z1), (x1, y0, z1), (1.0, 0.0, 0.0), color, False)
    quad_out(part, (x0, y0, z1), (x1, y0, z1), (x1, y1, z1), (x0, y1, z1), (0.0, 0.0, 1.0), color, False)
    quad_out(part, (x0, y1, z0), (x1, y1, z0), (x1, y0, z0), (x0, y0, z0), (0.0, 0.0, -1.0), color, False)


def add_wheel(part, side, yc, radius, width, x_outer, rim_ratio=0.62, sides=12):
    """12-sided grounded rubber tire resting flat at z=0 with 6-spoke recessed alloy rim."""
    angle_offset = pi / sides  # flat bottom contact chord at exact z=0
    z_c = radius * cos(angle_offset)
    x_in = x_outer - width
    if side < 0:
        x_face = -x_outer
        x_dish = -x_outer + 0.036
        x_back = -x_in
        out_n = (-1.0, 0.0, 0.0)
    else:
        x_face = x_outer
        x_dish = x_outer - 0.036
        x_back = x_in
        out_n = (1.0, 0.0, 0.0)

    rim_r = radius * rim_ratio
    angles = [angle_offset + i * 2.0 * pi / sides for i in range(sides)]
    ring_outer_f = [(x_face, yc + radius * cos(a), z_c + radius * sin(a)) for a in angles]
    ring_outer_b = [(x_back, yc + radius * cos(a), z_c + radius * sin(a)) for a in angles]
    ring_rim = [(x_dish, yc + rim_r * cos(a), z_c + rim_r * sin(a)) for a in angles]
    hub_center = (x_dish + side * 0.018, yc, z_c)

    for i in range(sides):
        j = (i + 1) % sides
        mid_a = 0.5 * (angles[i] + angles[j]) if j > i else angles[i] + pi / sides
        rad_n = (0.0, cos(mid_a), sin(mid_a))
        # Smooth rubber tread
        quad_out(part, ring_outer_b[i], ring_outer_b[j], ring_outer_f[j], ring_outer_f[i], rad_n, TIRE, smooth=True)
        # Beveled outer rubber sidewall down to recessed alloy rim
        quad_out(part, ring_outer_f[i], ring_outer_f[j], ring_rim[j], ring_rim[i], out_n, TIRE, smooth=False)
        # 6-spoke recessed alloy face alternating silver spoke / dark wheel cutout
        spoke_col = RIM if i % 2 == 0 else RIM_DARK
        tri_out(part, ring_rim[i], ring_rim[j], hub_center, out_n, spoke_col, smooth=False)

    # Single n-gon inner tire backing cap (10 tris instead of 12 separate tris, zero waste)
    inner_ordered = ring_outer_b if side > 0 else list(reversed(ring_outer_b))
    p0, p1, p2 = Vector(inner_ordered[0]), Vector(inner_ordered[1]), Vector(inner_ordered[2])
    if (p1 - p0).cross(p2 - p0).dot(Vector((-out_n[0], 0.0, 0.0))) < 0.0:
        inner_ordered = list(reversed(inner_ordered))
    part.add(inner_ordered, [tuple(range(sides))], WELL_DARK, smooth=False)


def add_sculpted_side_with_arches(
    body, well, side, ys_fore, ys_mid, ys_aft,
    fy, f_zc, r_arch, ry, r_zc,
    x_low_fn, x_mid_fn, x_belt_fn, z_low_fn, z_mid_fn, z_belt_fn,
    x_well_in, color_low, color_mid, flare_color=None, flare_thick=0.0, clad_rocker_z=None,
):
    """Build one sculpted car side with real semicircular wheel-arch cutouts and dark wells."""
    out_x = (side, 0.0, 0.0)

    def build_skirt_span(ys):
        for y0, y1 in zip(ys, ys[1:]):
            z0l, z1l = z_low_fn(y0), z_low_fn(y1)
            z0m, z1m = z_mid_fn(y0), z_mid_fn(y1)
            x0l, x1l = side * x_low_fn(y0), side * x_low_fn(y1)
            x0m, x1m = side * x_mid_fn(y0), side * x_mid_fn(y1)
            if clad_rocker_z is not None and z0l < clad_rocker_z and z1l < clad_rocker_z:
                z0c, z1c = min(clad_rocker_z, z0m), min(clad_rocker_z, z1m)
                t0 = (z0c - z0l) / max(1e-6, z0m - z0l)
                t1 = (z1c - z1l) / max(1e-6, z1m - z1l)
                x0c = lerp(x0l, x0m, t0)
                x1c = lerp(x1l, x1m, t1)
                quad_out(body, (x0l, y0, z0l), (x1l, y1, z1l), (x1c, y1, z1c), (x0c, y0, z0c), out_x, CLAD_DARK, False)
                quad_out(body, (x0c, y0, z0c), (x1c, y1, z1c), (x1m, y1, z1m), (x0m, y0, z0m), out_x, color_low, True)
            else:
                quad_out(body, (x0l, y0, z0l), (x1l, y1, z1l), (x1m, y1, z1m), (x0m, y0, z0m), out_x, color_low, True)

    build_skirt_span(ys_fore)
    build_skirt_span(ys_mid)
    build_skirt_span(ys_aft)

    # Semicircular wheel-arch cutouts + dark recessed wells + optional proud matte cladding flares.
    for cy, cz in ((fy, f_zc), (ry, r_zc)):
        segs = 5
        arch_pts = []
        for i in range(segs + 1):
            a = pi - i * pi / segs
            py = cy + r_arch * cos(a)
            pz = cz + r_arch * sin(a)
            if i == 0 or i == segs:
                pz = z_low_fn(py)
            arch_pts.append((py, pz))

        well_wall = []
        for i in range(segs):
            y0, z0 = arch_pts[i]
            y1, z1 = arch_pts[i + 1]
            t0 = max(0.0, min(1.0, (z0 - z_low_fn(y0)) / max(1e-5, z_mid_fn(y0) - z_low_fn(y0))))
            t1 = max(0.0, min(1.0, (z1 - z_low_fn(y1)) / max(1e-5, z_mid_fn(y1) - z_low_fn(y1))))
            x0a = side * lerp(x_low_fn(y0), x_mid_fn(y0), t0)
            x1a = side * lerp(x_low_fn(y1), x_mid_fn(y1), t1)
            x0m, x1m = side * x_mid_fn(y0), side * x_mid_fn(y1)
            z0m, z1m = max(z0 + 0.02, z_mid_fn(y0)), max(z1 + 0.02, z_mid_fn(y1))

            if flare_color and flare_thick > 0.0:
                dy0, dz0 = y0 - cy, z0 - cz
                dy1, dz1 = y1 - cy, z1 - cz
                l0 = max(1e-5, sqrt(dy0 * dy0 + dz0 * dz0))
                l1 = max(1e-5, sqrt(dy1 * dy1 + dz1 * dz1))
                fy0, fz0 = y0 + flare_thick * dy0 / l0, min(z0m - 0.015, z0 + flare_thick * dz0 / l0)
                fy1, fz1 = y1 + flare_thick * dy1 / l1, min(z1m - 0.015, z1 + flare_thick * dz1 / l1)
                fx0 = side * (abs(x0a) + 0.018)
                fx1 = side * (abs(x1a) + 0.018)
                quad_out(body, (x0a, y0, z0), (x1a, y1, z1), (fx1, fy1, fz1), (fx0, fy0, fz0), out_x, flare_color, False)
                quad_out(body, (fx0, fy0, fz0), (fx1, fy1, fz1), (x1m, y1, z1m), (x0m, y0, z0m), out_x, color_low, True)
            else:
                quad_out(body, (x0a, y0, z0), (x1a, y1, z1), (x1m, y1, z1m), (x0m, y0, z0m), out_x, color_low, True)

            mid_y, mid_z = 0.5 * (y0 + y1) - cy, 0.5 * (z0 + z1) - cz
            quad_out(well, (x0a, y0, z0), (x1a, y1, z1), (side * x_well_in, y1, z1), (side * x_well_in, y0, z0), (0.0, -mid_y, -mid_z), WELL_DARK, False)
            if i == 0:
                well_wall.append((side * x_well_in, y0, z0))
            well_wall.append((side * x_well_in, y1, z1))
        # Single backing polygon behind wheel arch.
        p0, p1, p2 = Vector(well_wall[0]), Vector(well_wall[1]), Vector(well_wall[2])
        if (p1 - p0).cross(p2 - p0).dot(Vector(out_x)) < 0.0:
            well_wall.reverse()
        well.add(well_wall, [tuple(range(len(well_wall)))], WELL_DARK, smooth=False)

    # Upper continuous door/fender shoulder band from z_mid to z_belt.
    all_ys = sorted(set(ys_fore + ys_mid + ys_aft + [fy, ry]))
    for y0, y1 in zip(all_ys, all_ys[1:]):
        z0m, z1m = z_mid_fn(y0), z_mid_fn(y1)
        z0b, z1b = z_belt_fn(y0), z_belt_fn(y1)
        x0m, x1m = side * x_mid_fn(y0), side * x_mid_fn(y1)
        x0b, x1b = side * x_belt_fn(y0), side * x_belt_fn(y1)
        quad_out(body, (x0m, y0, z0m), (x1m, y1, z1m), (x1b, y1, z1b), (x0b, y0, z0b), out_x, color_mid, True)


def add_mirror(trim, body, side, y_pos, z_base, x_inner, x_outer, cap_color, dark_color):
    """Compact aerodynamic wing mirror tucked cleanly within exact ±x_outer."""
    x0, x1 = (x_inner, x_outer) if side > 0 else (-x_outer, -x_inner)
    skip = "x_neg" if side > 0 else "x_pos"
    # Slim stalk joining body
    sx0, sx1 = (x_inner - 0.02, x_inner + 0.03) if side > 0 else (-x_inner - 0.03, -x_inner + 0.02)
    add_cap_box(trim, sx0, sx1, y_pos - 0.03, y_pos + 0.03, z_base, z_base + 0.045, dark_color, skip_face=skip)
    mid_z = z_base + 0.068
    top_z = z_base + 0.115
    add_cap_box(trim, x0, x1, y_pos - 0.055, y_pos + 0.045, z_base + 0.025, mid_z, dark_color)
    add_cap_box(body, x0, x1, y_pos - 0.062, y_pos + 0.048, mid_z, top_z, cap_color)


def add_greenhouse(
    body, glass, trim,
    y_a, y_rf, y_rm, y_rr, y_c,
    w_a, w_rf, w_rm, w_rr, w_c,
    z_a, z_rf, z_rm, z_rr, z_c,
    roof_crown, paint_mid, paint_light, glass_dark, glass_mid, glass_reflect,
    b_pillar_y, pillar_color, roof_rail_fn=None,
):
    """Sculpted cabin greenhouse with watertight pillar framing and tinted reflection glass."""
    inset = 0.024
    # Slightly raise windshield/rear glass top edge so it tucks cleanly inside the roof header (zero slit).
    z_top_tuck = z_rf - 0.02
    z_rtop_tuck = z_rr - 0.02
    g_stations = [
        (y_a, w_a - inset, z_a - 0.01),
        (y_rf, w_rf - inset, z_top_tuck),
        (y_rm, w_rm - inset, z_rm - 0.02),
        (y_rr, w_rr - inset, z_rtop_tuck),
        (y_c, w_c - inset, z_c - 0.01),
    ]
    # Windshield (-Y facing chase camera)
    t_mid = 0.62
    wy_m = lerp(y_a, y_rf, t_mid)
    ww_m = lerp(w_a - inset, w_rf - inset, t_mid)
    wz_m = lerp(z_a - 0.01, z_top_tuck, t_mid)
    quad_out(glass, (-(w_a - inset), y_a, z_a - 0.01), (w_a - inset, y_a, z_a - 0.01), (ww_m, wy_m, wz_m), (-ww_m, wy_m, wz_m), (0.0, -1.0, 0.7), glass_dark, False)
    quad_out(glass, (-ww_m, wy_m, wz_m), (ww_m, wy_m, wz_m), (w_rf - inset, y_rf, z_top_tuck), (-(w_rf - inset), y_rf, z_top_tuck), (0.0, -1.0, 0.7), glass_reflect, False)

    # Rear glass (+Y)
    ry_m = lerp(y_c, y_rr, 0.60)
    rw_m = lerp(w_c - inset, w_rr - inset, 0.60)
    rz_m = lerp(z_c - 0.01, z_rtop_tuck, 0.60)
    quad_out(glass, (w_c - inset, y_c, z_c - 0.01), (-(w_c - inset), y_c, z_c - 0.01), (-rw_m, ry_m, rz_m), (rw_m, ry_m, rz_m), (0.0, 1.0, 0.7), glass_dark, False)
    quad_out(glass, (rw_m, ry_m, rz_m), (-rw_m, ry_m, rz_m), (-(w_rr - inset), y_rr, z_rtop_tuck), (w_rr - inset, y_rr, z_rtop_tuck), (0.0, 1.0, 0.7), glass_reflect, False)

    # Side windows with crisp upper reflection strip + wider watertight pillars.
    for side in (-1.0, 1.0):
        out_x = (side, 0.0, 0.2)
        for i in range(len(g_stations) - 1):
            y0, x0b, z0b = g_stations[i]
            y1, x1b, z1b = g_stations[i + 1]
            if i == 0:
                zb0, zb1 = z_a - 0.01, z_a + 0.02
                xb0, xb1 = w_a - inset, lerp(w_a, w_c, (y1 - y_a) / (y_c - y_a)) - inset
                tri_out(glass, (side * xb0, y0, zb0), (side * xb1, y1, zb1), (side * x1b, y1, z1b), out_x, glass_mid, False)
            elif i == len(g_stations) - 2:
                zb0 = lerp(z_a, z_c, (y0 - y_a) / (y_c - y_a))
                xb0 = lerp(w_a, w_c, (y0 - y_a) / (y_c - y_a)) - inset
                tri_out(glass, (side * xb0, y0, zb0), (side * x1b, y1, z1b), (side * x0b, y0, z0b), out_x, glass_dark, False)
            else:
                zb0 = lerp(z_a, z_c, (y0 - y_a) / (y_c - y_a))
                zb1 = lerp(z_a, z_c, (y1 - y_a) / (y_c - y_a))
                xb0 = lerp(w_a, w_c, (y0 - y_a) / (y_c - y_a)) - inset
                xb1 = lerp(w_a, w_c, (y1 - y_a) / (y_c - y_a)) - inset
                zm0, zm1 = lerp(zb0, z0b, 0.68), lerp(zb1, z1b, 0.68)
                xm0, xm1 = lerp(xb0, x0b, 0.68), lerp(xb1, x1b, 0.68)
                col_low = glass_mid if i == 1 else glass_dark
                quad_out(glass, (side * xb0, y0, zb0), (side * xb1, y1, zb1), (side * xm1, y1, zm1), (side * xm0, y0, zm0), out_x, col_low, False)
                quad_out(glass, (side * xm0, y0, zm0), (side * xm1, y1, zm1), (side * x1b, y1, z1b), (side * x0b, y0, z0b), out_x, glass_reflect, False)

        # Solid outer A-pillar framing windshield & side glass cleanly.
        pa_w = 0.082
        quad_out(body, (side * w_a, y_a - 0.01, z_a - 0.01), (side * (w_a - pa_w), y_a - 0.01, z_a - 0.01),
                 (side * (w_rf - pa_w), y_rf - 0.01, z_rf + 0.002), (side * w_rf, y_rf - 0.01, z_rf + 0.002), (side * 0.4, -0.8, 0.6), pillar_color, False)
        quad_out(body, (side * w_a, y_a - 0.01, z_a - 0.01), (side * w_a, y_a + 0.095, z_a),
                 (side * w_rf, y_rf + 0.08, z_rf - 0.01), (side * w_rf, y_rf - 0.01, z_rf + 0.002), out_x, pillar_color, False)

        # Solid outer C-pillar framing rear glass & side glass cleanly.
        pc_w = 0.13
        quad_out(body, (side * w_c, y_c + 0.01, z_c - 0.01), (side * (w_c - pc_w), y_c + 0.01, z_c - 0.01),
                 (side * (w_rr - pc_w), y_rr + 0.01, z_rr + 0.002), (side * w_rr, y_rr + 0.01, z_rr + 0.002), (side * 0.4, 0.8, 0.6), pillar_color, False)
        quad_out(body, (side * w_c, y_c + 0.01, z_c - 0.01), (side * w_c, y_c - 0.11, z_c),
                 (side * w_rr, y_rr - 0.11, z_rr - 0.01), (side * w_rr, y_rr + 0.01, z_rr + 0.002), out_x, pillar_color, False)

        # Dark charcoal B-pillar divider bar
        t_bp = (b_pillar_y - y_a) / (y_c - y_a)
        zb = lerp(z_a, z_c, t_bp)
        xb = lerp(w_a, w_c, t_bp) - inset + 0.010
        t_br = (b_pillar_y - y_rf) / max(1e-5, y_rr - y_rf)
        zt = lerp(z_rf, z_rr, max(0.0, min(1.0, t_br))) - 0.015
        xt = lerp(w_rf, w_rr, max(0.0, min(1.0, t_br))) - inset + 0.010
        quad_out(trim, (side * xb, b_pillar_y - 0.04, zb), (side * xb, b_pillar_y + 0.04, zb), (side * xt, b_pillar_y + 0.04, zt), (side * xt, b_pillar_y - 0.04, zt), out_x, CHARCOAL, False)

    # Smooth crowned roof panel + deeper drip rails closing glass top completely.
    roof_rows = [(y_rf - 0.012, w_rf, z_rf), (y_rm, w_rm, z_rm), (y_rr + 0.012, w_rr, z_rr)]
    for (y0, w0, z0), (y1, w1, z1) in zip(roof_rows, roof_rows[1:]):
        quad_out(body, (-w0, y0, z0), (0.0, y0, z0 + roof_crown), (0.0, y1, z1 + roof_crown), (-w1, y1, z1), (-0.1, 0.0, 1.0), paint_light, True)
        quad_out(body, (0.0, y0, z0 + roof_crown), (w0, y0, z0), (w1, y1, z1), (0.0, y1, z1 + roof_crown), (0.1, 0.0, 1.0), paint_light, True)
        for side in (-1.0, 1.0):
            quad_out(body, (side * w0, y0, z0 - 0.055), (side * w1, y1, z1 - 0.055), (side * w1, y1, z1), (side * w0, y0, z0), (side, 0.0, 0.2), paint_mid, False)

    # Solid watertight front/rear roof fascia closing glass edges cleanly.
    quad_out(body, (-w_rf, y_rf - 0.012, z_rf - 0.055), (w_rf, y_rf - 0.012, z_rf - 0.055), (w_rf, y_rf - 0.012, z_rf), (-w_rf, y_rf - 0.012, z_rf), (0.0, -1.0, 0.2), paint_mid, False)
    quad_out(body, (-w_rf, y_rf - 0.012, z_rf), (w_rf, y_rf - 0.012, z_rf), (0.0, y_rf - 0.012, z_rf + roof_crown), (0.0, y_rf - 0.012, z_rf + roof_crown), (0.0, -1.0, 0.4), paint_mid, False)
    quad_out(body, (w_rr, y_rr + 0.012, z_rr - 0.055), (-w_rr, y_rr + 0.012, z_rr - 0.055), (-w_rr, y_rr + 0.012, z_rr), (w_rr, y_rr + 0.012, z_rr), (0.0, 1.0, 0.2), paint_mid, False)
    quad_out(body, (w_rr, y_rr + 0.012, z_rr), (-w_rr, y_rr + 0.012, z_rr), (0.0, y_rr + 0.012, z_rr + roof_crown), (0.0, y_rr + 0.012, z_rr + roof_crown), (0.0, 1.0, 0.4), paint_mid, False)

    if roof_rail_fn is not None:
        roof_rail_fn()


def add_deck_and_caps(body, y_vals, x_belt_fn, z_belt_fn, crown_fn, paint_top):
    for y0, y1 in zip(y_vals, y_vals[1:]):
        w0, w1 = x_belt_fn(y0), x_belt_fn(y1)
        z0, z1 = z_belt_fn(y0), z_belt_fn(y1)
        c0, c1 = z0 + crown_fn(y0), z1 + crown_fn(y1)
        quad_out(body, (-w0, y0, z0), (0.0, y0, c0), (0.0, y1, c1), (-w1, y1, z1), (0.0, 0.0, 1.0), paint_top, True)
        quad_out(body, (0.0, y0, c0), (w0, y0, z0), (w1, y1, z1), (0.0, y1, c1), (0.0, 0.0, 1.0), paint_top, True)


def car_sedan_parts():
    """Realistic modern urban sport sedan (crimson/red paint).
    GLB bounds: X in [-0.94, +0.94], Y in [0.00, 1.62], Z in [-2.05, +2.05].
    Front nose/headlights at GLB +Z (Blender Y = -2.05); rear tail lights at GLB -Z (Blender Y = +2.05).
    """
    body = Part("Sedan painted body")
    well = Part("Sedan underbody and wheel wells")
    wheels = Part("Sedan wheels")
    glass = Part("Sedan cabin glass")
    trim = Part("Sedan trim, lights and details")

    fy, ry = -1.24, 1.26
    wheel_r = 0.345
    z_c = wheel_r * cos(pi / 12.0)
    arch_r = 0.395
    # Painted shell ends 0.03 m inside ±2.05 so proud lights/grilles/plates never z-fight.
    y_nose_body = -2.02
    y_tail_body = 2.02

    x_low_pts = [(y_nose_body, 0.72), (-1.90, 0.82), (-1.66, 0.88), (-1.24, 0.90), (-0.82, 0.87),
                 (0.0, 0.87), (0.84, 0.88), (1.26, 0.90), (1.68, 0.87), (1.92, 0.81), (y_tail_body, 0.70)]
    x_mid_pts = [(y_nose_body, 0.78), (-1.90, 0.87), (-1.66, 0.91), (-1.24, 0.915), (-0.82, 0.91),
                 (0.0, 0.91), (0.84, 0.915), (1.26, 0.915), (1.68, 0.90), (1.92, 0.86), (y_tail_body, 0.76)]
    x_belt_pts = [(y_nose_body, 0.72), (-1.90, 0.82), (-1.66, 0.85), (-1.24, 0.86), (-0.82, 0.86),
                  (0.0, 0.86), (0.84, 0.86), (1.26, 0.86), (1.68, 0.84), (1.92, 0.80), (y_tail_body, 0.71)]
    z_low_pts = [(y_nose_body, 0.23), (-1.90, 0.22), (-1.66, 0.22), (-0.82, 0.21), (0.84, 0.21),
                 (1.68, 0.23), (1.92, 0.25), (y_tail_body, 0.27)]
    z_mid_pts = [(y_nose_body, 0.45), (-1.90, 0.49), (-1.66, 0.53), (-1.24, 0.76), (-0.82, 0.57),
                 (0.0, 0.58), (0.84, 0.60), (1.26, 0.79), (1.68, 0.59), (1.92, 0.56), (y_tail_body, 0.54)]
    z_belt_pts = [(y_nose_body, 0.63), (-1.90, 0.70), (-1.66, 0.79), (-1.24, 0.86), (-0.82, 0.91),
                  (0.0, 0.94), (0.84, 0.97), (1.46, 0.98), (1.68, 0.96), (1.92, 0.93), (y_tail_body, 0.90)]
    crown_pts = [(y_nose_body, 0.015), (-1.75, 0.032), (-1.24, 0.042), (-0.82, 0.035),
                 (1.46, 0.025), (1.80, 0.020), (y_tail_body, 0.010)]

    x_low_fn = lambda y: eval_curve(x_low_pts, y)
    x_mid_fn = lambda y: eval_curve(x_mid_pts, y)
    x_belt_fn = lambda y: eval_curve(x_belt_pts, y)
    z_low_fn = lambda y: eval_curve(z_low_pts, y)
    z_mid_fn = lambda y: eval_curve(z_mid_pts, y)
    z_belt_fn = lambda y: eval_curve(z_belt_pts, y)
    crown_fn = lambda y: eval_curve(crown_pts, y)

    ys_fore = [y_nose_body, -1.90, -1.66, fy - arch_r]
    ys_mid = [fy + arch_r, 0.0, ry - arch_r]
    ys_aft = [ry + arch_r, 1.68, 1.92, y_tail_body]

    for side in (-1.0, 1.0):
        add_wheel(wheels, side, fy, wheel_r, 0.25, 0.885, rim_ratio=0.62, sides=12)
        add_wheel(wheels, side, ry, wheel_r, 0.25, 0.885, rim_ratio=0.62, sides=12)
        add_sculpted_side_with_arches(
            body, well, side, ys_fore, ys_mid, ys_aft,
            fy, z_c, arch_r, ry, z_c,
            x_low_fn, x_mid_fn, x_belt_fn, z_low_fn, z_mid_fn, z_belt_fn,
            x_well_in=0.58, color_low=SEDAN_DARK, color_mid=SEDAN_MID,
        )
        # Compact dark charcoal rocker skirt trim between axles.
        x0r, x1r = (0.85, 0.905) if side > 0 else (-0.905, -0.85)
        skip_s = "x_neg" if side > 0 else "x_pos"
        add_cap_box(trim, x0r, x1r, fy + arch_r + 0.01, ry - arch_r - 0.01, 0.20, 0.275, CHARCOAL, skip_face=skip_s)
        # Wing mirrors reaching exact ±0.94.
        add_mirror(trim, body, side, y_pos=-0.50, z_base=0.92, x_inner=0.83, x_outer=0.94,
                   cap_color=SEDAN_MID, dark_color=CHARCOAL)
        # Slim door handles (outward plate + top/bottom shadow only)
        hx = side * 0.916
        quad_out(trim, (hx, -0.04, 0.80), (hx, 0.12, 0.80), (hx, 0.12, 0.835), (hx, -0.04, 0.835), (side, 0.0, 0.0), SEDAN_DARK, False)
        quad_out(trim, (hx, 0.72, 0.83), (hx, 0.88, 0.83), (hx, 0.88, 0.865), (hx, 0.72, 0.865), (side, 0.0, 0.0), SEDAN_DARK, False)

    # Dark floor pan closing the underside cleanly.
    well.box_bounds(-0.62, 0.62, -1.94, 1.94, 0.21, 0.44, WELL_DARK)

    # Continuous hood, cabin beltline base, and rear decklid.
    add_deck_and_caps(body, [y_nose_body, -1.90, -1.66, -1.24, -0.82], x_belt_fn, z_belt_fn, crown_fn, SEDAN_LIGHT)
    add_deck_and_caps(body, [1.46, 1.68, 1.92, y_tail_body], x_belt_fn, z_belt_fn, crown_fn, SEDAN_MID)
    quad_out(well, (-0.86, -0.82, 0.90), (0.86, -0.82, 0.90), (0.86, 1.46, 0.97), (-0.86, 1.46, 0.97), (0.0, 0.0, 1.0), CHARCOAL, False)

    # Solid painted front nose cap (-2.02) & rear tail cap (+2.02).
    for y_end, out_y in ((y_nose_body, -1.0), (y_tail_body, 1.0)):
        xl, xm, xb = x_low_fn(y_end), x_mid_fn(y_end), x_belt_fn(y_end)
        zl, zm, zb = z_low_fn(y_end), z_mid_fn(y_end), z_belt_fn(y_end)
        zc = zb + crown_fn(y_end)
        col_lo = CHARCOAL if y_end > 0 else SEDAN_DARK
        quad_out(body, (-xl, y_end, zl), (xl, y_end, zl), (xm, y_end, zm), (-xm, y_end, zm), (0.0, out_y, 0.0), col_lo, False)
        quad_out(body, (-xm, y_end, zm), (xm, y_end, zm), (xb, y_end, zb), (-xb, y_end, zb), (0.0, out_y, 0.0), SEDAN_MID, False)
        tri_out(body, (-xb, y_end, zb), (xb, y_end, zb), (0.0, y_end, zc), (0.0, out_y, 0.3), SEDAN_MID, False)

    # Sleeker fuller greenhouse cabin + shark-fin antenna reaching exact z = 1.62.
    add_greenhouse(
        body, glass, trim,
        y_a=-0.82, y_rf=-0.30, y_rm=0.30, y_rr=0.78, y_c=1.46,
        w_a=0.80, w_rf=0.71, w_rm=0.70, w_rr=0.68, w_c=0.78,
        z_a=0.91, z_rf=1.48, z_rm=1.52, z_rr=1.47, z_c=0.98,
        roof_crown=0.035, paint_mid=SEDAN_MID, paint_light=SEDAN_LIGHT,
        glass_dark=SEDAN_GLASS_DARK, glass_mid=SEDAN_GLASS_MID, glass_reflect=SEDAN_GLASS_REFLECT,
        b_pillar_y=0.28, pillar_color=SEDAN_MID,
    )
    # Shark-fin antenna (exact top z = 1.62).
    fin_base = [(-0.025, 0.48, 1.49), (0.025, 0.48, 1.49), (0.025, 0.72, 1.48), (-0.025, 0.72, 1.48)]
    fin_top = [(-0.008, 0.62, 1.62), (0.008, 0.62, 1.62), (0.008, 0.71, 1.62), (-0.008, 0.71, 1.62)]
    body.rings([fin_base, fin_top], CHARCOAL, smooth=False)

    # --- Front fascia details proud of -2.02, reaching exact -2.05 (zero z-fighting!) ---
    add_cap_box(trim, -0.73, 0.73, -2.05, -2.01, 0.22, 0.285, CHARCOAL, skip_face="y_pos")
    # Side brake-cooling intake vents
    add_plate_on_y(trim, -0.71, -0.45, -2.042, 0.30, 0.43, -1.0, GRILLE_DARK)
    add_plate_on_y(trim, 0.45, 0.71, -2.042, 0.30, 0.43, -1.0, GRILLE_DARK)
    # Wide honeycomb grille recess + chrome horizontal slat + badge
    add_plate_on_y(trim, -0.43, 0.43, -2.042, 0.39, 0.59, -1.0, GRILLE_DARK)
    add_plate_on_y(trim, -0.41, 0.41, -2.05, 0.485, 0.515, -1.0, CHROME)
    add_plate_on_y(trim, -0.055, 0.055, -2.05, 0.60, 0.635, -1.0, CHROME)
    # Front license plate
    add_plate_on_y(trim, -0.22, 0.22, -2.05, 0.295, 0.38, -1.0, PLATE)
    # Bright warm-white LED headlights (proud of nose fascia + angled wrap around front fenders!)
    for side in (-1.0, 1.0):
        quad_out(trim, (side * 0.43, -2.048, 0.515), (side * 0.72, -2.042, 0.535),
                 (side * 0.74, -2.036, 0.625), (side * 0.43, -2.046, 0.605), (side * 0.2, -1.0, 0.1), HEADLIGHT, False)
        quad_out(trim, (side * 0.72, -2.042, 0.535), (side * 0.885, -1.89, 0.56),
                 (side * 0.875, -1.88, 0.66), (side * 0.74, -2.036, 0.625), (side * 0.8, -0.6, 0.1), HEADLIGHT, False)

    # --- Rear fascia details proud of +2.02, reaching exact +2.05 (zero z-fighting!) ---
    add_cap_box(body, -0.71, 0.71, 1.91, 2.02, 0.92, 0.985, SEDAN_DARK)
    # Bright crimson-red LED tail light clusters + corner wraps + white reverse accents
    for side in (-1.0, 1.0):
        quad_out(trim, (side * 0.36, 2.046, 0.66), (side * 0.70, 2.042, 0.66),
                 (side * 0.72, 2.036, 0.81), (side * 0.36, 2.044, 0.80), (side * 0.2, 1.0, 0.1), TAILLIGHT, False)
        quad_out(trim, (side * 0.70, 2.042, 0.66), (side * 0.875, 1.91, 0.68),
                 (side * 0.865, 1.90, 0.82), (side * 0.72, 2.036, 0.81), (side * 0.8, 0.6, 0.1), TAILLIGHT, False)
        add_plate_on_y(trim, min(side * 0.38, side * 0.55), max(side * 0.38, side * 0.55), 2.05, 0.70, 0.735, 1.0, PLATE)
    # Rear license plate
    add_plate_on_y(trim, -0.21, 0.21, 2.05, 0.60, 0.71, 1.0, PLATE)
    # Rear diffuser + twin chrome-grey exhaust tips
    add_cap_box(trim, -0.64, 0.64, 2.01, 2.05, 0.265, 0.42, CHARCOAL, skip_face="y_neg")
    for ex in (-0.44, 0.44):
        add_plate_on_y(trim, ex - 0.065, ex + 0.065, 2.05, 0.31, 0.375, 1.0, RIM)

    return [body, well, wheels, glass, trim]


def car_suv_parts():
    """Realistic modern compact city SUV / crossover (slate-teal metallic paint).
    GLB bounds: X in [-0.98, +0.98], Y in [0.00, 1.88], Z in [-2.25, +2.25].
    Front nose/headlights at GLB +Z (Blender Y = -2.25); rear tail lights at GLB -Z (Blender Y = +2.25).
    """
    body = Part("SUV painted body")
    well = Part("SUV underbody and wheel wells")
    wheels = Part("SUV wheels")
    glass = Part("SUV panoramic glass")
    trim = Part("SUV cladding, rails and details")

    fy, ry = -1.36, 1.36
    wheel_r = 0.390
    z_c = wheel_r * cos(pi / 12.0)
    arch_r = 0.445
    y_nose_body = -2.215
    y_tail_body = 2.215

    x_low_pts = [(y_nose_body, 0.77), (-2.08, 0.87), (-1.82, 0.91), (-1.36, 0.93), (-0.90, 0.91),
                 (0.0, 0.91), (0.90, 0.91), (1.36, 0.93), (1.82, 0.91), (2.08, 0.87), (y_tail_body, 0.77)]
    x_mid_pts = [(y_nose_body, 0.82), (-2.08, 0.91), (-1.82, 0.94), (-1.36, 0.945), (-0.90, 0.94),
                 (0.0, 0.94), (0.90, 0.94), (1.36, 0.945), (1.82, 0.94), (2.08, 0.90), (y_tail_body, 0.81)]
    x_belt_pts = [(y_nose_body, 0.79), (-2.08, 0.88), (-1.82, 0.90), (-1.36, 0.905), (-0.92, 0.90),
                  (0.0, 0.90), (0.92, 0.90), (1.36, 0.905), (1.82, 0.89), (2.08, 0.86), (y_tail_body, 0.78)]
    z_low_pts = [(y_nose_body, 0.28), (-2.08, 0.27), (-1.82, 0.27), (1.82, 0.27), (2.08, 0.29), (y_tail_body, 0.30)]
    z_mid_pts = [(y_nose_body, 0.62), (-2.08, 0.64), (-1.82, 0.66), (-1.36, 0.86), (-0.90, 0.68),
                 (0.0, 0.70), (0.90, 0.72), (1.36, 0.87), (1.82, 0.71), (2.08, 0.69), (y_tail_body, 0.67)]
    z_belt_pts = [(y_nose_body, 0.96), (-2.08, 1.03), (-1.82, 1.07), (-1.36, 1.10), (-0.92, 1.12),
                  (0.0, 1.13), (1.36, 1.16), (2.06, 1.17), (y_tail_body, 1.12)]
    crown_pts = [(y_nose_body, 0.015), (-1.90, 0.032), (-1.36, 0.038), (-0.92, 0.032), (2.06, 0.02), (y_tail_body, 0.01)]

    x_low_fn = lambda y: eval_curve(x_low_pts, y)
    x_mid_fn = lambda y: eval_curve(x_mid_pts, y)
    x_belt_fn = lambda y: eval_curve(x_belt_pts, y)
    z_low_fn = lambda y: eval_curve(z_low_pts, y)
    z_mid_fn = lambda y: eval_curve(z_mid_pts, y)
    z_belt_fn = lambda y: eval_curve(z_belt_pts, y)
    crown_fn = lambda y: eval_curve(crown_pts, y)

    ys_fore = [y_nose_body, -2.08, -1.82, fy - arch_r]
    ys_mid = [fy + arch_r, 0.0, ry - arch_r]
    ys_aft = [ry + arch_r, 1.82, 2.08, y_tail_body]

    for side in (-1.0, 1.0):
        add_wheel(wheels, side, fy, wheel_r, 0.26, 0.915, rim_ratio=0.58, sides=12)
        add_wheel(wheels, side, ry, wheel_r, 0.26, 0.915, rim_ratio=0.58, sides=12)
        add_sculpted_side_with_arches(
            body, well, side, ys_fore, ys_mid, ys_aft,
            fy, z_c, arch_r, ry, z_c,
            x_low_fn, x_mid_fn, x_belt_fn, z_low_fn, z_mid_fn, z_belt_fn,
            x_well_in=0.61, color_low=SUV_DARK, color_mid=SUV_MID,
            flare_color=CLAD_DARK, flare_thick=0.068, clad_rocker_z=0.45,
        )
        # Wing mirrors reaching exact ±0.98.
        add_mirror(trim, body, side, y_pos=-0.62, z_base=1.12, x_inner=0.86, x_outer=0.98,
                   cap_color=SUV_MID, dark_color=CLAD_DARK)
        hx = side * 0.935
        quad_out(trim, (hx, -0.06, 0.97), (hx, 0.12, 0.97), (hx, 0.12, 1.01), (hx, -0.06, 1.01), (side, 0.0, 0.0), SUV_DARK, False)
        quad_out(trim, (hx, 0.80, 0.99), (hx, 0.98, 0.99), (hx, 0.98, 1.03), (hx, 0.80, 1.03), (side, 0.0, 0.0), SUV_DARK, False)

    # Fuel flap accent on left rear quarter (-X)
    quad_out(trim, (-0.922, 1.66, 0.94), (-0.922, 1.48, 0.94), (-0.922, 1.48, 1.07), (-0.922, 1.66, 1.07), (-1.0, 0.0, 0.0), SUV_DARK, False)

    # Dark underbody pan
    well.box_bounds(-0.64, 0.64, -2.12, 2.12, 0.28, 0.56, WELL_DARK)

    # Flat muscular hood & cabin base
    add_deck_and_caps(body, [y_nose_body, -2.08, -1.82, -1.36, -0.92], x_belt_fn, z_belt_fn, crown_fn, SUV_LIGHT)
    add_deck_and_caps(body, [2.06, y_tail_body], x_belt_fn, z_belt_fn, crown_fn, SUV_MID)
    quad_out(well, (-0.89, -0.92, 1.11), (0.89, -0.92, 1.11), (0.89, 2.06, 1.16), (-0.89, 2.06, 1.16), (0.0, 0.0, 1.0), CLAD_DARK, False)

    # Solid painted front nose cap (-2.215) & rear tail cap (+2.215).
    for y_end, out_y in ((y_nose_body, -1.0), (y_tail_body, 1.0)):
        xl, xm, xb = x_low_fn(y_end), x_mid_fn(y_end), x_belt_fn(y_end)
        zl, zm, zb = z_low_fn(y_end), z_mid_fn(y_end), z_belt_fn(y_end)
        zc = zb + crown_fn(y_end)
        quad_out(body, (-xl, y_end, zl), (xl, y_end, zl), (xm, y_end, zm), (-xm, y_end, zm), (0.0, out_y, 0.0), CLAD_DARK, False)
        quad_out(body, (-xm, y_end, zm), (xm, y_end, zm), (xb, y_end, zb), (-xb, y_end, zb), (0.0, out_y, 0.0), SUV_MID, False)
        tri_out(body, (-xb, y_end, zb), (xb, y_end, zb), (0.0, y_end, zc), (0.0, out_y, 0.3), SUV_MID, False)

    # Low-profile metallic roof rails reaching exact z = 1.88.
    def add_roof_rails():
        for side in (-1.0, 1.0):
            rx0, rx1 = (0.58, 0.64) if side > 0 else (-0.64, -0.58)
            add_cap_box(trim, rx0, rx1, -0.28, 1.48, 1.835, 1.88, SKID_SILVER)
            for ry_foot in (-0.24, 1.44):
                add_cap_box(trim, rx0, rx1, ry_foot - 0.05, ry_foot + 0.05, 1.76, 1.84, CLAD_DARK)

    # Boxy panoramic SUV greenhouse.
    add_greenhouse(
        body, glass, trim,
        y_a=-0.92, y_rf=-0.42, y_rm=0.58, y_rr=1.58, y_c=2.06,
        w_a=0.84, w_rf=0.75, w_rm=0.75, w_rr=0.74, w_c=0.82,
        z_a=1.12, z_rf=1.76, z_rm=1.79, z_rr=1.76, z_c=1.17,
        roof_crown=0.03, paint_mid=SUV_MID, paint_light=SUV_LIGHT,
        glass_dark=SUV_GLASS_DARK, glass_mid=SUV_GLASS_MID, glass_reflect=SUV_GLASS_REFLECT,
        b_pillar_y=0.38, pillar_color=SUV_MID, roof_rail_fn=add_roof_rails,
    )
    # Upper tailgate spoiler lip
    add_cap_box(body, -0.74, 0.74, 1.56, 1.82, 1.74, 1.80, SUV_DARK, skip_face="y_neg")

    # --- Front fascia details proud of -2.215, reaching exact -2.25 (zero z-fighting!) ---
    add_cap_box(trim, -0.56, 0.56, -2.25, -2.21, 0.28, 0.44, SKID_SILVER, skip_face="y_pos")
    # Upright slatted grille with metallic surround
    add_plate_on_y(trim, -0.48, 0.48, -2.238, 0.62, 0.96, -1.0, SKID_SILVER)
    add_plate_on_y(trim, -0.44, 0.44, -2.244, 0.65, 0.93, -1.0, GRILLE_DARK)
    for sz in (0.72, 0.80, 0.88):
        add_plate_on_y(trim, -0.43, 0.43, -2.25, sz, sz + 0.025, -1.0, SKID_SILVER)
    # Front license plate
    add_plate_on_y(trim, -0.22, 0.22, -2.25, 0.46, 0.57, -1.0, PLATE)
    # Bright LED DRL / headlight bars + amber side markers + lower fog lamps
    for side in (-1.0, 1.0):
        quad_out(trim, (side * 0.49, -2.248, 0.82), (side * 0.79, -2.242, 0.82),
                 (side * 0.79, -2.238, 0.95), (side * 0.49, -2.248, 0.95), (side * 0.2, -1.0, 0.1), HEADLIGHT, False)
        quad_out(trim, (side * 0.79, -2.242, 0.82), (side * 0.918, -2.09, 0.82),
                 (side * 0.915, -2.09, 0.95), (side * 0.79, -2.238, 0.95), (side * 0.8, -0.6, 0.1), HEADLIGHT, False)
        # Amber side marker beneath outer headlight wrap
        quad_out(trim, (side * 0.81, -2.228, 0.74), (side * 0.922, -2.08, 0.74),
                 (side * 0.922, -2.08, 0.805), (side * 0.81, -2.228, 0.805), (side * 0.8, -0.6, 0.0), AMBER_MARKER, False)
        # Lower fog lamp
        fx0, fx1 = (0.59, 0.72) if side > 0 else (-0.72, -0.59)
        add_plate_on_y(trim, fx0, fx1, -2.25, 0.42, 0.515, -1.0, HEADLIGHT)

    # --- Rear fascia details proud of +2.215, reaching exact +2.25 (zero z-fighting!) ---
    # Full-width red LED tail-light bar wrapping around rear quarters
    add_plate_on_y(trim, -0.78, 0.78, 2.25, 0.99, 1.11, 1.0, TAILLIGHT)
    for side in (-1.0, 1.0):
        quad_out(trim, (side * 0.78, 2.245, 0.99), (side * 0.915, 2.09, 0.99),
                 (side * 0.915, 2.09, 1.11), (side * 0.78, 2.245, 1.11), (side * 0.8, 0.6, 0.0), TAILLIGHT, False)
    # Rear wiper blade accent on tailgate glass
    quad_out(trim, (-0.02, 2.065, 1.21), (0.34, 1.985, 1.32), (0.34, 1.975, 1.35), (-0.02, 2.055, 1.24), (0.0, 1.0, 0.6), GRILLE_DARK, False)
    # Rear license plate
    add_plate_on_y(trim, -0.22, 0.22, 2.25, 0.74, 0.85, 1.0, PLATE)
    # Rear metallic skid plate diffuser
    add_cap_box(trim, -0.58, 0.58, 2.21, 2.25, 0.30, 0.46, SKID_SILVER, skip_face="y_neg")

    return [body, well, wheels, glass, trim]


def make_material():
    material = bpy.data.materials.new(MATERIAL_NAME)
    material.use_nodes = True
    material.use_backface_culling = True
    nodes = material.node_tree.nodes
    shader = nodes.get("Principled BSDF")
    shader.inputs["Metallic"].default_value = 0.0
    shader.inputs["Roughness"].default_value = 0.80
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


def export_obstacle(name, parts, material, path):
    combined = Part(name.replace("_", " ").title())
    for part in parts:
        combined.add(part.vertices, part.faces, part.colors, part.smooth)
    obj = make_object(combined, material, bpy.context.scene.collection)
    bpy.ops.object.select_all(action="DESELECT")
    obj.select_set(True)
    bpy.context.view_layer.objects.active = obj
    result = bpy.ops.export_scene.gltf(
        filepath=str(path),
        export_format="GLB",
        use_selection=True,
        export_yup=True,
        export_animations=False,
        export_normals=True,
        export_vertex_color="MATERIAL",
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
    obstacles = {
        "blocker": (blocker_parts(), (-3.2, 0.0, 0.0)),
        "hurdle": (hurdle_parts(), (0.0, 0.0, 0.0)),
        "overhead_bar": (overhead_bar_parts(), (3.3, 0.0, 0.0)),
        "car_sedan": (car_sedan_parts(), (-2.1, 4.8, 0.0)),
        "car_suv": (car_suv_parts(), (2.1, 4.8, 0.0)),
    }
    for name, (parts, preview_location) in obstacles.items():
        collection = bpy.data.collections.new(name.replace("_", " ").title())
        bpy.context.scene.collection.children.link(collection)
        for part in parts:
            make_object(part, material, collection).location = preview_location

    for screen in bpy.data.screens:
        for area in screen.areas:
            if area.type != "VIEW_3D":
                continue
            view = area.spaces.active
            view.shading.color_type = "VERTEX"
            view.region_3d.view_location = (0.0, 2.2, 1.1)
            view.region_3d.view_distance = 16.0
            view.region_3d.view_rotation = Quaternion((0.92, 0.34, 0.06, 0.17)).normalized()

    SOURCE.parent.mkdir(parents=True, exist_ok=True)
    MODELS.mkdir(parents=True, exist_ok=True)
    with TemporaryDirectory(prefix="obstacles-", dir=SOURCE.parent) as directory:
        staging = Path(directory)
        bpy.ops.wm.save_as_mainfile(filepath=str(staging / SOURCE.name))
        for name, (parts, _) in obstacles.items():
            export_obstacle(name, parts, material, staging / f"{name}.glb")
        for name in obstacles:
            (staging / f"{name}.glb").replace(MODELS / f"{name}.glb")
        (staging / SOURCE.name).replace(SOURCE)
    print("Generated obstacles.blend and blocker.glb, hurdle.glb, overhead_bar.glb, car_sedan.glb, car_suv.glb")


if __name__ == "__main__":
    main()
