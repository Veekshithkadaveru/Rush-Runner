"""Validate the Phase D1 obstacle GLB exports with the Python standard library only.

Run from anywhere with:
  python3 tools/check_obstacles.py
"""

import json
import math
from pathlib import Path
import struct
import sys


DEFAULT_DIR = Path(__file__).resolve().parents[1] / "app/src/main/assets/models/obstacles"
TOL = 0.01

CONTRACTS = {
    "blocker.glb": {
        "bounds": ((-1.05, 1.05), (0.00, 2.40), (-0.40, 0.40)),
        "min_tris": 50,
        "max_tris": 800,
    },
    "hurdle.glb": {
        "bounds": ((-1.05, 1.05), (0.00, 0.85), (-0.18, 0.18)),
        "min_tris": 50,
        "max_tris": 800,
    },
    "overhead_bar.glb": {
        "bounds": ((-1.24, 1.24), (0.00, 2.42), (-0.22, 0.22)),
        "min_tris": 50,
        "max_tris": 800,
        "slide_corridor_half_width": 1.00,
        "slide_min_y": 1.375,
        "beam_x": (-1.05, 1.05),
        "beam_y": (1.38, 2.30),
        "beam_z": (-0.22, 0.22),
    },
    "car_sedan.glb": {
        "bounds": ((-0.94, 0.94), (0.00, 1.62), (-2.05, 2.05)),
        "min_tris": 500,
        "max_tris": 900,
        "car_lights": True,
    },
    "car_suv.glb": {
        "bounds": ((-0.98, 0.98), (0.00, 1.88), (-2.25, 2.25)),
        "min_tris": 550,
        "max_tris": 950,
        "car_lights": True,
    },
}


def require(condition, problem):
    if not condition:
        raise ValueError(problem)


def read_glb(path):
    data = path.read_bytes()
    require(len(data) >= 12, "File too small for GLB header")
    magic, version, size = struct.unpack_from("<4sII", data)
    require((magic, version, size) == (b"glTF", 2, len(data)), "Invalid GLB v2 header or length")
    start = 12
    chunks = {}
    while start < size:
        require(start + 8 <= size, "Truncated chunk header")
        n, fmt = struct.unpack_from("<I4s", data, start)
        start += 8
        require(n % 4 == 0 and start + n <= size, "Truncated or misaligned chunk")
        chunks[fmt] = data[start:start + n]
        start += n
    require(b"JSON" in chunks and b"BIN\x00" in chunks, "Missing JSON or BIN chunk")
    doc = json.loads(chunks[b"JSON"])
    binary = chunks[b"BIN\x00"]
    require(doc.get("asset", {}).get("version") == "2.0", "Expected glTF asset version 2.0")
    require(len(doc.get("buffers", [])) == 1 and "uri" not in doc["buffers"][0], "Expected a single embedded buffer")
    require(0 <= len(binary) - doc["buffers"][0]["byteLength"] <= 3, "Incorrect binary buffer length")
    require(not doc.get("images") and not doc.get("textures"), "Unexpected image or texture dependency")
    require(not doc.get("skins"), "Unexpected skin data")
    require(not doc.get("animations"), "Expected zero animations")
    require(not doc.get("cameras"), "Unexpected camera node")
    return doc, binary


def unpack(doc, binary, index):
    spec = doc["accessors"][index]
    view = doc["bufferViews"][spec["bufferView"]]
    start = view.get("byteOffset", 0)
    components = {"SCALAR": 1, "VEC2": 2, "VEC3": 3, "VEC4": 4}[spec["type"]]
    kind = {5121: "B", 5123: "H", 5125: "I", 5126: "f"}[spec["componentType"]]
    item = struct.Struct("<" + kind * components)
    stride = view.get("byteStride", item.size)
    offset = start + spec.get("byteOffset", 0)
    end = offset + stride * (spec["count"] - 1) + item.size
    require(0 <= start <= offset and end <= start + view["byteLength"] <= len(binary), "Accessor exceeds buffer")
    factor = 1.0
    if spec.get("normalized"):
        factor = {"B": 255.0, "H": 65535.0}[kind]
    rows = [item.unpack_from(binary, offset + i * stride) for i in range(spec["count"])]
    if factor != 1.0:
        rows = [tuple(v / factor for v in row) for row in rows]
    return rows


def check_bounds(actual, expected, label):
    for axis, (a_lo, a_hi), (e_lo, e_hi) in zip("XYZ", actual, expected):
        require(abs(a_lo - e_lo) <= TOL, f"{label} min {axis} = {a_lo:.4f}, expected {e_lo:.4f} ± {TOL}")
        require(abs(a_hi - e_hi) <= TOL, f"{label} max {axis} = {a_hi:.4f}, expected {e_hi:.4f} ± {TOL}")


def check_overhead_corridor(pos, indices, spec):
    half_w = spec["slide_corridor_half_width"]
    min_y = spec["slide_min_y"]
    bad_verts = [(x, y, z) for x, y, z in pos if abs(x) <= half_w and y < min_y]
    if bad_verts:
        lowest = min(bad_verts, key=lambda v: v[1])
        raise ValueError(f"Slide corridor violated by {len(bad_verts)} vertices, lowest={lowest}")

    # Also verify no triangle cuts horizontally across |X| <= 1.00 below Y = 1.375.
    for t in range(0, len(indices), 3):
        tri = [pos[indices[t]], pos[indices[t + 1]], pos[indices[t + 2]]]
        tri_min_x = min(v[0] for v in tri)
        tri_max_x = max(v[0] for v in tri)
        tri_min_y = min(v[1] for v in tri)
        if tri_max_x >= -half_w and tri_min_x <= half_w:
            require(tri_min_y >= min_y, f"Triangle {t // 3} invades slide corridor with min Y={tri_min_y:.4f}")

    # Verify the suspended beam spans X in [-1.05, +1.05], Y in [1.38, 2.30], Z in [-0.22, +0.22].
    bx0, bx1 = spec["beam_x"]
    by0, by1 = spec["beam_y"]
    bz0, bz1 = spec["beam_z"]
    beam_verts = [v for v in pos if abs(v[0]) <= bx1 + 0.002 and by0 - 0.002 <= v[1] <= by1 + 0.002]
    require(beam_verts, "No overhead beam vertices found in expected Y band")
    bxs, bys, bzs = zip(*beam_verts)
    check_bounds(((min(bxs), max(bxs)), (min(bys), max(bys)), (min(bzs), max(bzs))),
                 (spec["beam_x"], spec["beam_y"], spec["beam_z"]), "overhead beam")

    # Confirm the underside at Y ~= 1.38 spans the corridor width.
    bottom_verts = [v for v in pos if abs(v[0]) <= bx1 + TOL and abs(v[1] - by0) <= TOL]
    require(bottom_verts, f"No underside beam vertices near Y={by0}")
    uxs, _, uzs = zip(*bottom_verts)
    require(min(uxs) <= bx0 + TOL and max(uxs) >= bx1 - TOL,
            f"Beam underside X span [{min(uxs):.4f}, {max(uxs):.4f}] does not cover [{bx0}, {bx1}]")
    require(min(uzs) <= bz0 + TOL and max(uzs) >= bz1 - TOL,
            f"Beam underside Z span [{min(uzs):.4f}, {max(uzs):.4f}] does not cover [{bz0}, {bz1}]")


def check_file(path, spec):
    doc, binary = read_glb(path)
    require(len(doc.get("meshes", [])) == 1, f"Expected exactly 1 mesh, got {len(doc.get('meshes', []))}")
    require(len(doc.get("materials", [])) == 1, f"Expected exactly 1 material, got {len(doc.get('materials', []))}")
    require(len(doc.get("nodes", [])) == 1, f"Expected exactly 1 node, got {len(doc.get('nodes', []))}")
    parts = doc["meshes"][0]["primitives"]
    require(len(parts) == 1 and parts[0].get("mode", 4) == 4, "Expected exactly 1 triangle primitive")
    prim = parts[0]
    require(prim.get("material", 0) == 0, "Expected primitive to use material 0")

    attrs = prim["attributes"]
    for required_attr in ("POSITION", "NORMAL", "COLOR_0"):
        require(required_attr in attrs, f"Missing required attribute {required_attr}")
    pos = unpack(doc, binary, attrs["POSITION"])
    normals = unpack(doc, binary, attrs["NORMAL"])
    colors = unpack(doc, binary, attrs["COLOR_0"])
    indices = [i[0] for i in unpack(doc, binary, prim["indices"])]

    require(len(pos) == len(normals) == len(colors) > 0, "Mismatched or empty vertex attributes")
    require(len(indices) > 0 and len(indices) % 3 == 0, "Triangle index count must be a positive multiple of 3")
    require(min(indices) >= 0 and max(indices) < len(pos), "Triangle index out of range")
    require(all(math.isfinite(v) for row in pos for v in row), "Non-finite vertex position")
    require(all(math.isfinite(v) for row in normals for v in row), "Non-finite vertex normal")
    require(all(0.98 < sum(v * v for v in n) < 1.02 for n in normals), "Non-unit vertex normal")
    require(all(0.0 <= v <= 1.0001 for row in colors for v in row), "Vertex color out of [0, 1] range")
    distinct_colors = len({tuple(round(c, 4) for c in row) for row in colors})
    require(distinct_colors >= 3, f"Expected at least 3 distinct vertex colors, got {distinct_colors}")

    tri_count = len(indices) // 3
    require(spec["min_tris"] <= tri_count <= spec["max_tris"],
            f"Triangle count {tri_count} outside [{spec['min_tris']}, {spec['max_tris']}]")

    xs, ys, zs = zip(*pos)
    actual_bounds = ((min(xs), max(xs)), (min(ys), max(ys)), (min(zs), max(zs)))
    check_bounds(actual_bounds, spec["bounds"], path.name)

    if "slide_corridor_half_width" in spec:
        check_overhead_corridor(pos, indices, spec)

    if spec.get("car_lights"):
        max_z = max(zs)
        min_z = min(zs)
        # Warm-white LED headlights (#FFF6CC -> linear R~1, G~0.92, B~0.60) near front +Z.
        front_lights = [
            c for p, c in zip(pos, colors)
            if p[2] >= max_z - 0.15 and c[0] > 0.90 and c[1] > 0.82 and c[2] > 0.45
        ]
        # Crimson-red tail lights (#F02C2C -> linear R~0.87, G~0.02, B~0.02) near rear -Z.
        rear_lights = [
            c for p, c in zip(pos, colors)
            if p[2] <= min_z + 0.16 and c[0] > 0.70 and c[1] < 0.08 and c[2] < 0.08
        ]
        require(front_lights, f"{path.name}: expected warm-white headlights near front +Z ({max_z:.2f})")
        require(rear_lights, f"{path.name}: expected red tail lights near rear -Z ({min_z:.2f})")

    print(
        f"PASS | {path.name:<16} | {tri_count:3d} tris | {len(pos):4d} verts | {distinct_colors:2d} colors | "
        f"{path.stat().st_size:6,d} B | "
        f"X[{min(xs):+.3f}, {max(xs):+.3f}] Y[{min(ys):+.3f}, {max(ys):+.3f}] Z[{min(zs):+.3f}, {max(zs):+.3f}]"
    )
    if "slide_corridor_half_width" in spec:
        corridor_min_y = min(y for x, y, _ in pos if abs(x) <= spec["slide_corridor_half_width"])
        print(f"     | slide corridor |X| <= {spec['slide_corridor_half_width']:.2f} clear up to Y = {corridor_min_y:.3f} m")
    if spec.get("car_lights"):
        print(f"     | orientation verified: headlights at +Z ({max(zs):+.2f}), tail lights at -Z ({min(zs):+.2f})")


def main():
    folder = Path(sys.argv[1]) if len(sys.argv) > 1 else DEFAULT_DIR
    for filename, spec in CONTRACTS.items():
        check_file(folder / filename, spec)


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, IndexError, KeyError, struct.error, ZeroDivisionError) as problem:
        raise SystemExit(f"Obstacle check failed | {problem}")
