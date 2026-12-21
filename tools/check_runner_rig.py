"""Inspect the A2 rigged runner with the Python standard library, without Blender.

This smoke test covers the rigged export contract: one skinned primitive, the
18-joint skeleton, normalised weights, a bind pose that matches the joints and
the static A1 rest surface outside the reshaped joints. Run from anywhere with Python 3:

    python3 tools/check_runner_rig.py [runner_animated.glb] [runner.glb]
"""
from collections import Counter
import json
import math
from pathlib import Path
import struct

MODELS = Path(__file__).resolve().parents[1] / 'app/src/main/assets/models'
RIGGED, STATIC = MODELS / 'runner_animated.glb', MODELS / 'runner.glb'

# Joint -> parent joint. The root is not weighted, so the runner keeps a stable
# transform for gameplay to move.
PARENTS = {'root': None, 'pelvis': 'root', 'spine': 'pelvis', 'chest': 'spine', 'neck': 'chest', 'head': 'neck'}
for _side in 'LR':
    PARENTS.update({
        f'upper_arm.{_side}': 'chest', f'forearm.{_side}': f'upper_arm.{_side}', f'hand.{_side}': f'forearm.{_side}',
        f'thigh.{_side}': 'pelvis', f'shin.{_side}': f'thigh.{_side}', f'foot.{_side}': f'shin.{_side}',
    })
MAX_INFLUENCES = 4
# Rest mesh edits are confined to the knees, elbows and neck (absolute X, Y up, Z forward).
JOINT_PATCHES = (
    ((0., .23), (.23, .54), (-.112, .108)),
    ((.13, .392), (.765, 1.020), (-.101, .115)),
    ((0., .091), (1.06, 1.216), (-.094, .080)),
)
COMPONENTS = {'SCALAR': 1, 'VEC2': 2, 'VEC3': 3, 'VEC4': 4, 'MAT4': 16}
KINDS = {5121: 'B', 5123: 'H', 5125: 'I', 5126: 'f'}


def require(condition, problem):
    if not condition:
        raise ValueError(problem)


def read_glb(path):
    data = path.read_bytes()
    magic, version, size = struct.unpack_from('<4sII', data)
    require((magic, version, size) == (b'glTF', 2, len(data)), f'{path.name}: invalid GLB header or length')
    start = 12
    chunks = {}
    while start < size:
        n, fmt = struct.unpack_from('<I4s', data, start)
        start += 8
        require(n % 4 == 0 and start + n <= size, f'{path.name}: truncated or misaligned chunk')
        chunks[fmt] = data[start:start+n]
        start += n
    doc = json.loads(chunks[b'JSON'])
    binary = chunks[b'BIN\x00']
    require(len(doc['buffers']) == 1 and 'uri' not in doc['buffers'][0], f'{path.name}: expected one embedded buffer')
    require(0 <= len(binary) - doc['buffers'][0]['byteLength'] <= 3, f'{path.name}: incorrect binary length')
    require(not doc.get('images'), f'{path.name}: unexpected image or texture dependency')
    return doc, binary


def unpack(doc, binary, index):
    spec = doc['accessors'][index]
    view = doc['bufferViews'][spec['bufferView']]
    start = view.get('byteOffset', 0)
    kind = KINDS[spec['componentType']]
    item = struct.Struct('<' + kind * COMPONENTS[spec['type']])
    stride = view.get('byteStride', item.size)
    offset = start + spec.get('byteOffset', 0)
    end = offset + stride * (spec['count']-1) + item.size
    require(0 <= start <= offset and end <= start+view['byteLength'] <= len(binary), 'Accessor exceeds buffer')
    rows = [item.unpack_from(binary, offset + i * stride) for i in range(spec['count'])]
    if spec.get('normalized'):
        factor = {'B': 255., 'H': 65535.}[kind]
        rows = [tuple(v / factor for v in row) for row in rows]
    return rows


def primitive(doc, binary):
    require(len(doc['meshes']) == 1 and len(doc['materials']) == 1, 'Expected one mesh and one material')
    parts = doc['meshes'][0]['primitives']
    require(len(parts) == 1 and parts[0].get('mode', 4) == 4, 'Expected one triangle primitive')
    attrs = parts[0]['attributes']
    data = {name: unpack(doc, binary, attrs[name]) for name in attrs}
    indices = [i[0] for i in unpack(doc, binary, parts[0]['indices'])]
    require(len(indices) % 3 == 0 and min(indices) >= 0 and max(indices) < len(data['POSITION']),
            'Invalid triangle indices')
    return attrs, data, indices


def local_matrix(node):
    """Row-major 4 x 4 matrix of a node's local transform."""
    if 'matrix' in node:
        m = node['matrix']
        return [[m[column * 4 + row] for column in range(4)] for row in range(4)]
    tx, ty, tz = node.get('translation', (0, 0, 0))
    x, y, z, w = node.get('rotation', (0, 0, 0, 1))
    sx, sy, sz = node.get('scale', (1, 1, 1))
    return [[(1 - 2*(y*y + z*z)) * sx, 2*(x*y - z*w) * sy, 2*(x*z + y*w) * sz, tx],
            [2*(x*y + z*w) * sx, (1 - 2*(x*x + z*z)) * sy, 2*(y*z - x*w) * sz, ty],
            [2*(x*z - y*w) * sx, 2*(y*z + x*w) * sy, (1 - 2*(x*x + y*y)) * sz, tz],
            [0., 0., 0., 1.]]


def multiply(a, b):
    return [[sum(a[i][k] * b[k][j] for k in range(4)) for j in range(4)] for i in range(4)]


def check_skeleton(doc, binary, *, allow_animations=False):
    require(len(doc.get('skins', [])) == 1, 'Expected exactly one skin')
    if not allow_animations:
        require(not doc.get('animations'), 'The A2 rest-pose export should hold no animation clips')
    skin = doc['skins'][0]
    nodes = doc['nodes']
    joints = skin['joints']
    names = [nodes[j].get('name') for j in joints]
    require(sorted(names) == sorted(PARENTS), f'Unexpected joints {sorted(set(names) ^ set(PARENTS))}')
    require(len(set(joints)) == len(joints), 'A joint is listed twice')
    skinned = [n for n in nodes if 'mesh' in n]
    require(len(skinned) == 1 and skinned[0].get('skin') == 0, 'Expected one mesh node bound to the skin')

    parent_of = {child: index for index, node in enumerate(nodes) for child in node.get('children', ())}
    for joint, name in zip(joints, names):
        parent = parent_of.get(joint)
        found = nodes[parent].get('name') if parent in joints else None
        require(found == PARENTS[name], f'{name} has parent {found}, expected {PARENTS[name]}')

    world = {}

    def world_matrix(index):
        if index not in world:
            local = local_matrix(nodes[index])
            world[index] = multiply(world_matrix(parent_of[index]), local) if index in parent_of else local
        return world[index]

    inverse_binds = unpack(doc, binary, skin['inverseBindMatrices'])
    require(len(inverse_binds) == len(joints), 'Expected one inverse bind matrix per joint')
    worst = 0.
    for joint, flat in zip(joints, inverse_binds):
        inverse = [[flat[column * 4 + row] for column in range(4)] for row in range(4)]
        product = multiply(world_matrix(joint), inverse)
        worst = max(worst, max(abs(product[i][j] - (i == j)) for i in range(4) for j in range(4)))
    require(worst < 1e-4, f'Bind pose differs from the joint rest pose by {worst:.2e}')
    root_world = world_matrix(joints[names.index('root')])
    require(all(abs(root_world[i][3]) < 1e-6 for i in range(3)), 'Expected the root joint on the ground origin')
    return names


def check_weights(attrs, data, names):
    require('JOINTS_1' not in attrs and 'WEIGHTS_1' not in attrs, f'Expected at most {MAX_INFLUENCES} influences')
    used = Counter()
    chest, neck = names.index('chest'), names.index('neck')
    pack_vertices = 0
    neck_support = set()
    rows = zip(data['POSITION'], data['JOINTS_0'], data['WEIGHTS_0'])
    for vertex, (position, joint_row, weight_row) in enumerate(rows):
        _, y, z = position
        require(all(w >= 0 for w in weight_row), f'Vertex {vertex} has a negative weight')
        require(abs(sum(weight_row) - 1) < 5e-3, f'Vertex {vertex} weights sum to {sum(weight_row):.4f}')
        for joint, weight in zip(joint_row, weight_row):
            if weight > 0:
                require(joint < len(names), f'Vertex {vertex} uses joint {joint} outside the skin')
                used[names[joint]] += 1
        # The back of the pack includes the outer shell, badge, zipper and pull.
        if .70 < y < 1.10 and z < -.18:
            pack_vertices += 1
            require(all(j == chest or w == 0 for j, w in zip(joint_row, weight_row)),
                    f'Pack vertex {vertex} should follow the chest rigidly')
        if any(j == neck and w >= .9 for j, w in zip(joint_row, weight_row)):
            neck_support.add(position)
    require(not used['root'], 'The root joint must not deform the mesh')
    unused = sorted(set(names) - set(used) - {'root'})
    require(not unused, f'Joints without skin {unused}')
    require(pack_vertices, 'Expected a running pack behind the torso')
    require(len(neck_support) >= 12, 'Expected at least one ring of vertices with 90% neck weight')
    return used


def surface(data, indices):
    """Triangles as sorted corner keys: position to 0.1 mm and RGB to 1/1000."""
    position, color = data['POSITION'], data['COLOR_0']
    corner = lambda i: (tuple(round(v, 4) + 0. for v in position[i]), tuple(round(v, 3) + 0. for v in color[i][:3]))
    return Counter(tuple(sorted(corner(i) for i in indices[t:t+3])) for t in range(0, len(indices), 3))


def in_joint_patch(triangle):
    axes = tuple(zip(*((abs(x), y, z) for (x, y, z), _ in triangle)))
    return any(all(lo <= min(axis) and max(axis) <= hi for axis, (lo, hi) in zip(axes, bounds))
               for bounds in JOINT_PATCHES)


def check(rigged, static, *, allow_animations=False):
    doc, binary = read_glb(rigged)
    attrs, data, indices = primitive(doc, binary)
    require({'POSITION', 'NORMAL', 'COLOR_0', 'JOINTS_0', 'WEIGHTS_0'} <= set(attrs), 'Missing vertex attributes')
    count = len(data['POSITION'])
    require(all(len(rows) == count for rows in data.values()), 'Incomplete vertex data')
    require(all(math.isfinite(v) for row in data['POSITION'] for v in row), 'Nonfinite position')
    require(all(.98 < sum(v*v for v in n) < 1.02 for n in data['NORMAL']), 'Invalid normal')
    colors = {row[:3] for row in data['COLOR_0']}
    require(all(0 <= v <= 1.0001 for row in colors for v in row) and len(colors) > 4, 'Missing palette')
    xs, ys, zs = zip(*data['POSITION'])
    require(abs(min(ys)) < .001 and abs(max(ys)-1.78) < .01, 'Expected ground at Y=0 and height 1.78')
    require(min(xs) < 0 < max(xs) and min(zs) < 0 < max(zs), 'Expected the origin between the feet')
    names = check_skeleton(doc, binary, allow_animations=allow_animations)
    used = check_weights(attrs, data, names)

    static_doc, static_binary = read_glb(static)
    require(not static_doc.get('skins'), f'{static.name} should be the static model')
    _, static_data, static_indices = primitive(static_doc, static_binary)
    require(doc['materials'] == static_doc['materials'], 'The runner material changed')
    require(colors == {row[:3] for row in static_data['COLOR_0']}, 'The runner palette changed')
    for posed_axis, static_axis in zip((xs, ys, zs), zip(*static_data['POSITION'])):
        require(abs(min(posed_axis) - min(static_axis)) < 1e-4
                and abs(max(posed_axis) - max(static_axis)) < 1e-4, 'The rest bounds changed')
    rest, reference = surface(data, indices), surface(static_data, static_indices)
    changed = (rest - reference) + (reference - rest)
    require(all(in_joint_patch(triangle) for triangle in changed),
            f'The rest surface differs from {static.name} outside the joint patches')

    print(f'PASS | {len(indices)//3:,} triangles | {count:,} exported vertices | {len(colors)} vertex colors')
    print(f'1 skin | {len(names)} joints | {len(used)} weighted | up to {MAX_INFLUENCES} influences | '
          f'{max(ys)-min(ys):.3f} m | {rigged.stat().st_size:,} bytes')
    print(f'Rest surface matches {static.name} outside the knee, elbow and neck patches')


if __name__ == '__main__':
    import argparse

    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('rigged', type=Path, nargs='?', default=RIGGED)
    parser.add_argument('static', type=Path, nargs='?', default=STATIC)
    parser.add_argument('--allow-animations', action='store_true', help='Skip the A2 zero-clips assertion')
    args = parser.parse_args()
    try:
        check(args.rigged, args.static, allow_animations=args.allow_animations)
    except (OSError, ValueError, IndexError, KeyError, struct.error) as problem:
        raise SystemExit(f'Rigged runner check failed | {problem}')
