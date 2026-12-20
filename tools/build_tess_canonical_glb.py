"""Build rigged, 53-blendshape canonical Tess 3D GLB (tess_v2.glb) in Blender 4.0+."""
import array
import json
import math
import pathlib
import random
import sys
import bpy
import bmesh
from mathutils import Vector, Euler

ART = pathlib.Path(
    "/home/antigravity/.gemini/jetski/brain/v1/default/jetski_remote_agents_3p_devbox/943f3d5f-b66e-40a9-8078-855691bc7a94"
)
SCRATCH = ART / "scratch"
PACK = SCRATCH / "packed"
TEX = SCRATCH / "textures"


def read_f32(path):
    a = array.array("f")
    a.frombytes(path.read_bytes())
    return a


def obj_to_blender(x, y, z):
    # OBJ Y-up (+Z front) -> Blender Z-up (-Y front)
    return (x, -z, y)


meta = json.load(open(PACK / "meta.json"))
head_v_raw = read_f32(PACK / "head_verts.bin")
head_d_raw = read_f32(PACK / "head_deltas.bin")
leye_v_raw = read_f32(PACK / "leye_verts.bin")
reye_v_raw = read_f32(PACK / "reye_verts.bin")

bpy.ops.wm.read_factory_settings(use_empty=True)
scene = bpy.context.scene
col = scene.collection


def load_img(name, is_data=False):
    img = bpy.data.images.load(str(TEX / name), check_existing=True)
    if is_data:
        img.colorspace_settings.name = "Non-Color"
    img.pack()
    return img


def make_pbr_mat(
    name,
    base_img=None,
    base_col=(0.8, 0.8, 0.8, 1),
    normal_img=None,
    normal_str=0.4,
    orm_img=None,
    rough=0.5,
    coat=0.0,
    coat_rough=0.03,
    alpha_mode="OPAQUE",
    alpha_thresh=0.32,
    alpha_val=1.0,
    double_sided=False,
    sheen=0.0,
):
    mat = bpy.data.materials.new(name)
    mat.use_nodes = True
    mat.use_backface_culling = not double_sided
    nt = mat.node_tree
    nt.nodes.clear()
    out = nt.nodes.new("ShaderNodeOutputMaterial")
    bsdf = nt.nodes.new("ShaderNodeBsdfPrincipled")
    nt.links.new(bsdf.outputs["BSDF"], out.inputs["Surface"])
    bsdf.inputs["Base Color"].default_value = base_col
    bsdf.inputs["Roughness"].default_value = rough
    if "Coat Weight" in bsdf.inputs:
        bsdf.inputs["Coat Weight"].default_value = coat
        bsdf.inputs["Coat Roughness"].default_value = coat_rough
    if "Sheen Weight" in bsdf.inputs and sheen > 0:
        bsdf.inputs["Sheen Weight"].default_value = sheen

    if base_img is not None:
        tex = nt.nodes.new("ShaderNodeTexImage")
        tex.image = base_img
        nt.links.new(tex.outputs["Color"], bsdf.inputs["Base Color"])
        if alpha_mode in ("CLIP", "BLEND"):
            nt.links.new(tex.outputs["Alpha"], bsdf.inputs["Alpha"])
    elif alpha_val < 1.0:
        bsdf.inputs["Alpha"].default_value = alpha_val

    if orm_img is not None:
        otex = nt.nodes.new("ShaderNodeTexImage")
        otex.image = orm_img
        sep = nt.nodes.new("ShaderNodeSeparateColor")
        nt.links.new(otex.outputs["Color"], sep.inputs["Color"])
        nt.links.new(sep.outputs["Green"], bsdf.inputs["Roughness"])
        nt.links.new(sep.outputs["Blue"], bsdf.inputs["Metallic"])

    if normal_img is not None:
        ntex = nt.nodes.new("ShaderNodeTexImage")
        ntex.image = normal_img
        nmap = nt.nodes.new("ShaderNodeNormalMap")
        nmap.inputs["Strength"].default_value = normal_str
        nt.links.new(ntex.outputs["Color"], nmap.inputs["Color"])
        nt.links.new(nmap.outputs["Normal"], bsdf.inputs["Normal"])

    if alpha_mode == "CLIP":
        mat.blend_method = "CLIP"
        mat.alpha_threshold = alpha_thresh
    elif alpha_mode == "BLEND":
        mat.blend_method = "BLEND"
    else:
        mat.blend_method = "OPAQUE"
    return mat


# Materials (Canonical Fair Cool-Toned Blonde Tess — NO KHR_materials_sheen for Filament ubershader compat)
mat_face = make_pbr_mat(
    "M_Face",
    base_img=load_img("face_albedo.png"),
    normal_img=load_img("face_normal.png", True),
    normal_str=0.25,
    orm_img=load_img("face_orm.png", True),
    sheen=0.0,
)
mat_back = make_pbr_mat("M_BackHead", base_img=load_img("backhead_albedo.png"), rough=0.54)
mat_gums = make_pbr_mat("M_GumsTongue", base_img=load_img("gums_albedo.png"), rough=0.28)
mat_teeth = make_pbr_mat("M_Teeth", base_img=load_img("teeth_albedo.png"), rough=0.20)
mat_lacrimal = make_pbr_mat(
    "M_LacrimalFluid",
    base_col=(0.86, 0.62, 0.60, 1.0),
    rough=0.04,
    coat=1.0,
    alpha_mode="BLEND",
    alpha_val=0.20,
)
mat_eye_occ = make_pbr_mat(
    "M_EyeOcclusion",
    base_img=load_img("eye_occlusion_rgba.png"),
    rough=0.92,
    alpha_mode="BLEND",
)
mat_lashes = make_pbr_mat(
    "M_EyeLashes",
    base_img=load_img("lashes_rgba.png"),
    rough=0.58,
    alpha_mode="CLIP",
    alpha_thresh=0.22,
    double_sided=True,
)
mat_eye = make_pbr_mat(
    "M_Eye", base_img=load_img("eye_albedo.png"), rough=0.04, coat=1.0, coat_rough=0.015
)
mat_hair_cap = make_pbr_mat(
    "M_HairCap",
    base_img=load_img("hair_cap_albedo.png"),
    normal_img=load_img("hair_cards_normal.png", True),
    normal_str=0.40,
    rough=0.48,
    sheen=0.0,
)
mat_hair_cards = make_pbr_mat(
    "M_HairCards",
    base_img=load_img("hair_cards_rgba.png"),
    normal_img=load_img("hair_cards_normal.png", True),
    normal_str=0.44,
    rough=0.42,
    alpha_mode="CLIP",
    alpha_thresh=0.32,
    double_sided=True,
    sheen=0.0,
)
mat_sweater = make_pbr_mat(
    "M_Sweater",
    base_img=load_img("sweater_albedo.png"),
    normal_img=load_img("sweater_normal.png", True),
    normal_str=0.62,
    rough=0.89,
    sheen=0.0,
)
mat_backdrop = make_pbr_mat(
    "M_Backdrop",
    base_img=load_img("studio_backdrop.jpg"),
    rough=1.0,
    alpha_mode="OPAQUE",
    sheen=0.0,
)

head_mats = [mat_face, mat_back, mat_gums, mat_teeth, mat_lacrimal, mat_eye_occ, mat_lashes]

# 1. ARMATURE (Chest -> Neck -> Head -> LeftEye / RightEye)
arm_data = bpy.data.armatures.new("TessArmature")
arm_obj = bpy.data.objects.new("TessArmature", arm_data)
col.objects.link(arm_obj)
bpy.context.view_layer.objects.active = arm_obj
bpy.ops.object.mode_set(mode="EDIT")


def add_bone(name, head_pos, tail_pos, parent=None):
    b = arm_data.edit_bones.new(name)
    b.head = Vector(head_pos)
    b.tail = Vector(tail_pos)
    if parent:
        b.parent = parent
    return b


b_chest = add_bone("Chest", (0.0, 0.0, -0.22), (0.0, 0.0, -0.115))
b_neck = add_bone("Neck", (0.0, 0.008, -0.115), (0.0, 0.0, -0.025), b_chest)
b_head = add_bone("Head", (0.0, 0.0, -0.025), (0.0, 0.0, 0.14), b_neck)
lc = obj_to_blender(*meta["leye_center"])
rc = obj_to_blender(*meta["reye_center"])
b_leye = add_bone("LeftEye", lc, (lc[0], lc[1] - 0.03, lc[2]), b_head)
b_reye = add_bone("RightEye", rc, (rc[0], rc[1] - 0.03, rc[2]), b_head)
bpy.ops.object.mode_set(mode="OBJECT")


def build_mesh_obj(name, v_raw, polys, luvs, materials, pmtls=None):
    n = len(v_raw) // 3
    verts = [obj_to_blender(v_raw[3 * i], v_raw[3 * i + 1], v_raw[3 * i + 2]) for i in range(n)]
    mesh = bpy.data.meshes.new(name)
    mesh.from_pydata(verts, [], polys)
    for m in materials:
        mesh.materials.append(m)
    if pmtls is not None:
        for pi, mi in enumerate(pmtls):
            mesh.polygons[pi].material_index = mi
    for p in mesh.polygons:
        p.use_smooth = True
    uv_layer = mesh.uv_layers.new(name="UVMap")
    for li, uv in enumerate(luvs):
        uv_layer.data[li].uv = (uv[0], uv[1])
    mesh.update()
    obj = bpy.data.objects.new(name, mesh)
    col.objects.link(obj)
    return obj


# 2. HEAD MESH + ALL 53 LIGHT STAGE BLENDSHAPES
head_obj = build_mesh_obj(
    "HeadMesh", head_v_raw, meta["head_polys"], meta["head_luvs"], head_mats, meta["head_pmtls"]
)
head_obj.shape_key_add(name="Basis", from_mix=False)
vcount = meta["head_vcount"]
stride = vcount * 3
for ei, ename in enumerate(meta["expressions"]):
    sk = head_obj.shape_key_add(name=ename, from_mix=False)
    base_off = ei * stride
    coords = array.array("f", [0.0] * stride)
    for vi in range(vcount):
        bx, by, bz = head_obj.data.vertices[vi].co
        dx_b, dy_b, dz_b = obj_to_blender(
            head_d_raw[base_off + 3 * vi],
            head_d_raw[base_off + 3 * vi + 1],
            head_d_raw[base_off + 3 * vi + 2],
        )
        coords[3 * vi] = bx + dx_b
        coords[3 * vi + 1] = by + dy_b
        coords[3 * vi + 2] = bz + dz_b
    sk.data.foreach_set("co", coords)

vg_chest = head_obj.vertex_groups.new(name="Chest")
vg_neck = head_obj.vertex_groups.new(name="Neck")
vg_head = head_obj.vertex_groups.new(name="Head")
for v in head_obj.data.vertices:
    z = v.co.z
    if z >= -0.068:
        vg_head.add([v.index], 1.0, "REPLACE")
    elif z >= -0.145:
        t = (z - (-0.145)) / ((-0.068) - (-0.145))
        t = t * t * (3 - 2 * t)
        vg_head.add([v.index], t, "REPLACE")
        vg_neck.add([v.index], 1.0 - t, "REPLACE")
    else:
        t = max(0.0, min(1.0, (z - (-0.190)) / ((-0.145) - (-0.190))))
        t = t * t * (3 - 2 * t)
        vg_neck.add([v.index], t, "REPLACE")
        vg_chest.add([v.index], 1.0 - t, "REPLACE")
head_obj.parent = arm_obj
head_obj.modifiers.new("Armature", "ARMATURE").object = arm_obj

# 3. EYEBALL MESHES
for name, v_raw, polys, luvs, bone in [
    ("LeftEyeMesh", leye_v_raw, meta["leye_polys"], meta["leye_luvs"], "LeftEye"),
    ("RightEyeMesh", reye_v_raw, meta["reye_polys"], meta["reye_luvs"], "RightEye"),
]:
    eobj = build_mesh_obj(name, v_raw, polys, luvs, [mat_eye])
    vg = eobj.vertex_groups.new(name=bone)
    vg.add(list(range(len(eobj.data.vertices))), 1.0, "REPLACE")
    eobj.parent = arm_obj
    eobj.modifiers.new("Armature", "ARMATURE").object = arm_obj


# 4. ANATOMICAL CHARCOAL RIBBED CREWNECK KNIT SWEATER (neck-hugging collar + natural shoulders + upper torso)
def build_sweater():
    bm = bmesh.new()
    n_u, n_v = 64, 34
    verts_grid = []
    for vi in range(n_v):
        t = vi / float(n_v - 1)
        row = []
        for ui in range(n_u):
            ang = ui / float(n_u) * 2.0 * math.pi
            ca, sa = math.cos(ang), math.sin(ang)
            front = max(0.0, ca)
            back = max(0.0, -ca)
            side_sq = sa * sa
            # Natural rounded crewneck collar sitting cleanly over the base of HeadMesh neck (zero flat square seam!)
            z_collar = -0.128 - 0.020 * (front ** 1.45) + 0.018 * (back ** 1.2)
            if t <= 0.10:
                # Snug thick ribbed collar band hugging the neck base
                u_c = t / 0.10
                lip = 0.006 * math.sin(u_c * math.pi)
                rx = 0.068 + 0.036 * u_c + lip
                ry = 0.072 + 0.022 * u_c + lip
                z = z_collar - 0.016 * u_c
            elif t <= 0.34:
                # Gently sloping trapezius out across the shoulders to rounded deltoid caps
                u_s = (t - 0.10) / 0.24
                s_ease = math.sin(u_s * math.pi * 0.5)
                rx = 0.104 + 0.132 * s_ease
                ry = 0.094 + 0.036 * s_ease + 0.016 * front * s_ease
                # Smooth downward slope across shoulders, flatter in center chest
                z = (z_collar - 0.016) - 0.034 * (u_s ** 1.2) - 0.042 * side_sq * (u_s ** 1.65)
            else:
                # Vertical upper arms & ribcage straight down off bottom edge of video-call frame
                u_t = (t - 0.34) / 0.66
                deltoid_round = 0.010 * math.sin(min(1.0, u_t * 3.0) * math.pi * 0.5) * (1.0 - 0.4 * u_t)
                rx = 0.236 + deltoid_round - 0.010 * (u_t ** 1.6)
                ry = 0.130 + 0.016 * front + 0.008 * u_t
                z_shoulder_edge = (z_collar - 0.050) - 0.042 * side_sq
                z = z_shoulder_edge - 0.44 * u_t

            x = sa * rx
            y = -ca * ry + 0.012
            row.append(bm.verts.new((x, y, z)))
        verts_grid.append(row)

    uv_layer = bm.loops.layers.uv.new("UVMap")
    for vi in range(n_v - 1):
        for ui in range(n_u):
            un = (ui + 1) % n_u
            f = bm.faces.new(
                (verts_grid[vi][ui], verts_grid[vi + 1][ui], verts_grid[vi + 1][un], verts_grid[vi][un])
            )
            f.smooth = True
            u0, u1 = ui / float(n_u) * 4.5, (ui + 1) / float(n_u) * 4.5
            v0, v1 = vi / float(n_v - 1) * 4.0, (vi + 1) / float(n_v - 1) * 4.0
            f.loops[0][uv_layer].uv = (u0, v0)
            f.loops[1][uv_layer].uv = (u0, v1)
            f.loops[2][uv_layer].uv = (u1, v1)
            f.loops[3][uv_layer].uv = (u1, v0)
    bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
    mesh = bpy.data.meshes.new("SweaterMesh")
    bm.to_mesh(mesh)
    bm.free()
    mesh.materials.append(mat_sweater)
    obj = bpy.data.objects.new("SweaterMesh", mesh)
    col.objects.link(obj)
    obj.vertex_groups.new(name="Chest").add(list(range(len(mesh.vertices))), 1.0, "REPLACE")
    obj.parent = arm_obj
    obj.modifiers.new("Armature", "ARMATURE").object = arm_obj
    return obj


build_sweater()

# 5. CANONICAL BLONDE HAIR: SEAMLESS CENTER-PART CROWN + HALF-UP SIDES + CURTAIN TENDRILS + LONG WAVES
SKULL_C = Vector((0.0, 0.012, 0.042))
SKULL_R = Vector((0.083, 0.097, 0.105))


def skull_pt(theta, phi, loft=0.0):
    """Point on sculpted skull ellipsoid + loft (theta=0 front -Y, +pi/2 right +X, pi back +Y)."""
    return Vector((
        SKULL_C.x + (SKULL_R.x + loft) * math.sin(phi) * math.sin(theta),
        SKULL_C.y - (SKULL_R.y + loft) * math.sin(phi) * math.cos(theta),
        SKULL_C.z + (SKULL_R.z + loft) * math.cos(phi),
    ))


def push_outside_body(pt, clearance=0.012):
    p = Vector(pt)
    # 1. Smooth continuous skull + face ellipsoid (no hard z-step discontinuities!)
    # Gently widen X/Y around cheek/ear region using a smooth bell curve instead of an if-cutoff!
    cheek_bell = math.exp(-((p.z - 0.005) / 0.065) ** 2) * (1.0 if p.y < 0.04 else math.exp(-((p.y - 0.04) / 0.03) ** 2))
    rx = SKULL_R.x + clearance + 0.008 * cheek_bell
    ry = SKULL_R.y + clearance + 0.005 * cheek_bell
    rz = SKULL_R.z + clearance
    d = Vector(((p.x - SKULL_C.x) / rx, (p.y - SKULL_C.y) / ry, (p.z - SKULL_C.z) / rz))
    r = d.length
    if 1e-5 < r < 1.0:
        d /= r
        p.x = SKULL_C.x + d.x * rx
        p.y = SKULL_C.y + d.y * ry
        p.z = SKULL_C.z + d.z * rz
    # 2. Smooth continuous neck + shoulder envelope for lower hair (C1 smooth ramp below z = -0.05)
    if p.z < -0.05:
        t_neck = min(1.0, (-0.05 - p.z) / 0.10)
        t_sh = max(0.0, min(1.0, (-0.13 - p.z) / 0.16))
        sh_blend = t_sh * t_sh * (3.0 - 2.0 * t_sh)
        sx = (0.066 + 0.145 * sh_blend) + clearance
        sy = (0.066 + 0.052 * sh_blend) + clearance
        ex, ey = p.x / sx, (p.y - 0.015) / sy
        er = math.hypot(ex, ey)
        if 1e-5 < er < 1.0:
            blend = t_neck * t_neck * (3.0 - 2.0 * t_neck)
            tx = (ex / er) * sx
            ty = 0.015 + (ey / er) * sy
            p.x = p.x + (tx - p.x) * blend
            p.y = p.y + (ty - p.y) * blend
    return p


def cubic_bezier(p0, p1, p2, p3, t):
    u = 1.0 - t
    return (u * u * u) * p0 + (3.0 * u * u * t) * p1 + (3.0 * u * t * t) * p2 + (t * t * t) * p3


def build_blonde_hair_cap():
    """Smooth sculpted blonde crown + half-up upper hair volume with natural lowered center-part hairline."""
    bm = bmesh.new()
    n_u, n_v = 72, 28
    grid = []
    for vi in range(n_v):
        v_t = vi / float(n_v - 1)
        row = []
        for ui in range(n_u):
            th = ui / float(n_u) * 2.0 * math.pi
            ct, st = math.cos(th), math.sin(th)
            front_w = max(0.0, ct) ** 1.4
            temple_w = st * st
            # Lowered soft feminine forehead hairline (~54 deg center, smooth wrap over temples & back)
            max_phi = math.radians(
                54.0 * front_w + 134.0 * (1.0 - front_w) - 8.0 * temple_w * max(0.0, ct + 0.3)
            )
            phi = 0.02 + v_t * (max_phi - 0.02)
            # Soft natural crown contour (gentle part dip only where v_t > 0.12 so top vertex is smooth!)
            part_valley = -0.0024 * math.exp(-((st * math.sin(phi)) / 0.018) ** 2) * max(0.0, ct + 0.3) * min(1.0, v_t * 4.0)
            strand_wave = 0.0014 * math.sin(th * 14.0 + v_t * 3.0) * math.sin(v_t * math.pi)
            rim_taper = (1.0 - 0.35 * max(0.0, (v_t - 0.72) / 0.28) * max(0.0, ct))
            loft = (
                0.015 * (0.65 + 0.35 * math.sin(min(1.0, v_t * 1.1) * math.pi * 0.72)) * rim_taper
                + 0.006 * temple_w
                + 0.005 * max(0.0, -ct)
                + part_valley
                + strand_wave
            )
            p = skull_pt(th, phi, max(0.0015, loft))
            if v_t > 0.80 and ct > 0.10:
                tuck = ((v_t - 0.80) / 0.20) * min(1.0, ct * 1.4)
                p = SKULL_C + (p - SKULL_C) * (1.0 - 0.088 * tuck)
            row.append(bm.verts.new(p))
        grid.append(row)

    uv_layer = bm.loops.layers.uv.new("UVMap")
    for vi in range(n_v - 1):
        for ui in range(n_u):
            un = (ui + 1) % n_u
            f = bm.faces.new((grid[vi][ui], grid[vi + 1][ui], grid[vi + 1][un], grid[vi][un]))
            f.smooth = True
            u0, u1 = ui / float(n_u) * 5.0, (ui + 1) / float(n_u) * 5.0
            v0 = 0.98 - (vi / float(n_v - 1)) * 0.78
            v1 = 0.98 - ((vi + 1) / float(n_v - 1)) * 0.78
            f.loops[0][uv_layer].uv = (u0, v0)
            f.loops[1][uv_layer].uv = (u0, v1)
            f.loops[2][uv_layer].uv = (u1, v1)
            f.loops[3][uv_layer].uv = (u1, v0)

    bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
    mesh = bpy.data.meshes.new("HairCapMesh")
    bm.to_mesh(mesh)
    bm.free()
    mesh.materials.append(mat_hair_cap)
    obj = bpy.data.objects.new("HairCapMesh", mesh)
    col.objects.link(obj)
    obj.vertex_groups.new(name="Head").add(list(range(len(mesh.vertices))), 1.0, "REPLACE")
    obj.parent = arm_obj
    obj.modifiers.new("Armature", "ARMATURE").object = arm_obj
    return obj


build_blonde_hair_cap()


def build_canonical_blonde_hair_cards():
    """Smooth 20-segment C2 Bezier blonde hair cards: silky side-swept crown + cascading shoulder waves + curtain tendrils."""
    rng = random.Random(2028)
    bm = bmesh.new()
    uv_layer = bm.loops.layers.uv.new("UVMap")

    LOCK_UVS = [
        (0.025, 0.220),  # Lock 0: dense silky blonde with ash root
        (0.275, 0.480),  # Lock 1: lush flowing blonde wave
        (0.525, 0.745),  # Lock 2: layered textured blonde strands
        (0.795, 0.955),  # Lock 3: wispy delicate blonde tendrils
    ]

    def add_card(pts, widths, lock_idx, arch=0.004, v_start=0.97, v_end=0.03):
        u_min, u_max = LOCK_UVS[lock_idx]
        u_mid = 0.5 * (u_min + u_max)
        n = len(pts)
        rows = []
        for i in range(n):
            p = pts[i]
            tang = (pts[1] - pts[0]) if i == 0 else ((pts[-1] - pts[-2]) if i == n - 1 else (pts[i + 1] - pts[i - 1]))
            if tang.length < 1e-6:
                tang = Vector((0, 0, -1))
            tang.normalize()
            out = Vector((p.x, p.y - 0.012, max(0.0, p.z - 0.03) * 0.65))
            if out.length < 1e-4:
                out = Vector((0, 0, 1))
            out.normalize()
            side = tang.cross(out)
            if side.length < 1e-4:
                side = Vector((1, 0, 0))
            side.normalize()
            out = side.cross(tang).normalized()
            w = widths[i] * 0.5
            rows.append((
                bm.verts.new(p - side * w - out * arch),
                bm.verts.new(p + out * (arch * 0.45)),
                bm.verts.new(p + side * w - out * arch),
            ))
        for i in range(n - 1):
            vt = v_start + (v_end - v_start) * (i / float(n - 1))
            vb = v_start + (v_end - v_start) * ((i + 1) / float(n - 1))
            l0, c0, r0 = rows[i]
            l1, c1, r1 = rows[i + 1]
            f1 = bm.faces.new((l0, l1, c1, c0))
            f2 = bm.faces.new((c0, c1, r1, r0))
            f1.smooth = True
            f2.smooth = True
            f1.loops[0][uv_layer].uv = (u_min, vt)
            f1.loops[1][uv_layer].uv = (u_min, vb)
            f1.loops[2][uv_layer].uv = (u_mid, vb)
            f1.loops[3][uv_layer].uv = (u_mid, vt)
            f2.loops[0][uv_layer].uv = (u_mid, vt)
            f2.loops[1][uv_layer].uv = (u_mid, vb)
            f2.loops[2][uv_layer].uv = (u_max, vb)
            f2.loops[3][uv_layer].uv = (u_max, vt)

    def sample_smooth_card(p0, p1, p2, p3, width_base, lock_idx, wave_amp=0.007, wave_freq=1.4,
                           clearance=0.013, n_seg=22, v_start=0.96, v_end=0.03):
        phase = rng.uniform(0, math.tau)
        pts, widths = [], []
        for s in range(n_seg):
            t = s / float(n_seg - 1)
            p = cubic_bezier(p0, p1, p2, p3, t)
            wave_env = (t ** 1.4) * (1.0 - 0.15 * t)
            p.x += math.sin(t * math.tau * wave_freq + phase) * wave_amp * wave_env
            p.y += math.cos(t * math.tau * (wave_freq * 0.85) + phase) * (wave_amp * 0.65) * wave_env
            if s >= 1:
                c_eff = 0.005 if (p.z > 0.048 and abs(p.x) < 0.075 and s <= 6) else clearance
                p = push_outside_body(p, clearance=c_eff)
            pts.append(p)
            widths.append(width_base * (0.78 + 0.32 * math.sin(t * math.pi)) * (1.0 - 0.35 * (t ** 2.2)))
        # 4 passes of Laplacian smoothing guarantee silky C2 smoothness with zero kinks!
        for _ in range(4):
            pts = [pts[0]] + [
                0.25 * pts[k - 1] + 0.50 * pts[k] + 0.25 * pts[k + 1]
                for k in range(1, n_seg - 1)
            ] + [pts[-1]]
        add_card(pts, widths, lock_idx, arch=width_base * 0.11, v_start=v_start, v_end=v_end)

    # LAYER 1: SMOOTH HALF-UP CROWN-TO-SHOULDER CASCADE (128 silky C2 Bezier cards around temples, sides & back)
    # Roots tucked seamlessly inside the sculpted HairCap surface so strands emerge organically with zero visible seam!
    for i in range(128):
        u = i / 127.0
        th = math.radians(48.0 + u * 264.0) + rng.uniform(-0.03, 0.03)
        ct, st = math.cos(th), math.sin(th)
        sign_x = 1.0 if st >= 0 else -1.0
        phi_root = math.radians(rng.uniform(32.0, 62.0))
        loft = rng.uniform(0.013, 0.021)
        p0 = skull_pt(th, phi_root, 0.001)  # tucked seamlessly inside HairCap!
        p1 = skull_pt(th, min(math.radians(96.0), phi_root + math.radians(44.0)), loft * 1.12)
        is_front_side = max(0.0, 1.0 - abs(abs(th - math.pi) - math.pi * 0.66) / 0.55)
        length = rng.uniform(0.24, 0.33)
        p2 = Vector((
            p1.x + sign_x * rng.uniform(0.010, 0.024),
            p1.y - 0.028 * is_front_side + rng.uniform(-0.008, 0.012),
            p1.z - length * 0.52,
        ))
        p3 = Vector((
            p2.x + sign_x * rng.uniform(0.012, 0.032),
            p2.y - 0.038 * is_front_side + rng.uniform(-0.010, 0.010),
            p1.z - length,
        ))
        sample_smooth_card(
            p0, p1, p2, p3,
            width_base=rng.uniform(0.034, 0.048),
            lock_idx=[0, 1, 2][i % 3],
            wave_amp=rng.uniform(0.006, 0.012),
            wave_freq=rng.uniform(1.2, 1.8),
            clearance=0.012,
            n_seg=22,
            v_start=0.78,
            v_end=0.02,
        )

    # LAYER 2: SIGNATURE SOFT CENTER-PARTED FACE-FRAMING BLONDE CURTAIN TENDRILS (40 smooth Bezier ribbons)
    for side in (-1.0, 1.0):
        for j in range(20):
            tj = j / 19.0
            # Roots tucked seamlessly beneath HairCap surface, flowing smoothly over temples & cheeks
            p0 = Vector((
                side * (0.008 + tj * 0.022),
                -0.048 + tj * 0.026,
                0.130 - tj * 0.008 + rng.uniform(-0.002, 0.002),
            ))
            p1 = Vector((
                side * (0.068 + tj * 0.022),
                -0.062 + tj * 0.024,
                0.088 - tj * 0.012,
            ))
            length = rng.uniform(0.25, 0.34)
            p2 = Vector((
                side * (0.095 + tj * 0.020),
                -0.064 + tj * 0.022,
                -0.006 - tj * 0.018,
            ))
            p3 = Vector((
                side * (0.104 + tj * 0.032 + rng.uniform(-0.008, 0.010)),
                -0.088 + tj * 0.024,
                0.112 - length,
            ))
            sample_smooth_card(
                p0, p1, p2, p3,
                width_base=rng.uniform(0.022, 0.032),
                lock_idx=0 if j < 5 else (1 if j % 3 == 0 else (2 if j % 3 == 1 else 3)),
                wave_amp=rng.uniform(0.005, 0.010),
                wave_freq=rng.uniform(1.1, 1.5),
                clearance=0.014,
                n_seg=24,
                v_start=0.82,
                v_end=0.02,
            )

    # LAYER 3: AIRY WISPY BLONDE OUTER FLYAWAYS (36 slender Bezier wisps softening the outer silhouette)
    for i in range(36):
        th = math.radians(46.0 + (i / 35.0) * 268.0) + rng.uniform(-0.05, 0.05)
        st = math.sin(th)
        sign_x = 1.0 if st >= 0 else -1.0
        phi_root = math.radians(rng.uniform(36.0, 62.0))
        p0 = skull_pt(th, phi_root, 0.002)
        p1 = skull_pt(th, min(math.radians(96.0), phi_root + math.radians(42.0)), 0.025)
        length = rng.uniform(0.26, 0.36)
        p2 = Vector((p1.x + sign_x * 0.025, p1.y - 0.012, p1.z - length * 0.50))
        p3 = Vector((p2.x + sign_x * 0.034, p2.y - 0.024, p1.z - length))
        sample_smooth_card(
            p0, p1, p2, p3,
            width_base=rng.uniform(0.024, 0.034),
            lock_idx=3,
            wave_amp=rng.uniform(0.009, 0.015),
            wave_freq=rng.uniform(1.4, 2.0),
            clearance=0.016,
            n_seg=20,
            v_start=0.76,
            v_end=0.02,
        )

    # LAYER 4: INNER NECK & SHOULDER BACK-FILL (eliminates dark empty gaps beside Tess's neck)
    for side in (-1.0, 1.0):
        for k in range(16):
            uk = k / 15.0
            p0 = Vector((side * (0.048 + uk * 0.045), 0.020 + uk * 0.032, 0.045))
            p1 = Vector((side * (0.068 + uk * 0.050), 0.022 + uk * 0.035, -0.045))
            p2 = Vector((side * (0.088 + uk * 0.055), 0.008 + uk * 0.036, -0.155))
            p3 = Vector((side * (0.112 + uk * 0.058), -0.025 + uk * 0.030, -0.275))
            sample_smooth_card(
                p0, p1, p2, p3,
                width_base=rng.uniform(0.042, 0.056),
                lock_idx=0 if k % 2 == 0 else 1,
                wave_amp=0.005,
                wave_freq=1.2,
                clearance=0.008,
                n_seg=18,
                v_start=0.74,
                v_end=0.04,
            )

    bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
    mesh = bpy.data.meshes.new("HairCardsMesh")
    bm.to_mesh(mesh)
    bm.free()
    mesh.materials.append(mat_hair_cards)
    obj = bpy.data.objects.new("HairCardsMesh", mesh)
    col.objects.link(obj)

    vg_h = obj.vertex_groups.new(name="Head")
    vg_n = obj.vertex_groups.new(name="Neck")
    vg_c = obj.vertex_groups.new(name="Chest")
    for v in mesh.vertices:
        z = v.co.z
        if z >= -0.07:
            vg_h.add([v.index], 1.0, "REPLACE")
        else:
            t = min(1.0, (-0.07 - z) / 0.17)
            vg_h.add([v.index], 1.0 - 0.55 * t, "REPLACE")
            vg_n.add([v.index], 0.35 * t, "REPLACE")
            vg_c.add([v.index], 0.20 * t, "REPLACE")
    obj.parent = arm_obj
    obj.modifiers.new("Armature", "ARMATURE").object = arm_obj
    return obj


build_canonical_blonde_hair_cards()

# 5B. STATIONARY SUNLIT HOME-STUDY BACKDROP (unparented so it stays still when Tess moves on opaque OpenGL swapchain)
def build_backdrop():
    bm = bmesh.new()
    w, h = 1.45, 2.15  # half-widths -> 2.9m x 4.3m room plane at y=+1.35m (glTF z=-1.35m)
    cy = 1.35
    cz = -0.10
    v0 = bm.verts.new((-w, cy, cz - h))
    v1 = bm.verts.new((w, cy, cz - h))
    v2 = bm.verts.new((w, cy, cz + h))
    v3 = bm.verts.new((-w, cy, cz + h))
    f = bm.faces.new((v0, v3, v2, v1))  # normal faces -Y (towards camera)
    uv_layer = bm.loops.layers.uv.new("UVMap")
    f.loops[0][uv_layer].uv = (0.0, 0.0)
    f.loops[1][uv_layer].uv = (0.0, 1.0)
    f.loops[2][uv_layer].uv = (1.0, 1.0)
    f.loops[3][uv_layer].uv = (1.0, 0.0)
    mesh = bpy.data.meshes.new("BackdropMesh")
    bm.to_mesh(mesh)
    bm.free()
    mesh.materials.append(mat_backdrop)
    obj = bpy.data.objects.new("BackdropMesh", mesh)
    col.objects.link(obj)
    return obj


build_backdrop()

# 6. EXPORT CANONICAL TESS GLB + POST-EXPORT EXTENSION SANITIZER (keeps ONLY KHR_materials_clearcoat!)
raw_glb = SCRATCH / "tess_v2_raw.glb"
glb_out = pathlib.Path("/home/antigravity/TalkingTess-hotfix/android/app/src/main/assets/models/tess_v2.glb")
bpy.ops.export_scene.gltf(
    filepath=str(raw_glb),
    export_format="GLB",
    export_yup=True,
    export_apply=False,
    export_texcoords=True,
    export_normals=True,
    export_tangents=True,
    export_materials="EXPORT",
    export_image_format="JPEG",
    export_jpeg_quality=88,
    export_morph=True,
    export_morph_normal=False,
    export_morph_tangent=False,
    export_skins=True,
    export_def_bones=True,
)


def sanitize_glb(src_path, dst_path, allowed_exts=("KHR_materials_clearcoat",)):
    import struct
    data = src_path.read_bytes()
    magic, version, total_len = struct.unpack("<4sII", data[:12])
    assert magic == b"glTF" and version == 2
    j_len, j_type = struct.unpack("<II", data[12:20])
    assert j_type == 0x4E4F534A
    doc = json.loads(data[20:20 + j_len].decode("utf-8"))
    bin_rest = data[20 + j_len:]

    # Strip any unsupported material extensions (e.g. KHR_materials_sheen, ior, specular)
    used = set()
    for m in doc.get("materials", []):
        exts = m.get("extensions")
        if exts:
            keep = {k: v for k, v in exts.items() if k in allowed_exts}
            if keep:
                m["extensions"] = keep
                used.update(keep.keys())
            else:
                m.pop("extensions", None)
    if used:
        doc["extensionsUsed"] = sorted(used)
    else:
        doc.pop("extensionsUsed", None)
    req = [e for e in doc.get("extensionsRequired", []) if e in allowed_exts]
    if req:
        doc["extensionsRequired"] = req
    else:
        doc.pop("extensionsRequired", None)

    # Assertions matching Android runtime requirements
    node_names = {n.get("name") for n in doc.get("nodes", [])}
    for bone in ("Chest", "Neck", "Head", "LeftEye", "RightEye"):
        assert bone in node_names, f"Missing bone {bone}"
    target_names = set()
    for mesh in doc.get("meshes", []):
        for tn in mesh.get("extras", {}).get("targetNames", []):
            target_names.add(tn)
    assert len(target_names) == 53, f"Expected 53 morph targets, got {len(target_names)}"

    j_bytes = json.dumps(doc, separators=(",", ":")).encode("utf-8")
    pad = (4 - (len(j_bytes) % 4)) % 4
    j_bytes += b" " * pad
    new_total = 12 + 8 + len(j_bytes) + len(bin_rest)
    out = struct.pack("<4sII", magic, version, new_total) + struct.pack("<II", len(j_bytes), 0x4E4F534A) + j_bytes + bin_rest
    dst_path.write_bytes(out)
    print(f"Sanitized GLB -> {dst_path} ({len(out)/(1024*1024):.2f} MB), extensionsUsed={doc.get('extensionsUsed')}")


sanitize_glb(raw_glb, glb_out)

# 7. RENDER 4-PANEL CANONICAL CYCLES VERIFICATION (zoomed-out natural framing matching TessFilamentRenderer)
cam_data = bpy.data.cameras.new("PreviewCam")
cam_data.lens = 50.0
cam_obj = bpy.data.objects.new("PreviewCam", cam_data)
col.objects.link(cam_obj)
scene.camera = cam_obj


def aim_cam(loc, target):
    cam_obj.location = Vector(loc)
    cam_obj.rotation_euler = (Vector(target) - Vector(loc)).to_track_quat("-Z", "Y").to_euler()


def add_area(name, loc, target, energy, size, color):
    ld = bpy.data.lights.new(name, type="AREA")
    ld.energy = energy
    ld.size = size
    ld.color = color
    lo = bpy.data.objects.new(name, ld)
    col.objects.link(lo)
    lo.location = Vector(loc)
    lo.rotation_euler = (Vector(target) - Vector(loc)).to_track_quat("-Z", "Y").to_euler()


add_area("WindowKey", (0.58, -0.78, 0.24), (0.0, 0.0, -0.05), 11.5, 0.65, (1.0, 0.96, 0.91))
add_area("CoolFill", (-0.60, -0.72, 0.08), (0.0, 0.0, -0.05), 4.8, 0.75, (0.90, 0.95, 1.0))
add_area("WarmRim", (0.28, 0.56, 0.38), (0.0, 0.0, 0.02), 10.0, 0.48, (1.0, 0.94, 0.85))
add_area("EyeCatch", (0.18, -0.60, 0.14), (0.0, -0.08, 0.035), 1.3, 0.16, (1.0, 0.99, 0.97))

world = bpy.data.worlds.new("StudioWorld")
scene.world = world
world.use_nodes = True
world.node_tree.nodes["Background"].inputs["Color"].default_value = (0.18, 0.16, 0.15, 1.0)
world.node_tree.nodes["Background"].inputs["Strength"].default_value = 0.48

scene.render.engine = "CYCLES"
scene.cycles.device = "CPU"
scene.cycles.samples = 32
scene.cycles.transparent_max_bounces = 24
scene.cycles.use_denoising = False
scene.view_settings.view_transform = "AgX"
scene.render.resolution_x = 480
scene.render.resolution_y = 640


def set_pose(shapes=None, head_rot=(0, 0, 0), eye_rot=(0, 0)):
    for sk in head_obj.data.shape_keys.key_blocks:
        sk.value = 0.0
    if shapes:
        for k, v in shapes.items():
            if k in head_obj.data.shape_keys.key_blocks:
                head_obj.data.shape_keys.key_blocks[k].value = v
    pb = arm_obj.pose.bones
    for bn in ("Neck", "Head", "LeftEye", "RightEye"):
        pb[bn].rotation_mode = "XYZ"
    pb["Neck"].rotation_euler = Euler((head_rot[0] * 0.38, head_rot[1] * 0.38, head_rot[2] * 0.38))
    pb["Head"].rotation_euler = Euler((head_rot[0] * 0.62, head_rot[1] * 0.62, head_rot[2] * 0.62))
    pb["LeftEye"].rotation_euler = Euler((eye_rot[0], 0.0, eye_rot[1]))
    pb["RightEye"].rotation_euler = Euler((eye_rot[0], 0.0, eye_rot[1]))
    bpy.context.view_layer.update()


renders = [
    ("v204_canonical_neutral.png", (0.0, -0.96, 0.030), (0.0, 0.0, -0.070),
     {"mouthSmile_L": 0.26, "mouthSmile_R": 0.28, "cheekSquint_L": 0.14, "cheekSquint_R": 0.14, "eyeSquint_L": 0.10, "eyeSquint_R": 0.10}, (0.0, 0.0, 0.0), (-0.045, 0.0)),
    ("v204_canonical_smile.png", (0.02, -0.96, 0.030), (0.0, 0.0, -0.070),
     {"mouthSmile_L": 0.85, "mouthSmile_R": 0.88, "cheekSquint_L": 0.65, "cheekSquint_R": 0.65,
      "eyeSquint_L": 0.42, "eyeSquint_R": 0.42, "jawOpen": 0.22, "mouthUpperUp_L": 0.16, "mouthUpperUp_R": 0.16,
      "browInnerUp_L": 0.14, "browInnerUp_R": 0.14}, (-0.04, 0.06, 0.05), (-0.045, 0.0)),
]

for fname, cloc, ctgt, shp, hrot, erot in renders:
    set_pose(shp, hrot, erot)
    aim_cam(cloc, ctgt)
    scene.render.filepath = str(SCRATCH / fname)
    bpy.ops.render.render(write_still=True)
    print("Rendered:", fname)
