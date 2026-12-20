"""Inspect the A1 model with the Python standard library, without Blender.

This smoke test covers the static runner export contract. It is intentionally
narrower than a general glTF validator. Run from anywhere with Python 3.
"""
import json
import math
from pathlib import Path
import struct
import sys

DEFAULT = Path(__file__).resolve().parents[1] / 'app/src/main/assets/models/runner.glb'


def require(condition, problem):
    if not condition:
        raise ValueError(problem)


def read_glb(path):
    data = path.read_bytes()
    magic, version, size = struct.unpack_from('<4sII', data)
    require((magic, version, size) == (b'glTF', 2, len(data)), 'Invalid GLB header or length')
    start = 12
    chunks = {}
    while start < size:
        n, fmt = struct.unpack_from('<I4s', data, start)
        start += 8
        require(n % 4 == 0 and start + n <= size, 'Truncated or misaligned chunk')
        chunks[fmt] = data[start:start+n]
        start += n
    doc = json.loads(chunks[b'JSON'])
    binary = chunks[b'BIN\x00']
    require(len(doc['buffers']) == 1 and 'uri' not in doc['buffers'][0], 'Expected a single embedded buffer')
    require(0 <= len(binary) - doc['buffers'][0]['byteLength'] <= 3, 'Incorrect binary length')
    require(not doc.get('images'), 'Unexpected image or texture dependency')
    require(not doc.get('skins') and not doc.get('animations'), 'This checker covers the static version only')
    return doc, binary


def unpack(doc, binary, index):
    spec = doc['accessors'][index]
    view = doc['bufferViews'][spec['bufferView']]
    start = view.get('byteOffset', 0)
    components = {'SCALAR': 1, 'VEC3': 3, 'VEC4': 4}[spec['type']]
    kind = {5121: 'B', 5123: 'H', 5125: 'I', 5126: 'f'}[spec['componentType']]
    item = struct.Struct('<' + kind * components)
    stride = view.get('byteStride', item.size)
    offset = start + spec.get('byteOffset', 0)
    end = offset + stride * (spec['count']-1) + item.size
    require(0 <= start <= offset and end <= start+view['byteLength'] <= len(binary), 'Accessor exceeds buffer')
    factor = 1.
    if spec.get('normalized'):
        factor = {'B': 255., 'H': 65535.}[kind]
    rows = [item.unpack_from(binary, offset + i * stride) for i in range(spec['count'])]
    if factor != 1.:
        rows = [tuple(v / factor for v in row) for row in rows]
    return rows


def check(path):
    doc, binary = read_glb(path)
    require(len(doc['meshes']) == 1 and len(doc['materials']) == 1, 'Expected one mesh and one material')
    parts = doc['meshes'][0]['primitives']
    require(len(parts) == 1 and parts[0].get('mode', 4) == 4, 'Expected one triangle primitive')
    p = parts[0]
    attrs = p['attributes']
    pos, normals, colors = [unpack(doc, binary, attrs[k]) for k in ('POSITION', 'NORMAL', 'COLOR_0')]
    indices = [i[0] for i in unpack(doc, binary, p['indices'])]
    require(len(pos) == len(normals) == len(colors) > 0, 'Incomplete vertex data')
    require(len(indices) % 3 == 0 and min(indices) >= 0 and max(indices) < len(pos), 'Invalid triangle indices')
    require(all(math.isfinite(v) for row in pos for v in row), 'Nonfinite position')
    require(all(.98 < sum(v*v for v in n) < 1.02 for n in normals), 'Invalid normal')
    require(all(0 <= v <= 1.0001 for row in colors for v in row) and len(set(colors)) > 4, 'Missing palette')
    xs, ys, zs = zip(*pos)
    require(abs(min(ys)) < .001 and abs(max(ys)-1.78) < .01, 'Expected ground at Y=0 and height 1.78')
    require(min(xs) < 0 < max(xs) and min(zs) < 0 < max(zs), 'Expected the origin between the feet')
    print(f'PASS | {len(indices)//3:,} triangles | {len(pos):,} exported vertices | {len(set(colors))} vertex colors')
    print(f'1 primitive | 1 material | {max(ys)-min(ys):.3f} m | {path.stat().st_size:,} bytes | static preview')


if __name__ == '__main__':
    try:
        check(Path(sys.argv[1]) if len(sys.argv) > 1 else DEFAULT)
    except (OSError, ValueError, IndexError, KeyError, struct.error) as problem:
        raise SystemExit(f'Runner check failed | {problem}')
