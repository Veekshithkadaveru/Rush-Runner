"""Generate RushRunner's first original character. Run this file via Blender's --python option.

Authoring coordinates are Z up and -Y forward. GLB export maps them to +Y up,
+Z forward. The origin is on the ground, halfway between the shoes. Named
vertex groups are selection aids for later rigging. This is a stationary model.
"""
from pathlib import Path
from math import cos, sin, pi, copysign
import json
import struct

import bpy
import bmesh
from mathutils import Vector

BASE = Path(__file__).resolve().parents[2]
SOURCE = BASE / 'art/blender/runner.blend'
MODEL = BASE / 'app/src/main/assets/models/runner.glb'
SHADOW = MODEL.with_name('runner_shadow.glb')
TARGET_HEIGHT = 1.78

# One vertex-color material keeps the exported mesh to a single primitive.
C = dict(
    hair='241D34', hair_fade='2C2237', hair2='34263B', hair3='493044',
    face='B96340', skin='D68554', cheek='BA5C42', lip='712D29',
    nose='C97247', ear='893B30', ink='171427', white='FFF5D9',
    iris='52322A', pupil='190F1F',
    orange='FF6922', saffron='FF9330', ochre='D64112', amber='FFBD43',
    butter='FFE48A', coral='FE4E26',
    night='101B35', black='0B1428', navy='202D48', slate='2A4057',
    steel='40566F', smoke='7996A3',
    teal='00888A', mint='48E0C5', cyan='00B8AD', petrol='075361',
    aqua='AFFFF0', sole='FFF0CD', gold='FFCC39', grey='CBDAD5'
)
V, F, COLORS, SMOOTH, GROUPS = [], [], [], [], {}
part = 'Spine'


def pt(p):
    i = len(V)
    V.append(tuple(p))
    GROUPS.setdefault(part, []).append(i)
    return i


def face(ids, color, smooth=False):
    F.append(tuple(ids))
    COLORS.append(color)
    SMOOTH.append(smooth)


def bridge(a, b, color, smooth):
    for i in range(len(a)):
        j = (i + 1) % len(a)
        face((a[i], a[j], b[j], b[i]), color, smooth)


def signed(x, e):
    return copysign(abs(x) ** e, x)


def loft(rows, color, n=14, e=1., turn=0., smooth=True):
    """Horizontal rounded rectangular or elliptical rings (z, x, y, rx, ry)."""
    ca, sa = cos(turn), sin(turn)
    prev = None
    for idx, (z, x, y, w, d) in enumerate(rows):
        ring = []
        for j in range(n):
            a = 2*pi*j/n
            u, v = w*signed(cos(a), e), d*signed(sin(a), e)
            ring.append(pt((x + u*ca-v*sa, y + v*ca+u*sa, z)))
        if prev is None:
            face(reversed(ring), color if isinstance(color,str) else color[0])
        else:
            bridge(prev,ring,color if isinstance(color,str) else color[idx-1],smooth)
        prev = ring
    face(prev, color if isinstance(color,str) else color[-1])


def block(x,y,z,w,d,h,r,color,turn=0.,smooth=True):
    r = min(r,w*.42,d*.42,h*.42)
    loft([(z-h/2,x,y,w/2-r,d/2-r),(z-h/2+r,x,y,w/2,d/2),
          (z+h/2-r,x,y,w/2,d/2),(z+h/2,x,y,w/2-r,d/2-r)],
          color,12,.28,turn,smooth)


def ball(pos, rad, color, n=12, m=7, roll=0., smooth=True):
    x,y,z = pos
    rx,ry,rz = rad
    c, s = cos(roll),sin(roll)
    prev=None
    for j in range(m+1):
        a = -pi/2 + pi*j/m
        if j in [0,m]:
            ring = [pt((x + s*rz*sin(a),y,z+c*rz*sin(a)))]
        else:
            ring=[]
            for i in range(n):
                b=2*pi*i/n
                u,v,h = rx*cos(a)*cos(b),ry*cos(a)*sin(b),rz*sin(a)
                ring.append(pt((x+c*u+s*h,y+v,z-s*u+c*h)))
        if prev is not None:
            if len(prev)==1:
                for i in range(n): face([prev[0],ring[(i+1)%n],ring[i]],color,smooth)
            elif len(ring)==1:
                for i in range(n): face([prev[i],prev[(i+1)%n],ring[0]],color,smooth)
            else:
                bridge(prev,ring,color,smooth)
        prev=ring


def tube(points, widths, color, n=8, smooth=True):
    pts=[Vector(p) for p in points]
    if isinstance(widths,(float,int)): widths=[widths]*len(points)
    prev=None
    for i,(p,r) in enumerate(zip(pts,widths)):
        axis=(pts[min(i+1,len(pts)-1)]-pts[max(i-1,0)]).normalized()
        if i==0:
            ref=Vector((0,1,0)) if abs(axis.y)<.91 else Vector((1,0,0))
        ref=(ref-axis*ref.dot(axis)).normalized()
        ortho=axis.cross(ref)
        ring=[pt(p + r*(ref*cos(j*2*pi/n)+ortho*sin(j*2*pi/n))) for j in range(n)]
        if prev is None: face(reversed(ring),color)
        else: bridge(prev,ring,color,smooth)
        prev=ring
    face(prev,color)


def bar(a,b,r,color,n=8):
    tube([a,b],r,color,n)


def cutout(x,y,z,coords,d,color):
    bottom, top = [[pt((x+px,y+dy,z+pz)) for px,pz in coords] for dy in (-d*.5,d*.5)]
    face(bottom,color)
    face(reversed(top),color)
    bridge(bottom,top,color,False)


def flash(x,y,z,width,color,side=1):
    # Small skewed lightning patch, pointing downward.
    cutout(x,y,z,[(u*width*side,v*width) for u,v in
      [(.02,.8),(-.5,-.03),(-.09,-.03),(-.32,-.8),(.53,.15),(.10,.15),(.41,.8)]],.009,color)


def limb(s,rows,col,n=12,e=1.,turn=0.,smooth=True):
    loft([(z,s*x,y,w,d) for z,x,y,w,d in rows],col,n,e,turn,smooth)


def shoes(s):
    a = s*.13
    # Layered running shoes with cream midsole, high cuffs and crossed laces.
    limb(s,[(0,.235,-.052,.107,.202),(.018,.235,-.052,.121,.215),
            (.042,.235,-.052,.122,.217),(.082,.235,-.052,.125,.217),
            (.09,.235,-.052,.121,.21)],['petrol','teal','sole','grey'],16,.54,a)
    limb(s,[(.082,.235,-.052,.12,.207),(.12,.235,-.05,.119,.204),
            (.144,.235,-.044,.115,.195),(.175,.233,-.017,.11,.162),
            (.209,.225,.015,.102,.121),(.234,.224,.02,.10,.105)],
            ['navy','navy','slate','teal','petrol'],16,.58,a)
    limb(s,[(.088,.252,-.18,.107,.082),(.11,.252,-.18,.112,.087),
            (.145,.25,-.169,.106,.083),(.157,.25,-.156,.092,.066)],'sole',12,.48,a)
    limb(s,[(.191,.228,.019,.107,.118),(.22,.225,.019,.111,.12),
            (.247,.224,.021,.108,.108),(.255,.224,.021,.094,.095)],
            ['cyan','orange','amber'],12,.72,a)
    block(s*.206,.146,.157,.103,.025,.123,.009,'orange',a)
    for i in range(3):
        y,z = -.167+.035*i,.174+.019*i
        bar((s*(.24-.061),y-.007,z),(s*(.24+.061),y+.007,z+.005),.0125,'white',6)
    bar((s*.34,-.13,.103),(s*.343,.037,.165),.016,'mint',6)
    block(s*.211,.162,.16,.063,.011,.017,.004,'butter',a)


def lower_body():
    global part
    part='Pelvis'
    loft([(.845,0,0,.178,.109),(.911,0,0,.258,.158),
          (1.08,0,.01,.221,.15)],'night',16,.8)
    for s,lr in [(-1,'R'),(1,'L')]:
        part='Foot.'+lr
        shoes(s)
        part='Shin.'+lr
        limb(s,[(.21,.224,.012,.083,.094),(.246,.224,.009,.088,.095),
                (.285,.221,.001,.087,.092),(.304,.219,0,.092,.10),
                (.331,.22,.005,.105,.115),(.41,.21,.009,.116,.121),
                (.51,.204,.001,.112,.111),(.606,.183,-.013,.117,.129)],
                ['night','navy','cyan','night','navy','navy','night'],12,.9)
        part='Thigh.'+lr
        limb(s,[(.518,.197,-.018,.102,.115),(.577,.186,-.016,.119,.134),
                (.624,.179,-.007,.131,.135),(.77,.16,.006,.14,.153),
                (.92,.134,.004,.14,.164),(1.038,.12,.008,.13,.146)],'night',14,.83)
        block(.261*s,-.064,.78,.112,.146,.172,.023,'navy',s*.27)
        block(.266*s,-.067,.838,.118,.15,.05,.011,'slate',s*.27)
        bar((.27*s,-.144,.835),(.304*s,-.124,.835),.01,'orange',6)
        tube([(.304*s,-.012,.64),(.302*s,.01,.72),(.285*s,.025,.89)],.012,'teal',6)
        # A small reflective tab on each calf for the chase camera.
        bar((s*.17,.118,.416),(s*.239,.125,.433),.011,'steel',6)


def body():
    global part
    part='Spine'
    loft([(.978,0,0,.233,.147),(1.006,0,0,.247,.153),(1.06,0,.002,.25,.166),
          (1.098,0,0,.279,.186),(1.176,0,0,.265,.188),
          (1.30,0,0,.248,.169),(1.449,0,-.003,.28,.192),
          (1.548,0,.002,.286,.178),(1.6,0,.008,.19,.133)],
         ['night','navy','ochre','orange','orange','orange','saffron','orange'],18,.88)
    loft([(1.516,0,.01,.128,.122),(1.735,0,.012,.114,.105)],'skin',12)
    # The folded, double-thickness hood sits behind the head.
    loft([(1.39,0,.132,.173,.13),(1.43,0,.145,.272,.154),
          (1.519,0,.105,.339,.23),(1.606,0,.08,.349,.251),
          (1.66,0,.085,.311,.24),(1.676,0,.091,.255,.209)],
          ['ochre','orange','orange','saffron','amber'],18,.87)
    for s in [-1,1]:
        tube([(s*.277,.07,1.607),(s*.237,-.065,1.612),
              (s*.145,-.147,1.57),(s*.035,-.169,1.533)],
            [.071,.081,.067,.035],'saffron',10)
        tube([(s*.074,-.203,1.543),(s*.07,-.206,1.474),
              (s*.088,-.202,1.39+s*.008)],.009,'sole',6)
        bar((s*.088,-.202,1.397+s*.008),(s*.09,-.2,1.352+s*.008),.012,'petrol',6)
        tube([(s*.18,-.141,1.234),(s*.105,-.178,1.148),
              (s*.101,-.18,1.096)],.012,'ochre',6)
    tube([(0,-.158,1.06),(0,-.188,1.12),(0,-.174,1.306),
          (0,-.199,1.44),(0,-.18,1.555)],.01,'ochre',6)
    block(0,-.207,1.478,.025,.017,.061,.005,'slate')
    # A small crest on one side of the chest.
    block(.147,-.165,1.407,.067,.027,.104,.011,'petrol',.38)
    flash(.143,-.184,1.411,.043,'gold')


def arms(s,lr):
    global part
    part='UpperArm.'+lr
    limb(s,[(1.236,.389,.009,.095,.098),(1.286,.373,.013,.112,.117),
            (1.36,.347,.012,.107,.116),(1.455,.312,.01,.125,.131),
            (1.523,.29,0,.112,.112),(1.554,.28,0,.081,.088),
            (1.565,.277,0,.033,.058)],
         ['ochre','orange','orange','saffron','saffron','saffron'],12)
    # Trim on sleeve.
    limb(s,[(1.35,.349,.011,.111,.118),(1.363,.346,.011,.115,.122),
            (1.39,.337,.01,.117,.128),(1.404,.332,.01,.12,.124)],
            ['ochre','amber','butter'],12)
    part='Forearm.'+lr
    limb(s,[(1.016,.475,-.072,.071,.073),(1.052,.467,-.067,.082,.087),
            (1.08,.461,-.058,.089,.09),(1.094,.456,-.054,.102,.108),
            (1.177,.42,-.023,.104,.11),(1.24,.393,.001,.103,.111),
            (1.281,.375,.011,.104,.109)],
          ['navy','petrol','teal','orange','orange','orange'],12)
    part='Hand.'+lr
    limb(s,[(.865,.491,-.109,.058,.064),(.888,.496,-.106,.075,.078),
            (.934,.496,-.102,.081,.087),(.994,.488,-.09,.085,.091),
            (1.042,.474,-.073,.061,.07)],['skin','skin','navy','night'],12,.8)
    ball((s*.453,-.174,.958),(.043,.043,.056),'skin',8,5,-s*.4)
    bar((s*.576,-.127,.973),(s*.571,-.072,.973),.012,'cyan',6)
    if s==-1:
        block(-.547,-.111,1.056,.036,.083,.074,.012,'night',-.2)
        block(-.567,-.116,1.056,.012,.055,.047,.005,'mint',-.2)


def pack():
    global part
    part = 'Spine'
    for s in (-1,1):
        tube([(s*.145, .247, 1.449), (s*.239, .114, 1.548),
              (s*.245, .002, 1.584), (s*.227, -.111, 1.541),
              (s*.194, -.174, 1.444), (s*.178, -.166, 1.341),
              (s*.237, -.103, 1.233), (s*.266, .025, 1.175),
              (s*.161, .236, 1.145)],
             [.029, .032, .043, .039, .033, .028, .028, .027, .025], 'petrol', 9)
        tube([(s*.238, -.099, 1.555), (s*.214, -.174, 1.477),
              (s*.198, -.183, 1.439)], [.006, .010, .006], 'mint', 6)
        block(s*.18, -.192, 1.345, .059, .025, .048, .008, 'slate', s*.47)
        block(s*.178, -.207, 1.35, .033, .012, .012, .004, 'grey', s*.47)

    # The shell tapers into the base and shoulders of the running pack.
    loft([(1.015, 0, .235, .095, .063), (1.060, 0, .246, .145, .102),
          (1.126, 0, .263, .190, .127), (1.217, 0, .274, .215, .144),
          (1.337, 0, .275, .219, .154), (1.417, 0, .267, .193, .137),
          (1.481, 0, .263, .151, .103), (1.525, 0, .272, .076, .061)],
         ['night', 'petrol', 'petrol', 'petrol', 'teal', 'teal', 'petrol'], 24, .70)
    loft([(1.065, .004, .318, .080, .050), (1.090, .006, .362, .117, .052),
          (1.151, .007, .385, .157, .054), (1.245, .006, .401, .179, .055),
          (1.326, -.006, .402, .176, .063), (1.399, -.013, .375, .145, .066),
          (1.457, -.012, .343, .099, .049)],
         ['petrol', 'teal', 'teal', 'teal', 'teal', 'teal'], 24, .57)
    tube([(-.062, .314, 1.478), (-.049, .347, 1.544),
          (0, .359, 1.562), (.049, .347, 1.544), (.062, .314, 1.478)],
         .015, 'night')

    # Follow the outer pocket with a diagonal zipper and a gold pull tab.
    zipper = [(-.148, .447, 1.256), (-.101, .460, 1.284), (-.037, .469, 1.322),
              (.044, .461, 1.360), (.088, .445, 1.381), (.111, .428, 1.400)]
    tube(zipper, [.009, .012, .012, .012, .011, .009], 'night')
    tube([(x, y + .007, z) for x, y, z in zipper], .004, 'mint', 6)
    tube([(.100, .437, 1.390), (.110, .442, 1.377), (.117, .435, 1.365)],
         [.012, .010, .007], 'gold', 8)
    cutout(-.018, .451, 1.202,
           [(-.044, -.061), (.044, -.061), (.071, -.036), (.071, .038),
            (.044, .062), (-.044, .062), (-.071, .038), (-.071, -.036)], .035, 'night')
    flash(-.018, .471, 1.202, .060, 'gold', -1)

    for s in (-1, 1):
        limb(s, [(1.109, .151, .285, .023, .049), (1.151, .180, .288, .041, .061),
                 (1.218, .197, .299, .037, .065), (1.255, .199, .301, .026, .060)],
             ['petrol', 'petrol', 'cyan'], 12, .75)


def quiff(profile):
    # Fit the cap to the head profile, with a low nape and a higher forehead line.
    previous = None
    crown_height = profile[-1][0]
    profile_segments = tuple(zip(profile, profile[1:]))
    shades = ('hair',) * 4 + ('hair_fade',) * 3 + ('hair2',) * 6
    for index, color in enumerate(shades):
        progress = index / (len(shades) - 1)
        spread = -.016 + .048 * sin(progress * pi / 2)**.5
        ring = []
        for side in range(24):
            angle = 2 * pi * side / 24
            front = (1 - sin(angle)) / 2
            hairline = 1.855 + .307 * front**.83 + .025 * cos(angle) * front
            height = hairline + (crown_height - hairline) * progress
            low, high = next((low, high) for low, high in profile_segments if height <= high[0])
            t = (height - low[0]) / (high[0] - low[0])
            center, width, depth = (a + (b - a) * t for a, b in zip(low[2:], high[2:]))
            ring.append(pt(((width + spread) * signed(cos(angle), .85),
                            center + (depth + spread) * signed(sin(angle), .85),
                            height + .022 * progress**3)))
        if previous is None:
            face(reversed(ring), color)
        else:
            bridge(previous, ring, color, True)
        previous = ring
    face(previous, 'hair2')

    # Sweep the crest over the forehead and tuck the shorter crown into the headband.
    loft([(2.205, 0, .102, .253, .180), (2.290, -.015, .122, .264, .182),
          (2.382, .003, .091, .222, .184), (2.432, .042, .052, .139, .145),
          (2.453, .062, .040, .071, .089)], 'hair2', 20, .82)
    loft([(2.157, -.071, -.126, .199, .115), (2.208, -.073, -.140, .258, .147),
          (2.271, -.040, -.133, .299, .187), (2.351, -.004, -.110, .295, .201),
          (2.435, .058, -.103, .220, .167), (2.504, .096, -.119, .138, .106),
          (2.532, .121, -.125, .085, .069), (2.542, .135, -.129, .042, .042)],
         'hair2', 20, .77, -.18)
    loft([(2.188, -.191, -.183, .066, .063), (2.228, -.183, -.223, .094, .078),
          (2.305, -.133, -.279, .125, .075), (2.384, -.061, -.297, .123, .056),
          (2.451, .010, -.272, .105, .056), (2.503, .087, -.218, .069, .048),
          (2.527, .132, -.181, .036, .023)],
         ['hair2', 'hair2', 'hair3', 'hair3', 'hair3', 'hair2'], 14, .83, -.25)
    loft([(2.261, .141, -.193, .093, .080), (2.328, .157, -.220, .116, .101),
          (2.391, .174, -.217, .105, .108), (2.447, .173, -.178, .084, .099),
          (2.489, .163, -.151, .051, .066), (2.505, .150, -.149, .033, .032)],
         'hair2', 14, .82, .28)


def head():
    global part
    part='Head'
    profile = [(1.665,0,-.045,.086,.118),(1.69,0,-.04,.162,.165),
               (1.742,0,-.03,.242,.218),(1.821,0,-.015,.303,.262),
               (1.926,0,0,.33,.291),(2.044,0,.004,.335,.304),
               (2.151,0,.024,.329,.299),(2.243,0,.033,.295,.264),
               (2.295,0,.033,.215,.211),(2.332,0,.026,.111,.105)]
    loft(profile, 'skin', 24, .85)
    for s in (-1,1):
        ball((s*.32,0,1.899),(.068,.071,.088),'nose',10,6)
        # Warm brown eyes with bright catchlights.
        ball((s*.139,-.27,1.95),(.072,.029,.088),'ink',16,9,s*.02)
        ball((s*.139,-.275,1.943),(.071,.028,.079),'white',16,9)
        ball((s*.128,-.297,1.949),(.047,.014,.069),'iris',14,8)
        ball((s*.127,-.304,1.962),(.038,.012,.052),'pupil',14,8)
        ball((s*.127-.012,-.317,1.987),(.014,.006,.016),'white',8,5)
        ball((s*.133+.009,-.313,1.934),(.006,.004,.006),'amber',6,4)
        tube([(s*.068,-.301,2.074),(s*.108,-.3,2.087),
              (s*.165,-.277,2.103+s*.006),(s*.218,-.236,2.079+s*.007)],
             [.014,.024,.021,.006],'hair',9)
        for j in range(3):
            ball((s*(.178+.022*j),-.246+.014*j,1.843+.008*(j%2)),(.006,.010,.0055),'cheek',6,4)
    ball((0,-.29,1.875),(.031,.026,.029),'skin',10)
    tube([(-.075,-.27,1.811),(-.04,-.276,1.798),
          (.012,-.279,1.795),(.064,-.274,1.805),(.097,-.266,1.827)],
          [.006,.009,.01,.008,.0045],'lip',8)
    quiff(profile)
    # Teal headphones with a gold central disc on each side.
    for s in (-1,1):
        tube([(s*.354,.048,1.967),(s*.359,.074,2.111),
              (s*.332,.118,2.221),(s*.265,.142,2.321),
              (s*.156,.144,2.384),(0,.144,2.397)],.034,'petrol',8)
        for a,b,w,col in [(.301,.371,.116,'night'),(.361,.392,.105,'cyan'),
                          (.385,.402,.089,'teal'),(.4,.41,.065,'petrol'),(.41,.419,.044,'gold')]:
            bar((s*a,-.026,1.925),(s*b,-.026,1.925),w,col,16)


def linear(hex_code):
    def c(channel):
        x=int(channel,16)/255
        return x/12.92 if x<=.04045 else ((x+.055)/1.055)**2.4
    return (c(hex_code[0:2]),c(hex_code[2:4]),c(hex_code[4:6]),1.)


def make_model():
    lower_body()
    body()
    arms(-1,'R')
    arms(1,'L')
    pack()
    head()
    unit = TARGET_HEIGHT / max(p[2] for p in V)
    mesh=bpy.data.meshes.new('RunnerMesh')
    mesh.from_pydata([tuple(a*unit for a in p) for p in V],[],F)
    mesh.update()
    for poly, smooth in zip(mesh.polygons,SMOOTH):
        poly.use_smooth=smooth
    # Set loop colors before recalculating normals so face winding can change.
    attr=mesh.color_attributes.new(name='UniformColors',type='FLOAT_COLOR',domain='CORNER')
    palette={k:linear(v) for k,v in C.items()}
    for p,code in zip(mesh.polygons,COLORS):
        for j in p.loop_indices:
            attr.data[j].color=palette[code]
    bm=bmesh.new()
    bm.from_mesh(mesh)
    bmesh.ops.recalc_face_normals(bm,faces=list(bm.faces))
    bm.to_mesh(mesh)
    bm.free()
    mesh.update()
    ob=bpy.data.objects.new('Runner',mesh)
    bpy.context.collection.objects.link(ob)
    for name,indices in GROUPS.items():
        ob.vertex_groups.new(name=name).add(indices,1.,'REPLACE')
    mat=bpy.data.materials.new('RunnerPalette')
    mat.use_nodes=True
    mat.use_backface_culling=True
    tree=mat.node_tree
    bsdf=tree.nodes.get('Principled BSDF')
    bsdf.inputs['Roughness'].default_value=.69
    col=tree.nodes.new('ShaderNodeVertexColor')
    col.layer_name='UniformColors'
    col.location=(-410,310)
    tree.links.new(col.outputs['Color'],bsdf.inputs['Base Color'])
    mesh.materials.append(mat)
    bpy.context.view_layer.objects.active=ob
    ob.select_set(True)
    return ob


def export_selected(path):
    bpy.ops.export_scene.gltf(
        filepath=str(path), export_format='GLB', use_selection=True,
        export_yup=True, export_animations=False, export_materials='EXPORT',
        export_normals=True, export_vertex_color='MATERIAL',
    )
    data = path.read_bytes()
    magic, version, size, json_size, chunk = struct.unpack_from('<4sIII4s', data)
    assert (magic, version, size, chunk) == (b'glTF', 2, len(data), b'JSON')
    return json.loads(data[20:20 + json_size])


def export_contact_shadow(runner):
    # A feathered oval just below the shoe soles. Keep it outside the rigging source.
    sides = 32
    vertices = [(0, -.025, -.003)]
    opacities = [.56]
    for radius, opacity in ((.36, .48), (.67, .25), (1., 0.)):
        for side in range(sides):
            angle = 2 * pi * side / sides
            vertices.append((.44 * radius * cos(angle), -.025 + .33 * radius * sin(angle), -.003))
            opacities.append(opacity)

    faces = []
    for side in range(sides):
        current, following = side + 1, (side + 1) % sides + 1
        faces.append((0, current, following))
        for offset in (0, sides):
            a, b = current + offset, following + offset
            faces.append((a, a + sides, b + sides, b))
    mesh = bpy.data.meshes.new('RunnerContactShadow')
    mesh.from_pydata(vertices, [], faces)
    colors = mesh.color_attributes.new(name='ShadowColors', type='FLOAT_COLOR', domain='POINT')
    for attr, opacity in zip(colors.data, opacities, strict=True):
        attr.color = (0., 0., 0., opacity)

    material = bpy.data.materials.new('Contact Shadow')
    material.use_backface_culling = True
    tree = material.node_tree
    tree.nodes.clear()
    palette = tree.nodes.new('ShaderNodeVertexColor')
    palette.layer_name = colors.name
    emission = tree.nodes.new('ShaderNodeEmission')
    transparent = tree.nodes.new('ShaderNodeBsdfTransparent')
    light_path = tree.nodes.new('ShaderNodeLightPath')
    camera_only = tree.nodes.new('ShaderNodeMixShader')
    blend = tree.nodes.new('ShaderNodeMixShader')
    output = tree.nodes.new('ShaderNodeOutputMaterial')
    tree.links.new(palette.outputs['Color'], emission.inputs['Color'])
    tree.links.new(light_path.outputs['Is Camera Ray'], camera_only.inputs[0])
    tree.links.new(transparent.outputs[0], camera_only.inputs[1])
    tree.links.new(emission.outputs[0], camera_only.inputs[2])
    tree.links.new(palette.outputs['Alpha'], blend.inputs[0])
    tree.links.new(transparent.outputs[0], blend.inputs[1])
    tree.links.new(camera_only.outputs[0], blend.inputs[2])
    tree.links.new(blend.outputs[0], output.inputs['Surface'])
    mesh.materials.append(material)

    shadow = bpy.data.objects.new('Runner Contact Shadow', mesh)
    bpy.context.collection.objects.link(shadow)
    runner.select_set(False)
    shadow.select_set(True)
    bpy.context.view_layer.objects.active = shadow
    tmp = SHADOW.with_suffix('.check.glb')
    doc = export_selected(tmp)
    primitive = doc['meshes'][0]['primitives'][0]
    material = doc['materials'][primitive['material']]
    assert 'COLOR_0' in primitive['attributes'] and material.get('alphaMode') == 'BLEND'
    assert 'KHR_materials_unlit' in material.get('extensions', {})
    tmp.replace(SHADOW)


def main():
    if not bpy.app.background:
        raise RuntimeError('Please run in a new Blender process with --background')
    bpy.ops.wm.read_factory_settings(use_empty=True)
    bpy.context.preferences.filepaths.save_version=0
    SOURCE.parent.mkdir(parents=True,exist_ok=True)
    MODEL.parent.mkdir(parents=True,exist_ok=True)
    ob=make_model()
    ob.data.calc_loop_triangles()
    bpy.context.view_layer.update()
    print('Mesh triangles',len(ob.data.loop_triangles),'dimensions',tuple(ob.dimensions))
    for screen in bpy.data.screens:
        for area in screen.areas:
            if area.type=='VIEW_3D':
                area.spaces.active.region_3d.view_location=(0,0,.9)
                area.spaces.active.region_3d.view_distance=3.05
                area.spaces.active.shading.color_type='VERTEX'
    bpy.ops.wm.save_as_mainfile(filepath=str(SOURCE))
    tmp=MODEL.with_name('runner.check.glb')
    doc=export_selected(tmp)
    primitives=doc['meshes'][0]['primitives']
    assert len(primitives)==1 and 'COLOR_0' in primitives[0]['attributes'], 'Expected embedded vertex colors'
    assert not doc.get('animations') and not doc.get('skins')
    tmp.replace(MODEL)
    print('Wrote',MODEL, MODEL.stat().st_size,'bytes')
    export_contact_shadow(ob)


if __name__=='__main__':
    main()
