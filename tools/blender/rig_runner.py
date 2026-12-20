"""Rig RushRunner's reviewed runner for animation. Run this file via Blender's --python option.

The script reads art/blender/runner.blend, the reviewed A1 design, and never saves it.
It adds an 18-bone skeleton, weights the mesh from the named selection groups and saves
art/blender/runner_animated.blend. The exported GLB holds the rest pose and no clips.
Both files are written only after the GLB has been reimported, checked and posed.

    BLENDER=/Applications/Blender.app/Contents/MacOS/Blender
    "$BLENDER" --background --factory-startup --python-exit-code 1 --python tools/blender/rig_runner.py
    # Optionally add contact sheets of every stress pose for visual review:
    "$BLENDER" ... --python tools/blender/rig_runner.py -- --renders /path/to/review

Authoring coordinates are Z up and -Y forward, so +X is the runner's left. GLB export
maps them to +Y up and +Z forward. The origin stays on the ground between the shoes.

Every bone's local Y axis runs from head to tail. The local Z axis faces forward (the
feet: up), so a positive rotation about a bone's local X axis swings its tail forward
(the feet: raises the toes).

The elbows and knees use continuous sleeves and pant legs with extra loops through
the bend. The neck has intermediate loops to carry its own weights. The backpack
and its hardware follow the chest rigidly. Nearby hoodie and strap vertices share
the chest anchor and blend back into the rest of the torso.
"""
from collections import defaultdict
from math import cos, hypot, radians, sin
from pathlib import Path
import json
import shutil
import struct
import sys
import tempfile

import bmesh
import bpy
from mathutils import Quaternion, Vector
from mathutils.bvhtree import BVHTree
from mathutils.kdtree import KDTree

BASE = Path(__file__).resolve().parents[2]
SOURCE = BASE / 'art/blender/runner.blend'
RIGGED = BASE / 'art/blender/runner_animated.blend'
MODEL = BASE / 'app/src/main/assets/models/runner_animated.glb'
TARGET_HEIGHT = 1.78
FORWARD, UP = Vector((0, -1, 0)), Vector((0, 0, 1))

# Joint positions in metres, measured from the overlapping segment shells of the
# reviewed design. Limb rows are for the left side; the right side mirrors X.
# (name, parent, head, tail, connected, local Z axis)
CENTRE_BONES = (
    ('root', None, (0, 0, 0), (0, 0, .25), False, FORWARD),
    ('pelvis', 'root', (0, 0, .655), (0, 0, .70), False, FORWARD),
    ('spine', 'pelvis', (0, 0, .70), (0, .005, .88), True, FORWARD),
    ('chest', 'spine', (0, .005, .88), (0, .007, 1.10), True, FORWARD),
    ('neck', 'chest', (0, .007, 1.10), (0, .005, 1.19), True, FORWARD),
    ('head', 'neck', (0, .005, 1.19), (0, .005, 1.52), True, FORWARD),
)
LIMB_BONES = (
    ('upper_arm', 'chest', (.200, 0, 1.030), (.268, .006, .881), False, FORWARD),
    ('forearm', 'upper_arm', (.268, .006, .881), (.333, -.050, .720), True, FORWARD),
    ('hand', 'forearm', (.333, -.050, .720), (.344, -.076, .606), True, FORWARD),
    ('thigh', 'pelvis', (.092, 0, .655), (.133, .010, .394), False, FORWARD),
    ('shin', 'thigh', (.133, .010, .394), (.157, .008, .120), True, FORWARD),
    ('foot', 'shin', (.157, .008, .120), (.165, -.150, .035), True, UP),
)
# Blend across the plane at each bone's head: (plane normal, half-width, shift along
# the normal). 'bisect' halves the bend, 'child' and 'parent' follow one bone's axis.
# The ankle plane sits inside the shoe collar so the lower shin follows the shoe.
JOINT_BLEND = {
    'spine': ('bisect', .04, 0), 'chest': ('bisect', .05, 0),
    'neck': ('bisect', .03, 0), 'head': ('bisect', .022, 0),
    'upper_arm': ('child', .045, 0), 'forearm': ('bisect', .105, 0), 'hand': ('bisect', .02, 0),
    'thigh': ('child', .06, 0), 'shin': ('bisect', .115, 0), 'foot': ('parent', .025, -.04),
}
CHAINS = {'torso': ('pelvis', 'spine', 'chest'), 'neck': ('chest', 'neck', 'head')}
for _side in 'LR':
    CHAINS['arm.' + _side] = ('chest',) + tuple(f'{b}.{_side}' for b in ('upper_arm', 'forearm', 'hand'))
    CHAINS['leg.' + _side] = ('pelvis',) + tuple(f'{b}.{_side}' for b in ('thigh', 'shin', 'foot'))

# Selection group -> ('rigid', bone) or ('chain', chain). The Spine group is split by island.
GROUP_RULES = {'Head': ('rigid', 'head'), 'Pelvis': ('rigid', 'pelvis')}
for _side in 'LR':
    GROUP_RULES.update({
        f'Foot.{_side}': ('rigid', f'foot.{_side}'),
        f'Thigh.{_side}': ('chain', f'leg.{_side}'), f'Shin.{_side}': ('chain', f'leg.{_side}'),
        f'UpperArm.{_side}': ('chain', f'arm.{_side}'), f'Forearm.{_side}': ('chain', f'arm.{_side}'),
        f'Hand.{_side}': ('chain', f'arm.{_side}'),
    })
NECK_AXIS, NECK_RADIUS, NECK_FLOOR = (0, .007), .1, 1.0
PACK_BACK_Y = .14       # Islands centred behind the back belong to the running pack.
PACK_ANCHOR = (.028, .080)  # Full chest weight and end of the falloff from the pack shell.
MAX_INFLUENCES = 4


# Stress poses: rotations in degrees about armature rest axes, applied in order.
# X is the runner's left, Y points back and Z up. Limbs that hang down swing forward
# under a negative X turn; upright bones lean forward under a positive one.
POSES = {
    'rest': {},
    'bent_knees': {
        'thigh.L': [('X', -55)], 'shin.L': [('X', 105)], 'foot.L': [('X', -45)],
        'thigh.R': [('X', -55)], 'shin.R': [('X', 105)], 'foot.R': [('X', -45)],
    },
    'raised_arms': {
        'upper_arm.L': [('Y', -85)], 'forearm.L': [('X', -25)],
        'upper_arm.R': [('X', -95)], 'forearm.R': [('X', -45)], 'hand.R': [('X', -30)],
    },
    'torso_twist': {
        'spine': [('Z', 12)], 'chest': [('Z', 18), ('Y', 6)],
        'neck': [('Z', -12)], 'head': [('Z', -10), ('X', 12)],
    },
    'neck_turn': {'neck': [('Z', 30), ('X', 15)]},
    'run_stride': {
        'pelvis': [('Z', -6)], 'spine': [('Z', 5)], 'chest': [('Z', 9)], 'head': [('Z', -6)],
        'thigh.L': [('X', -50)], 'shin.L': [('X', 85)], 'foot.L': [('X', -20)],
        'thigh.R': [('X', 25)], 'shin.R': [('X', 55)], 'foot.R': [('X', 35)],
        'upper_arm.L': [('X', 40)], 'forearm.L': [('X', -75)],
        'upper_arm.R': [('X', -45)], 'forearm.R': [('X', -95)],
    },
}
AXES = {'X': Vector((1, 0, 0)), 'Y': Vector((0, 1, 0)), 'Z': Vector((0, 0, 1))}

# Seam checks. Overlapping segments hide their capped ends inside each other; a pose
# must not pull a hidden end into view. Ends folded into a crease stay out of sight,
# so an end counts only if a ray toward one of the viewing directions escapes the
# body: the turntable preview and the raised chase camera. Equipment must not lift
# off the hoodie it was embedded in.
SEAMS = [('neck', 'head'), ('neck', 'torso'), ('torso', 'hips')]
for _side in 'LR':
    SEAMS += [(f'arm.{_side}', 'torso'), (f'arm.{_side}', f'hand.{_side}'),
              ('hips', f'leg.{_side}'), (f'leg.{_side}', f'shoe.{_side}')]
ATTACHMENTS = [('pack', 'torso')] + [
    (f'strap.{side}', target) for side in 'LR' for target in ('torso', 'pack')
]
EXPOSED_LIMIT = .006    # Metres a hidden end may show, or equipment may lift.
VIEW_RAYS = [Vector((cos(radians(e)) * sin(radians(a)), -cos(radians(e)) * cos(radians(a)), sin(radians(e))))
             for e in (-10, 10, 35, 60) for a in range(0, 360, 30)] + [Vector((0, 0, 1))]
SKIN_TOLERANCE = .001   # Metres between the Blender rig and the reimported GLB.


def require(condition, problem):
    if not condition:
        raise RuntimeError(problem)


def bone_table():
    rows = list(CENTRE_BONES)
    limb_names = {row[0] for row in LIMB_BONES}
    for side, sign in (('L', 1), ('R', -1)):
        for name, parent, head, tail, connected, z_axis in LIMB_BONES:
            parent = f'{parent}.{side}' if parent in limb_names else parent
            mirror = lambda p: (sign * p[0], p[1], p[2])
            rows.append((f'{name}.{side}', parent, mirror(head), mirror(tail), connected, z_axis))
    return rows


BONES = bone_table()
DEFORM_BONES = [row[0] for row in BONES if row[0] != 'root']


def joint_planes():
    """Plane point, normal and half-width for every joint that a weight chain crosses."""
    table = {row[0]: row for row in BONES}
    planes = {}
    for name, parent, head, tail, _, _ in BONES:
        if name.split('.')[0] not in JOINT_BLEND:
            continue
        mode, width, shift = JOINT_BLEND[name.split('.')[0]]
        child_dir = (Vector(tail) - Vector(head)).normalized()
        p_head, p_tail = Vector(table[parent][2]), Vector(table[parent][3])
        parent_dir = (p_tail - p_head).normalized()
        normal = {'bisect': (parent_dir + child_dir).normalized(),
                  'child': child_dir, 'parent': parent_dir}[mode]
        planes[name] = (Vector(head) + normal * shift, normal, width)
    return planes


def smoothstep(edge0, edge1, x):
    t = min(max((x - edge0) / (edge1 - edge0), 0.), 1.)
    return t * t * (3 - 2 * t)


def chain_weights(co, chain, planes):
    weights, carry = {}, 1.
    for parent, child in zip(chain, chain[1:]):
        point, normal, width = planes[child]
        past = smoothstep(-width, width, (co - point).dot(normal))
        weights[parent] = weights.get(parent, 0.) + carry * (1 - past)
        carry *= past
    weights[chain[-1]] = weights.get(chain[-1], 0.) + carry
    return weights


def islands_of(mesh):
    parent = list(range(len(mesh.vertices)))

    def find(i):
        while parent[i] != i:
            parent[i] = parent[parent[i]]
            i = parent[i]
        return i

    for poly in mesh.polygons:
        first = find(poly.vertices[0])
        for index in poly.vertices[1:]:
            root = find(index)
            if root != first:
                parent[root] = first
    found = {}
    for index in range(len(mesh.vertices)):
        found.setdefault(find(index), []).append(index)
    return sorted(found.values(), key=len, reverse=True)


def read_source(runner):
    mesh = runner.data
    require(runner.type == 'MESH' and runner.parent is None and not runner.modifiers, 'Expected a plain Runner mesh')
    require(runner.matrix_world.is_identity, 'Expected the Runner object at the origin with no transform')
    zs = [v.co.z for v in mesh.vertices]
    require(abs(min(zs)) < .001 and abs(max(zs) - TARGET_HEIGHT) < .005, 'Expected ground at Z=0 and height 1.78')
    require(len(mesh.materials) == 1 and 'UniformColors' in mesh.color_attributes, 'Expected one vertex-color material')
    names = {g.index: g.name for g in runner.vertex_groups}
    unknown = set(names.values()) - set(GROUP_RULES) - {'Spine'}
    require(not unknown, f'Unknown selection groups {sorted(unknown)}')
    group_of = []
    for vertex in mesh.vertices:
        member = [names[g.group] for g in vertex.groups if g.weight > 0]
        require(len(member) == 1, f'Vertex {vertex.index} has groups {member}')
        group_of.append(member[0])
    return group_of


def selection_islands(mesh, group_of):
    groups = defaultdict(list)
    for island in islands_of(mesh):
        group = group_of[island[0]]
        require(all(group_of[i] == group for i in island), f'Island spans selection groups near {group}')
        groups[group].append(island)
    return groups


def spine_kind(mesh, island):
    co = [mesh.vertices[i].co for i in island]
    radial = max(hypot(c.x - NECK_AXIS[0], c.y - NECK_AXIS[1]) for c in co)
    if radial < NECK_RADIUS and min(c.z for c in co) > NECK_FLOOR:
        return 'neck'
    if sum(c.y for c in co) / len(co) > PACK_BACK_Y:
        return 'pack'
    if min(c.y for c in co) < -.1 and max(c.y for c in co) > PACK_BACK_Y and min(abs(c.x) for c in co) > .05:
        return 'strap.' + ('L' if co[0].x > 0 else 'R')
    return 'torso'


def loft_rings(vertices, island):
    rings = defaultdict(list)
    for index in island:
        vertex = vertices[index]
        rings[round(vertex.co.z, 6)].append(vertex)
    result = [ring for _, ring in sorted(rings.items())]
    require(len(result) >= 2 and len({len(ring) for ring in result}) == 1, 'Expected a horizontal ring loft')
    return result


def strip_edges(rings, low_z, high_z):
    """Longitudinal edges to split for extra bend loops."""
    edges = []
    for lower, upper in zip(rings, rings[1:]):
        low, high = lower[0].co.z, upper[0].co.z
        if high <= low_z or low >= high_z:
            continue
        top = set(upper)
        edges.extend(e for v in lower for e in v.link_edges if e.other_vert(v) in top)
    require(edges, 'Expected edges running between adjacent rings')
    return edges


def stitch_limb(bm, upper, lower, group, joint):
    """Remove the overlapping caps and join the two garment sections."""
    layer = bm.verts.layers.deform.active
    colors = bm.loops.layers.float_color['UniformColors']
    for ring in upper + lower:
        for vertex in ring:
            vertex[layer].clear()
            vertex[layer][group] = 1.

    # Keep the fabric color of the strip at the lower edge of the upper section.
    cap = set(upper[0])
    band = next(face for v in upper[1] for face in v.link_faces if cap.intersection(face.verts))
    color = band.loops[0][colors].copy()
    bmesh.ops.delete(bm, geom=upper[0] + lower[-1], context='VERTS')
    hems = lower[-2] + upper[1]
    edges = sorted({edge for vertex in hems for edge in vertex.link_edges if edge.is_boundary},
                   key=lambda edge: edge.index)
    require(len(edges) == len(hems), 'Expected two open garment rims')
    bridge = bmesh.ops.bridge_loops(bm, edges=edges)
    require(bridge['faces'] and all(e.is_manifold for e in edges), 'Could not close the garment joint')
    for face in bridge['faces']:
        face.smooth = True
        for loop in face.loops:
            loop[colors] = color
    pivot = next(row[2][2] for row in LIMB_BONES if row[0] == joint)
    return strip_edges(lower[:-1] + upper[1:], pivot - .11, pivot + .11)


def color_key(color):
    return tuple(round(component, 6) for component in color)


def prepare_deformation_mesh(runner, group_of):
    mesh = runner.data
    islands = selection_islands(mesh, group_of)
    palette = {color_key(item.color): tuple(item.color) for item in mesh.color_attributes['UniformColors'].data}
    bm = bmesh.new()
    try:
        bm.from_mesh(mesh)
        vertices = list(bm.verts)
        bend_edges = []
        for side in 'LR':
            for top, bottom, joint in (('UpperArm', 'Forearm', 'forearm'), ('Thigh', 'Shin', 'shin')):
                top, bottom = f'{top}.{side}', f'{bottom}.{side}'
                upper = loft_rings(vertices, islands[top][0])
                lower = loft_rings(vertices, islands[bottom][0])
                bend_edges.extend(stitch_limb(bm, upper, lower, runner.vertex_groups[top].index, joint))
        neck, = (island for island in islands['Spine'] if spine_kind(mesh, island) == 'neck')
        bend_edges.extend(strip_edges(loft_rings(vertices, neck), 1.06, 1.22))
        bmesh.ops.subdivide_edges(bm, edges=bend_edges, cuts=5, use_grid_fill=True)
        # Bridging loops of different sizes can change their winding.
        bmesh.ops.recalc_face_normals(bm, faces=list(bm.faces))
        bm.to_mesh(mesh)
    finally:
        bm.free()
    # Subdivision can round the constant face colors differently at new corners.
    for item in mesh.color_attributes['UniformColors'].data:
        item.color = palette[color_key(item.color)]
    mesh.update()


def classify(runner, group_of):
    """Assign weighting rules and name the main shells used for pose checks."""
    mesh = runner.data
    selections = selection_islands(mesh, group_of)
    spine = defaultdict(list)
    for island in selections['Spine']:
        spine[spine_kind(mesh, island)].append(island)
    require(all(len(spine[kind]) == 1 for kind in ('neck', 'strap.L', 'strap.R')),
            'Expected one neck island and one shoulder strap per side')
    require(spine['pack'] and len(spine['pack'][0]) > 150,
            'Expected the running pack behind the back')

    rules = [GROUP_RULES.get(group) for group in group_of]
    for kind, islands in spine.items():
        rule = {'neck': ('chain', 'neck'), 'pack': ('rigid', 'chest')}.get(kind, ('pack_anchor', 'torso'))
        for island in islands:
            for i in island:
                rules[i] = rule

    # Named shells for the seam checks: the main loft of each segment.
    head_loft = min((i for i in selections['Head'] if len(i) >= 200),
                    key=lambda i: min(mesh.vertices[j].co.z for j in i))
    parts = {kind: spine[kind][:1] for kind in ('torso', 'neck', 'pack', 'strap.L', 'strap.R')}
    parts.update(hips=selections['Pelvis'][:1], head=[head_loft])
    for side in 'LR':
        parts.update({
            f'arm.{side}': selections[f'UpperArm.{side}'][:1],
            f'leg.{side}': selections[f'Thigh.{side}'][:1],
            f'shoe.{side}': [i for i in selections[f'Foot.{side}'] if len(i) >= 48],
            f'hand.{side}': selections[f'Hand.{side}'][:1],
        })
    summary = {kind: sum(map(len, islands)) for kind, islands in spine.items()}
    return rules, parts, summary


def compute_weights(mesh, rules, polygons_by_island, parts):
    planes = joint_planes()
    pack = Shells([v.co for v in mesh.vertices], polygons_by_island, {'pack': parts['pack']})
    result = []
    for vertex, (mode, target) in zip(mesh.vertices, rules):
        if mode == 'rigid':
            weights = {target: 1.}
        else:
            weights = chain_weights(vertex.co, CHAINS[target], planes)
        if mode == 'pack_anchor':
            proximity = 1 - smoothstep(*PACK_ANCHOR, pack.signed('pack', vertex.co))
            # Keep the hoodie hem following the hips below the pack contact.
            anchor = proximity * smoothstep(.715, .777, vertex.co.z)
            weights = {bone: weight * (1 - anchor) for bone, weight in weights.items()}
            weights['chest'] += anchor
        kept = sorted(((b, w) for b, w in weights.items() if w > 1e-4), key=lambda bw: -bw[1])[:MAX_INFLUENCES]
        total = sum(w for _, w in kept)
        result.append([(b, w / total) for b, w in kept])
    return result


def build_rig(runner):
    data = bpy.data.armatures.new('RunnerRig')
    rig = bpy.data.objects.new('RunnerRig', data)
    for collection in runner.users_collection:
        collection.objects.link(rig)
    rig.show_in_front = True
    bpy.context.view_layer.objects.active = rig
    rig.select_set(True)
    bpy.ops.object.mode_set(mode='EDIT')
    for name, parent, head, tail, connected, z_axis in BONES:
        bone = data.edit_bones.new(name)
        bone.head, bone.tail = head, tail
        bone.align_roll(z_axis)
        bone.use_deform = name != 'root'
        if parent:
            bone.parent = data.edit_bones[parent]
            bone.use_connect = connected
    bpy.ops.object.mode_set(mode='OBJECT')
    return rig


def bind(runner, rig, weights):
    runner.vertex_groups.clear()   # The selection groups stay in runner.blend.
    groups = {name: runner.vertex_groups.new(name=name) for name in DEFORM_BONES}
    for index, influences in enumerate(weights):
        for bone, weight in influences:
            groups[bone].add([index], weight, 'REPLACE')
    runner.parent = rig
    runner.matrix_parent_inverse.identity()
    modifier = runner.modifiers.new('Skeleton', 'ARMATURE')
    modifier.object = rig
    modifier.use_vertex_groups, modifier.use_bone_envelopes = True, False


def apply_pose(rig, pose):
    for bone in rig.pose.bones:
        bone.rotation_mode = 'QUATERNION'
        bone.rotation_quaternion = (1, 0, 0, 0)
        bone.location, bone.scale = (0, 0, 0), (1, 1, 1)
    for name, turns in pose.items():
        bone = rig.pose.bones[name]
        rest = bone.bone.matrix_local.to_3x3()
        turn = Quaternion()
        for axis, degrees in turns:
            turn = Quaternion(AXES[axis], radians(degrees)) @ turn
        bone.rotation_quaternion = (rest.inverted() @ turn.to_matrix() @ rest).to_quaternion()
    bpy.context.view_layer.update()


def posed_positions(mesh_object):
    evaluated = mesh_object.evaluated_get(bpy.context.evaluated_depsgraph_get())
    matrix = evaluated.matrix_world
    return [matrix @ v.co for v in evaluated.data.vertices]


class Shells:
    """Closed-shell inside tests for the named parts in one pose."""

    RAYS = [Vector(d).normalized() for d in ((.267, .534, .802), (-.802, .267, .534), (.534, -.802, .267))]

    def __init__(self, positions, polygons_by_island, parts):
        self.trees = {name: [BVHTree.FromPolygons(positions, polygons_by_island[id(i)]) for i in islands]
                      for name, islands in parts.items()}

    @classmethod
    def inside(cls, tree, co):
        # From inside a closed shell, the first face along a ray faces away from the point.
        exits = 0
        for ray in cls.RAYS:
            hit, normal, _, _ = tree.ray_cast(co, ray)
            exits += hit is not None and normal.dot(ray) > 0
        return exits >= 2

    def signed(self, name, co):
        best = float('inf')
        for tree in self.trees[name]:
            location, _, _, distance = tree.find_nearest(co)
            if location is None:
                continue
            if self.inside(tree, co):
                return -distance
            best = min(best, distance)
        return best

    def covered(self, co, skip):
        return any(self.signed(name, co) < 0 for name in self.trees if name not in skip)

    def visible(self, co):
        trees = [tree for group in self.trees.values() for tree in group]
        return any(all(tree.ray_cast(co + ray * 1e-4, ray)[0] is None for tree in trees) for ray in VIEW_RAYS)


def seam_report(rest, posed, polygons_by_island, parts, caps):
    """Largest distance a pose pulls hidden overlap outside every body shell."""
    before, after = Shells(rest, polygons_by_island, parts), Shells(posed, polygons_by_island, parts)

    def hidden_ends(inner, outer):
        # A segment end is a cap that sits mostly inside its neighbour at rest. A cap
        # that is mostly visible, like the rim of the shoe collar, is a design surface.
        members = {i for island in parts[inner] for i in island}
        ends = set()
        for cap in caps:
            if cap[0] in members:
                hidden = [i for i in cap if before.signed(outer, rest[i]) < -1e-4]
                if 2 * len(hidden) >= len(cap):
                    ends.update(hidden)
        return ends

    def exposed(inner, outer, only=None, seen=False):
        worst = 0.
        for island in parts[inner]:
            for index in island:
                if only is not None and index not in only or before.signed(outer, rest[index]) >= -1e-4:
                    continue
                gap = after.signed(outer, posed[index])
                if gap > worst and not after.covered(posed[index], {inner, outer}):
                    if not seen or after.visible(posed[index]):
                        worst = gap
        return worst

    report = {f'{a}/{b} ends': max(exposed(a, b, hidden_ends(a, b), True), exposed(b, a, hidden_ends(b, a), True))
              for a, b in SEAMS}
    report.update({f'{a}/{b} lift': exposed(a, b) for a, b in ATTACHMENTS})
    return report


def configure_review_render(scene):
    scene.render.engine = 'BLENDER_WORKBENCH'
    shading = scene.display.shading
    shading.light, shading.color_type = 'STUDIO', 'VERTEX'
    shading.show_specular_highlight = False
    scene.view_settings.view_transform = 'Standard'
    scene.world = bpy.data.worlds.new('Review')
    scene.world.color = (.62, .66, .72)
    scene.render.image_settings.file_format = 'PNG'
    camera = bpy.data.objects.new('Review Camera', bpy.data.cameras.new('Review Camera'))
    scene.collection.objects.link(camera)
    camera.data.type = 'ORTHO'
    camera.rotation_euler = (radians(90), 0, 0)
    scene.camera = camera


# Review sheets: (suffix, lowest Z, highest Z, half width) in metres. Each sheet tiles
# the front, right side, back and left side views in a 2 x 2 grid.
SHEETS = (('', 0, 1.84, .62), ('_legs', 0, .86, .5), ('_torso', .55, 1.3, .7), ('_neck', .95, 1.8, .45))
VIEW_ANGLES = (0, 90, 180, -90)
TILE_WIDTH = 800


def render_sheet(scene, runner, path, low, high, half_width):
    import numpy
    depsgraph = bpy.context.evaluated_depsgraph_get()
    posed = bpy.data.meshes.new_from_object(runner.evaluated_get(depsgraph),
                                            preserve_all_data_layers=True, depsgraph=depsgraph)
    view = bpy.data.objects.new('Review', posed)
    scene.collection.objects.link(view)
    runner.hide_render = True
    width, height = TILE_WIDTH, round(TILE_WIDTH * (high - low) / (2 * half_width))
    scene.render.resolution_x, scene.render.resolution_y = width, height
    scene.camera.data.ortho_scale = 2 * max(half_width, (high - low) / 2)
    scene.camera.location = (0, -10, (low + high) / 2)
    sheet = numpy.zeros((2 * height, 2 * width, 4), dtype=numpy.float32)
    tile_path = path.with_name(path.stem + '.tile.png')
    for index, angle in enumerate(VIEW_ANGLES):
        view.rotation_euler = (0, 0, radians(angle))
        scene.render.filepath = str(tile_path)
        bpy.ops.render.render(write_still=True)
        image = bpy.data.images.load(str(tile_path))
        pixels = numpy.empty(width * height * 4, dtype=numpy.float32)
        image.pixels.foreach_get(pixels)
        bpy.data.images.remove(image)
        row, column = divmod(index, 2)   # Image rows start at the bottom.
        sheet[(1 - row) * height:(2 - row) * height, column * width:(column + 1) * width] = pixels.reshape(height, width, 4)
    tile_path.unlink()
    output = bpy.data.images.new(path.stem, 2 * width, 2 * height, alpha=True)
    output.pixels.foreach_set(sheet.ravel())
    output.filepath_raw, output.file_format = str(path), 'PNG'
    output.save()
    bpy.data.images.remove(output)
    runner.hide_render = False
    bpy.data.objects.remove(view)
    bpy.data.meshes.remove(posed)


def export_glb(rig, runner, path):
    for ob in bpy.context.view_layer.objects:
        ob.select_set(ob in (rig, runner))
    bpy.context.view_layer.objects.active = rig
    bpy.ops.export_scene.gltf(
        filepath=str(path), export_format='GLB', use_selection=True,
        export_yup=True, export_animations=False, export_materials='EXPORT',
        export_normals=True, export_vertex_color='MATERIAL',
        export_skins=True, export_influence_nb=MAX_INFLUENCES, export_all_influences=False,
        export_def_bones=False, export_rest_position_armature=True,
    )
    data = path.read_bytes()
    magic, version, size, json_size, chunk = struct.unpack_from('<4sIII4s', data)
    require((magic, version, size, chunk) == (b'glTF', 2, len(data), b'JSON'), 'Invalid GLB container')
    doc = json.loads(data[20:20 + json_size])
    require(len(doc.get('skins', [])) == 1 and not doc.get('animations'), 'Expected one skin and no clips')
    names = {doc['nodes'][j]['name'] for j in doc['skins'][0]['joints']}
    require(names == {row[0] for row in BONES}, f'Unexpected joints {sorted(names)}')
    primitives = doc['meshes'][0]['primitives']
    require(len(doc['meshes']) == 1 and len(primitives) == 1, 'Expected one mesh primitive')
    require({'COLOR_0', 'JOINTS_0', 'WEIGHTS_0'} <= set(primitives[0]['attributes']), 'Missing colors or skin attributes')
    require(not doc.get('images'), 'Unexpected texture dependency')
    return doc


def vertex_colors(mesh, name):
    """(vertex index, linear RGB) for every corner or point of a color attribute."""
    attr = mesh.color_attributes[name]
    if attr.domain == 'POINT':
        return [(i, tuple(attr.data[i].color[:3])) for i in range(len(mesh.vertices))]
    require(attr.domain == 'CORNER', f'Unsupported color domain {attr.domain}')
    return [(loop.vertex_index, tuple(attr.data[loop.index].color[:3])) for loop in mesh.loops]


def verify_reimport(path, source):
    """Reimport the GLB into an empty file and compare it with the Blender source."""
    bpy.ops.wm.read_factory_settings(use_empty=True)
    bpy.ops.import_scene.gltf(filepath=str(path), disable_bone_shape=True)
    rigs = [ob for ob in bpy.data.objects if ob.type == 'ARMATURE']
    meshes = [ob for ob in bpy.data.objects if ob.type == 'MESH']
    require(len(rigs) == 1 and len(meshes) == 1, 'Expected one armature and one mesh after reimport')
    rig, runner = rigs[0], meshes[0]
    require(any(m.type == 'ARMATURE' and m.object == rig for m in runner.modifiers), 'Mesh is not skinned to the rig')

    # Joints: names, hierarchy and pivots.
    bones = rig.data.bones
    require({b.name for b in bones} == set(source['parents']), 'Joint names changed in the GLB')
    for bone in bones:
        require((bone.parent.name if bone.parent else None) == source['parents'][bone.name], f'{bone.name} parent changed')
        pivot = rig.matrix_world @ bone.head_local
        require((pivot - source['heads'][bone.name]).length < 1e-4, f'{bone.name} pivot moved')

    # Weights: every vertex has one to four normalised influences from deform bones.
    names = {g.index: g.name for g in runner.vertex_groups}
    extra = set(names.values()) - set(source['parents'])
    require(not extra, f'Unexpected vertex groups {sorted(extra)}')
    per_bone = dict.fromkeys(DEFORM_BONES, 0)
    for vertex in runner.data.vertices:
        influences = [(names[g.group], g.weight) for g in vertex.groups if g.weight > 0]
        require(1 <= len(influences) <= MAX_INFLUENCES, f'Vertex {vertex.index} has {len(influences)} influences')
        require(abs(sum(w for _, w in influences) - 1) < 2e-3, f'Vertex {vertex.index} weights do not sum to 1')
        for name, _ in influences:
            require(name in per_bone, f'Vertex {vertex.index} is weighted to {name}')
            per_bone[name] += 1
    unused = sorted(name for name, n in per_bone.items() if n == 0)
    require(not unused, f'Bones without skin {unused}')

    # Match every imported vertex to the source vertex at the same rest position.
    require(rig.matrix_world.is_identity, 'Expected the reimported rig at the origin')
    apply_pose(rig, {})
    rest = posed_positions(runner)
    tree = KDTree(len(source['rest']))
    for i, co in enumerate(source['rest']):
        tree.insert(co, i)
    tree.balance()
    candidates = []
    for co in rest:
        found = tree.find_n(co, 4)
        near = [index for _, index, distance in found if distance < 1e-4]
        require(near, 'Imported vertex has no matching source vertex')
        candidates.append(near)
    zs = [co.z for co in rest]
    require(abs(min(zs)) < .001 and abs(max(zs) - TARGET_HEIGHT) < .005, 'Rest pose lost the ground pivot or height')

    # Colors: each imported vertex keeps a color the source used at that vertex.
    require(len(runner.data.materials) == 1 and len(runner.data.color_attributes) >= 1, 'Missing material or colors')
    worst_color = 0.
    for index, color in vertex_colors(runner.data, runner.data.color_attributes[0].name):
        error = min(max(abs(a - b) for a, b in zip(color, known))
                    for near in candidates[index] for known in source['colors'][near])
        worst_color = max(worst_color, error)
    require(worst_color < 2e-3, f'Vertex colors changed by {worst_color:.4f}')

    # Skin: the GLB deforms like the Blender rig in every stress pose.
    skin_error = {}
    for name, pose in POSES.items():
        apply_pose(rig, pose)
        posed = posed_positions(runner)
        expected = source['poses'][name]
        skin_error[name] = max(min((co - expected[i]).length for i in near) for co, near in zip(posed, candidates))
        require(skin_error[name] < SKIN_TOLERANCE, f'{name}: GLB skin differs by {skin_error[name] * 1000:.2f} mm')
    return {'vertices': len(rest), 'per_bone': per_bone, 'colors': worst_color, 'skin_error': skin_error,
            'joints': len(bones)}


def parse_args():
    args = sys.argv[sys.argv.index('--') + 1:] if '--' in sys.argv else []
    renders = None
    if args:
        require(len(args) == 2 and args[0] == '--renders', 'Usage: -- --renders DIRECTORY')
        renders = Path(args[1]).resolve()
        renders.mkdir(parents=True, exist_ok=True)
    return renders


def main():
    if not bpy.app.background:
        raise RuntimeError('Please run in a new Blender process with --background')
    renders = parse_args()
    bpy.ops.wm.open_mainfile(filepath=str(SOURCE), load_ui=False)
    bpy.context.preferences.filepaths.save_version = 0
    runner = bpy.data.objects['Runner']
    prepare_deformation_mesh(runner, read_source(runner))
    rules, parts, spine_summary = classify(runner, read_source(runner))
    mesh = runner.data
    polygons_by_island = {}
    for islands in parts.values():
        for island in islands:
            members = set(island)
            polygons_by_island[id(island)] = [tuple(p.vertices) for p in mesh.polygons if p.vertices[0] in members]
    weights = compute_weights(mesh, rules, polygons_by_island, parts)
    rig = build_rig(runner)
    bind(runner, rig, weights)
    print('Spine group split', spine_summary)

    with tempfile.TemporaryDirectory() as folder:
        folder = Path(folder)
        blend = folder / RIGGED.name
        bpy.ops.wm.save_as_mainfile(filepath=str(blend), copy=True)

        caps = [tuple(poly.vertices) for poly in mesh.polygons if len(poly.vertices) > 4]
        source = {
            'parents': {b.name: b.parent.name if b.parent else None for b in rig.data.bones},
            'heads': {b.name: rig.matrix_world @ b.head_local for b in rig.data.bones},
            'colors': [set() for _ in mesh.vertices],
            'poses': {},
        }
        for index, color in vertex_colors(mesh, 'UniformColors'):
            source['colors'][index].add(color)
        if renders:
            configure_review_render(bpy.context.scene)
        seams = {}
        for name, pose in POSES.items():
            apply_pose(rig, pose)
            positions = posed_positions(runner)
            source['poses'][name] = positions
            if name == 'rest':
                source['rest'] = positions
            else:
                seams[name] = seam_report(source['rest'], positions, polygons_by_island, parts, caps)
            for suffix, low, high, half_width in SHEETS if renders else ():
                render_sheet(bpy.context.scene, runner, renders / f'pose_{name}{suffix}.png', low, high, half_width)
        apply_pose(rig, {})

        glb = folder / MODEL.name
        doc = export_glb(rig, runner, glb)
        result = verify_reimport(glb, source)

        print('Seam check: hidden segment ends shown and equipment lift (mm)')
        failures = []
        for name, report in seams.items():
            worst = max(report, key=report.get)
            print(f'  {name:12s} worst {worst:28s} {report[worst] * 1000:5.1f} |',
                  ', '.join(f'{k} {v * 1000:.1f}' for k, v in report.items() if v > .001))
            failures += [f'{name} {k}' for k, v in report.items() if v > EXPOSED_LIMIT]
        require(not failures, f'Seams open by more than {EXPOSED_LIMIT * 1000:.0f} mm: {failures}')

        RIGGED.parent.mkdir(parents=True, exist_ok=True)
        MODEL.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(blend, RIGGED)
        shutil.copyfile(glb, MODEL)

    print('Joints', result['joints'], '| exported vertices', result['vertices'],
          '| triangles', sum(doc['accessors'][p['indices']]['count'] for p in doc['meshes'][0]['primitives']) // 3)
    print('Skinned vertices per bone', ', '.join(f'{k} {v}' for k, v in result['per_bone'].items()))
    print('GLB vs Blender skin error (mm)', ', '.join(f'{k} {v * 1000:.3f}' for k, v in result['skin_error'].items()))
    print('Wrote', RIGGED, RIGGED.stat().st_size, 'bytes')
    print('Wrote', MODEL, MODEL.stat().st_size, 'bytes')


if __name__ == '__main__':
    main()
