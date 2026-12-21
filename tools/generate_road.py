"""Write the B1 9 × 30 m road section as one vertex-colored GLB mesh."""

import json
from pathlib import Path
import struct


OUTPUT = Path(__file__).resolve().parents[1] / "app/src/main/assets/models/track_road.glb"
SECTION_LENGTH = 30
STRIPE_PERIOD = 6
HALF_ROAD = 4.5
SEPARATOR = 1.5
HALF_DASH = 0.08
VERTEX = struct.Struct("<6f4H")
UNLIT = "KHR_materials_unlit"


def linear_color(srgb):
    channels = (channel / 255 for channel in bytes.fromhex(srgb))
    return tuple(
        round(65535 * (c / 12.92 if c <= 0.04045 else ((c + 0.055) / 1.055) ** 2.4))
        for c in channels
    ) + (65535,)


def make_mesh():
    asphalt = linear_color("334758")
    shoulder = linear_color("26394A")
    edge_mark = linear_color("6E8897")
    dash_mark = linear_color("CBDED9")
    x_edges = (
        -HALF_ROAD, -4.32, -4.22, -SEPARATOR - HALF_DASH, -SEPARATOR + HALF_DASH,
        SEPARATOR - HALF_DASH, SEPARATOR + HALF_DASH, 4.22, 4.32, HALF_ROAD,
    )
    vertices = bytearray()
    indices = []
    for start in range(-SECTION_LENGTH, 0, STRIPE_PERIOD):
        # Center each dash within its period so the gap is the same at section joins.
        z_edges = (start, start + 1.75, start + 4.25, start + STRIPE_PERIOD)
        for row, (far, near) in enumerate(zip(z_edges, z_edges[1:])):
            separator_color = dash_mark if row == 1 else asphalt
            colors = (
                shoulder, edge_mark, asphalt, separator_color, asphalt,
                separator_color, asphalt, edge_mark, shoulder,
            )
            # All colors occupy adjacent coplanar cells with matching edges.
            for left, right, color in zip(x_edges, x_edges[1:], colors):
                base = len(vertices) // VERTEX.size
                for x, z in ((left, far), (left, near), (right, near), (right, far)):
                    vertices.extend(VERTEX.pack(x, 0, z, 0, 1, 0, *color))
                indices.extend((base, base + 1, base + 2, base, base + 2, base + 3))
    return vertices, indices


def export():
    vertices, indices = make_mesh()
    vertex_count = len(vertices) // VERTEX.size
    index_bytes = struct.pack(f"<{len(indices)}H", *indices)
    binary = vertices + index_bytes
    document = {
        "asset": {"version": "2.0", "generator": "RushRunner road generator"},
        "extensionsUsed": [UNLIT],
        "scene": 0,
        "scenes": [{"nodes": [0]}],
        "nodes": [{"name": "Road section", "mesh": 0}],
        "meshes": [{"primitives": [{
            "attributes": {"POSITION": 0, "NORMAL": 1, "COLOR_0": 2},
            "indices": 3,
            "material": 0,
        }]}],
        "materials": [{"name": "Road and markings", "extensions": {UNLIT: {}}}],
        "buffers": [{"byteLength": len(binary)}],
        "bufferViews": [
            {"buffer": 0, "byteLength": len(vertices), "byteStride": VERTEX.size, "target": 34962},
            {"buffer": 0, "byteOffset": len(vertices), "byteLength": len(index_bytes), "target": 34963},
        ],
        "accessors": [
            {"bufferView": 0, "componentType": 5126, "count": vertex_count, "type": "VEC3",
             "min": [-HALF_ROAD, 0, -SECTION_LENGTH], "max": [HALF_ROAD, 0, 0]},
            {"bufferView": 0, "byteOffset": 12, "componentType": 5126, "count": vertex_count, "type": "VEC3"},
            {"bufferView": 0, "byteOffset": 24, "componentType": 5123, "normalized": True,
             "count": vertex_count, "type": "VEC4"},
            {"bufferView": 1, "componentType": 5123, "count": len(indices), "type": "SCALAR"},
        ],
    }
    metadata = json.dumps(document, separators=(",", ":")).encode("utf-8")
    metadata += b" " * (-len(metadata) % 4)
    binary += b"\x00" * (-len(binary) % 4)
    with OUTPUT.open("wb") as file:
        file.write(struct.pack("<4sII", b"glTF", 2, 28 + len(metadata) + len(binary)))
        file.write(struct.pack("<I4s", len(metadata), b"JSON"))
        file.write(metadata)
        file.write(struct.pack("<I4s", len(binary), b"BIN\x00"))
        file.write(binary)
    print(f"Wrote {OUTPUT} with {len(indices) // 3} triangles")


if __name__ == "__main__":
    export()
