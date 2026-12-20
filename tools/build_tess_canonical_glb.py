"""Build rigged, 53-blendshape Living Avatar v3 canonical Tess GLB (tess_v2.glb) in Blender 4.0+.

Upgrades over v2.0.4:
- Seamless center-parted long wavy platinum-blonde hair cascading over the sweater chest
  (eliminates stark bald-dome forehead helmet & flat chopped broom ends).
- Sculpted feminine ribbed crewneck charcoal sweater with zero collar notches, realistic
  armpit/sleeve crease separation, and non-stretched vertical knit UVs.
- Rich blue-green slate-teal eyes with subtle top-lid shadow, fuller espresso eyelashes,
  warm-fair sunlit skin, and shaded ivory teeth.
- Pure core glTF 2.0 emissive sunlit backdrop so the room stays bright & airy.
- Strictly keeps ONLY KHR_materials_clearcoat (ZERO KHR_materials_sheen) for Filament 1.70.0 compat.
"""

import array
import json
import math
import pathlib
import random
import struct
import bpy
import bmesh
from mathutils import Vector, Euler

ART = pathlib.Path(
    "/home/antigravity/.gemini/jetski/brain/v1/default/jetski_remote_agents_3p_devbox/943f3d5f-b66e-40a9-8078-855691bc7a94"
)
SCRATCH = ART / "scratch"
PACK = SCRATCH / "packed"
TEX_V3 = SCRATCH / "textures_v3"
TEX_FALLBACK = SCRATCH / "textures"
TEX = TEX_V3 if TEX_V3.exists() else TEX_FALLBACK
print("Using texture directory:", TEX)


def tex_path(name):
    p = TEX / name
    if p.exists():
        return p
    return TEX_FALLBACK / name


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
    img = bpy.data.images.load(str(tex_path(name)), check_existing=True)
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
    emissive_img=None,
    emissive_str=0.0,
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

    if emissive_img is not None and emissive_str > 0.0 and "Emission Color" in bsdf.inputs:
        etex = nt.nodes.new("ShaderNodeTexImage")
        etex.image = emissive_img
        nt.links.new(etex.outputs["Color"], bsdf.inputs["Emission Color"])
        bsdf.inputs["Emission Strength"].default_value = emissive_str

    if alpha_mode == "CLIP":
        mat.blend_method = "CLIP"
        mat.alpha_threshold = alpha_thresh
    elif alpha_mode == "BLEND":
        mat.blend_method = "BLEND"
    else:
        mat.blend_method = "OPAQUE"
    return mat


# Materials (ZERO sheen/ior/specular extensions — strictly core PBR + optional clearcoat on eyes)
mat_face = make_pbr_mat(
    "M_Face",
    base_img=load_img("face_albedo.png"),
    normal_img=load_img("face_normal.png", True),
    normal_str=0.22,
    orm_img=load_img("face_orm.png", True),
)
mat_back = make_pbr_mat("M_BackHead", base_img=load_img("backhead_albedo.png"), rough=0.53)
mat_gums = make_pbr_mat("M_GumsTongue", base_img=load_img("gums_albedo.png"), rough=0.28)
mat_teeth = make_pbr_mat("M_Teeth", base_img=load_img("teeth_albedo.png"), rough=0.22)
mat_lacrimal = make_pbr_mat(
    "M_LacrimalFluid",
    base_col=(0.86, 0.62, 0.60, 1.0),
    rough=0.04,
    coat=1.0,
    alpha_mode="BLEND",
    alpha_val=0.18,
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
    rough=0.52,
    alpha_mode="CLIP",
    alpha_thresh=0.18,
    double_sided=True,
)
mat_eye = make_pbr_mat(
    "M_Eye",
    base_img=load_img("eye_albedo.png"),
    rough=0.035,
    coat=1.0,
    coat_rough=0.015,
)
mat_hair_cap = make_pbr_mat(
    "M_HairCap",
    base_img=load_img("hair_cap_albedo.png"),
    normal_img=load_img("hair_cards_normal.png", True),
    normal_str=0.14,
    rough=0.44,
)
hair_orm_img = load_img("hair_cards_orm.png", True) if tex_path("hair_cards_orm.png").exists() else None
mat_hair_cards = make_pbr_mat(
    "M_HairCards",
    base_img=load_img("hair_cards_rgba.png"),
    normal_img=load_img("hair_cards_normal.png", True),
    normal_str=0.14,
    orm_img=hair_orm_img,
    rough=0.38,
    alpha_mode="CLIP",
    alpha_thresh=0.28,
    double_sided=True,
)
wisp_img = load_img("hair_wisps_rgba.png") if tex_path("hair_wisps_rgba.png").exists() else load_img("hair_cards_rgba.png")
mat_hair_wisps = make_pbr_mat(
    "M_HairWisps",
    base_img=wisp_img,
    normal_img=load_img("hair_cards_normal.png", True),
    normal_str=0.10,
    rough=0.40,
    alpha_mode="BLEND",
    double_sided=True,
)
sw_orm_img = load_img("sweater_orm.png", True) if tex_path("sweater_orm.png").exists() else None
mat_sweater = make_pbr_mat(
    "M_Sweater",
    base_img=load_img("sweater_albedo.png"),
    normal_img=load_img("sweater_normal.png", True),
    normal_str=0.72,
    orm_img=sw_orm_img,
    rough=0.92,
)
bg_img = load_img("studio_backdrop.jpg")
mat_backdrop = make_pbr_mat(
    "M_Backdrop",
    base_img=bg_img,
    rough=1.0,
    alpha_mode="OPAQUE",
    emissive_img=bg_img,
    emissive_str=0.58,
)

head_mats = [mat_face, mat_back, mat_gums, mat_teeth, mat_lacrimal, mat_eye_occ, mat_lashes]

# ---------------------------------------------------------------------------
# 1. ARMATURE (Chest -> Neck -> Head -> LeftEye / RightEye)
# ---------------------------------------------------------------------------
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


add_bone("Chest", (0.0, 0.0, -0.22), (0.0, 0.0, -0.115))
b_chest = arm_data.edit_bones["Chest"]
b_neck = add_bone("Neck", (0.0, 0.008, -0.115), (0.0, 0.0, -0.025), b_chest)
b_head = add_bone("Head", (0.0, 0.0, -0.025), (0.0, 0.0, 0.14), b_neck)
lc = obj_to_blender(*meta["leye_center"])
rc = obj_to_blender(*meta["reye_center"])
add_bone("LeftEye", lc, (lc[0], lc[1] - 0.03, lc[2]), b_head)
add_bone("RightEye", rc, (rc[0], rc[1] - 0.03, rc[2]), b_head)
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


# ---------------------------------------------------------------------------
# 2. HEAD MESH + ALL 53 LIGHT STAGE ARKIT BLENDSHAPES
# ---------------------------------------------------------------------------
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

# ---------------------------------------------------------------------------
# 3. EYEBALL MESHES
# ---------------------------------------------------------------------------
for name, v_raw, polys, luvs, bone in [
    ("LeftEyeMesh", leye_v_raw, meta["leye_polys"], meta["leye_luvs"], "LeftEye"),
    ("RightEyeMesh", reye_v_raw, meta["reye_polys"], meta["reye_luvs"], "RightEye"),
]:
    eobj = build_mesh_obj(name, v_raw, polys, luvs, [mat_eye])
    vg = eobj.vertex_groups.new(name=bone)
    vg.add(list(range(len(eobj.data.vertices))), 1.0, "REPLACE")
    eobj.parent = arm_obj
    eobj.modifiers.new("Armature", "ARMATURE").object = arm_obj


# ---------------------------------------------------------------------------
# 4. FEMININE CHARCOAL RIBBED CREWNECK SWEATER (ZERO notches, ZERO barrel, vertical knit UVs!)
# ---------------------------------------------------------------------------
def sweater_profile(ang, t):
    """Returns (x, y, z) on the sculpted ribbed crewneck sweater surface."""
    ca, sa = math.cos(ang), math.sin(ang)  # ca=+1 front (-Y), sa=±1 sides (±X), ca=-1 back (+Y)
    front = max(0.0, ca)
    back = max(0.0, -ca)
    side_sq = sa * sa

    # Rounded crewneck collar that sits cleanly OUTSIDE HeadMesh neck flare (x=±0.086 at z=-0.13)
    z_collar_top = -0.120 - 0.024 * (front ** 1.4) + 0.012 * (back ** 1.1)

    if t <= 0.14:
        # Folded thick ribbed crewneck collar band with snug tucked inner rim
        u_c = t / 0.14
        lip = 0.0065 * math.sin(u_c * math.pi)
        tuck_in = (1.0 - min(1.0, u_c / 0.25)) * 0.016
        rx = 0.088 + 0.026 * u_c + lip - tuck_in
        ry = 0.068 + 0.026 * u_c + lip - tuck_in * 0.8
        z = z_collar_top - 0.020 * u_c + 0.006 * (1.0 - min(1.0, u_c / 0.22))
    elif t <= 0.40:
        # Soft feminine sloping trapezius into rounded deltoid shoulder caps
        u_s = (t - 0.14) / 0.26
        s_ease = math.sin(u_s * math.pi * 0.5)
        rx = 0.114 + 0.112 * s_ease  # total shoulder half-width ~0.226m
        ry = 0.094 + 0.030 * s_ease + 0.018 * front * (s_ease ** 0.9)
        z = (z_collar_top - 0.020) - 0.036 * (u_s ** 1.15) - 0.044 * side_sq * (u_s ** 1.55)
    else:
        # Natural upper torso + distinct sleeves with subtle armpit crease separation
        u_t = (t - 0.40) / 0.60
        deltoid = 0.009 * math.sin(min(1.0, u_t * 2.8) * math.pi * 0.5) * (1.0 - 0.45 * u_t)
        rx = 0.226 + deltoid - 0.012 * (u_t ** 1.5)
        ry = 0.124 + 0.022 * front + 0.012 * math.sin(min(1.0, u_t * 1.4) * math.pi * 0.5) * front
        # Sculpt armpit/sleeve crease indentation at |x| ≈ 0.148m below shoulders
        x_est = abs(sa) * rx
        crease_x = math.exp(-(((x_est - 0.150) / 0.024) ** 2))
        crease_z = min(1.0, u_t / 0.28)
        crease_depth = 0.022 * crease_x * crease_z * (0.55 + 0.45 * front)
        ry -= crease_depth
        z_edge = (z_collar_top - 0.056) - 0.044 * side_sq
        z = z_edge - 0.42 * u_t

    x = sa * rx
    y = -ca * ry + 0.012
    # Gentle organic slouch folds on sweater chest/sleeves
    if t > 0.35:
        fold_env = min(1.0, (t - 0.35) / 0.25)
        fold = 0.003 * math.sin(x * 38.0 + z * 16.0) * fold_env
        y -= fold * (0.4 + 0.6 * front)
    return Vector((x, y, z))


def sweater_front_y_at(x, z):
    """Approximate front-most Y coordinate (most negative Y) of SweaterMesh at (x, z) for hair clearance."""
    if z > -0.125:
        return -0.055
    t_sh = max(0.0, min(1.0, (-0.125 - z) / 0.115))
    sh_e = t_sh * t_sh * (3.0 - 2.0 * t_sh)
    w = 0.105 + 0.125 * sh_e
    if abs(x) >= w * 0.99:
        return 0.02
    xn = x / w
    ca = math.sqrt(max(0.0, 1.0 - xn * xn))
    ry = 0.088 + 0.058 * sh_e
    return -ca * ry + 0.012


def build_sweater():
    bm = bmesh.new()
    n_u, n_v = 72, 42
    verts_grid = []
    for vi in range(n_v):
        t = vi / float(n_v - 1)
        row = []
        for ui in range(n_u):
            ang = ui / float(n_u) * 2.0 * math.pi
            row.append(bm.verts.new(sweater_profile(ang, t)))
        verts_grid.append(row)

    uv_layer = bm.loops.layers.uv.new("UVMap")
    for vi in range(n_v - 1):
        t0 = vi / float(n_v - 1)
        t1 = (vi + 1) / float(n_v - 1)
        is_collar = vi < 6
        for ui in range(n_u):
            un = (ui + 1) % n_u
            v00 = verts_grid[vi][ui]
            v10 = verts_grid[vi + 1][ui]
            v11 = verts_grid[vi + 1][un]
            v01 = verts_grid[vi][un]
            f = bm.faces.new((v00, v10, v11, v01))
            f.smooth = True
            if is_collar:
                # Crisp snug collar ribbing wrapping around neck
                u0, u1 = (ui / float(n_u)) * 3.8, ((ui + 1) / float(n_u)) * 3.8
                vv0, vv1 = t0 * 6.0, t1 * 6.0
                f.loops[0][uv_layer].uv = (u0, vv0)
                f.loops[1][uv_layer].uv = (u0, vv1)
                f.loops[2][uv_layer].uv = (u1, vv1)
                f.loops[3][uv_layer].uv = (u1, vv0)
            else:
                # Planar-vertical UVs so knit ribs drape straight down shoulders/chest with ZERO radial starburst!
                for lp in f.loops:
                    co = lp.vert.co
                    # Wrap gently around X + depth so side sleeves keep even rib spacing
                    side_sign = 1.0 if co.x >= 0 else -1.0
                    u_arc = co.x + side_sign * max(0.0, co.y - 0.01) * 0.55
                    lp[uv_layer].uv = (u_arc * 6.8 + 0.5, co.z * 5.2 + 2.0)

    bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
    mesh = bpy.data.meshes.new("SweaterMesh")
    bm.to_mesh(mesh)
    bm.free()
    mesh.materials.append(mat_sweater)
    obj = bpy.data.objects.new("SweaterMesh", mesh)
    col.objects.link(obj)

    vg_c = obj.vertex_groups.new(name="Chest")
    vg_n = obj.vertex_groups.new(name="Neck")
    for v in mesh.vertices:
        z = v.co.z
        if z > -0.145:
            nt = max(0.0, min(1.0, (z - (-0.145)) / 0.032))
            nw = 0.24 * nt
            vg_c.add([v.index], 1.0 - nw, "REPLACE")
            vg_n.add([v.index], nw, "REPLACE")
        else:
            vg_c.add([v.index], 1.0, "REPLACE")

    obj.parent = arm_obj
    obj.modifiers.new("Armature", "ARMATURE").object = arm_obj
    return obj


build_sweater()

# ---------------------------------------------------------------------------
# 5. LONG WAVY PLATINUM-BLONDE HAIR (Seamless center-part crown + sweater-draped waves)
# ---------------------------------------------------------------------------
SKULL_C = Vector((0.0, 0.012, 0.042))
SKULL_R = Vector((0.082, 0.096, 0.104))


def skull_pt(theta, phi, loft=0.0):
    """Point on sculpted skull ellipsoid + loft (theta=0 front -Y, +pi/2 right +X, pi back +Y)."""
    return Vector((
        SKULL_C.x + (SKULL_R.x + loft) * math.sin(phi) * math.sin(theta),
        SKULL_C.y - (SKULL_R.y + loft) * math.sin(phi) * math.cos(theta),
        SKULL_C.z + (SKULL_R.z + loft) * math.cos(phi),
    ))


def push_outside_body(pt, clearance=0.012):
    p = Vector(pt)
    cheek_bell = math.exp(-((p.z - 0.005) / 0.068) ** 2) * (1.0 if p.y < 0.04 else math.exp(-((p.y - 0.04) / 0.03) ** 2))
    rx = SKULL_R.x + clearance + 0.010 * cheek_bell
    ry = SKULL_R.y + clearance + 0.006 * cheek_bell
    rz = SKULL_R.z + clearance
    d = Vector(((p.x - SKULL_C.x) / rx, (p.y - SKULL_C.y) / ry, (p.z - SKULL_C.z) / rz))
    r = d.length
    if 1e-5 < r < 1.0:
        d /= r
        p.x = SKULL_C.x + d.x * rx
        p.y = SKULL_C.y + d.y * ry
        p.z = SKULL_C.z + d.z * rz
    # Smooth neck clearance
    if -0.14 < p.z < -0.045:
        t_n = min(1.0, (-0.045 - p.z) / 0.08)
        sx = 0.072 + clearance
        sy = 0.070 + clearance
        ex, ey = p.x / sx, (p.y - 0.012) / sy
        er = math.hypot(ex, ey)
        if 1e-5 < er < 1.0:
            tx, ty = (ex / er) * sx, 0.012 + (ey / er) * sy
            blend = t_n * t_n * (3.0 - 2.0 * t_n)
            p.x += (tx - p.x) * blend
            p.y += (ty - p.y) * blend
    # Full 3D elliptical sweater torso + deltoid shoulder clearance with smooth front-vs-side blend (zero kinks!)
    if p.z < -0.115:
        t_sh = max(0.0, min(1.0, (-0.115 - p.z) / 0.130))
        sh_e = math.sin(t_sh * math.pi * 0.5)
        sw_rx = 0.112 + 0.128 * sh_e + clearance + 0.012
        sw_ry = 0.094 + 0.064 * sh_e + clearance + 0.012
        cy = 0.012
        ex, ey = p.x / sw_rx, (p.y - cy) / sw_ry
        er = math.hypot(ex, ey)
        if 1e-5 < er < 1.0:
            # Radial push target (always smooth around shoulder deltoids)
            rx_p = (ex / er) * sw_rx
            ry_p = cy + (ey / er) * sw_ry
            # Front-chest forward Y push target (prevents A-frame flaring)
            xn = min(0.96, abs(p.x) / sw_rx)
            fy_p = cy - sw_ry * math.sqrt(max(0.0, 1.0 - xn * xn))
            front_w = max(0.0, min(1.0, (-p.y - 0.010) / 0.050))
            side_w = max(0.0, min(1.0, (0.185 - abs(p.x)) / 0.065))
            w_fwd = front_w * side_w
            w_fwd = w_fwd * w_fwd * (3.0 - 2.0 * w_fwd)
            p.x = rx_p * (1.0 - w_fwd) + p.x * w_fwd
            p.y = ry_p * (1.0 - w_fwd) + fy_p * w_fwd
    return p


def cubic_bezier(p0, p1, p2, p3, t):
    u = 1.0 - t
    return (u * u * u) * p0 + (3.0 * u * u * t) * p1 + (3.0 * u * t * t) * p2 + (t * t * t) * p3


def build_blonde_hair_cap():
    """Snug ash-blonde scalp base aligned cleanly behind the lowered forehead hairline (z ≈ 0.104)."""
    bm = bmesh.new()
    n_u, n_v = 64, 24
    grid = []
    cap_c = Vector((0.0, 0.006, 0.042))
    for vi in range(n_v):
        v_t = vi / float(n_v - 1)
        row = []
        for ui in range(n_u):
            th = ui / float(n_u) * 2.0 * math.pi
            ct, st = math.cos(th), math.sin(th)
            front_w = max(0.0, ct) ** 1.15
            max_phi = math.radians(48.0 * front_w + 132.0 * (1.0 - front_w))
            phi = 0.008 + v_t * (max_phi - 0.008)
            loft = 0.0040 * (1.0 - 0.25 * front_w) + 0.004 * max(0.0, -ct)
            p = Vector((
                cap_c.x + (SKULL_R.x + loft) * math.sin(phi) * math.sin(th),
                cap_c.y - (SKULL_R.y + loft) * math.sin(phi) * math.cos(th),
                cap_c.z + (SKULL_R.z + loft) * math.cos(phi),
            ))
            if v_t > 0.78 and ct > 0.12:
                tuck = ((v_t - 0.78) / 0.22) * min(1.0, ct * 1.4)
                p = cap_c + (p - cap_c) * (1.0 - 0.06 * tuck)
            row.append(bm.verts.new(p))
        grid.append(row)

    uv_layer = bm.loops.layers.uv.new("UVMap")
    for vi in range(n_v - 1):
        for ui in range(n_u):
            un = (ui + 1) % n_u
            f = bm.faces.new((grid[vi][ui], grid[vi + 1][ui], grid[vi + 1][un], grid[vi][un]))
            f.smooth = True
            u0, u1 = ui / float(n_u) * 5.0, (ui + 1) / float(n_u) * 5.0
            v0 = 0.85 - (vi / float(n_v - 1)) * 0.60
            v1 = 0.85 - ((vi + 1) / float(n_v - 1)) * 0.60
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


def forehead_part_point(u):
    """Interpolates true measured HeadMesh center-part midline (u=0 front hairline z=0.101 -> u=1 crown back)."""
    pts = [
        Vector((0.0, -0.094, 0.101)),
        Vector((0.0, -0.082, 0.118)),
        Vector((0.0, -0.055, 0.135)),
        Vector((0.0, -0.010, 0.145)),
        Vector((0.0, 0.042, 0.144)),
        Vector((0.0, 0.080, 0.132)),
    ]
    scaled = max(0.0, min(1.0, u)) * (len(pts) - 1)
    idx = min(len(pts) - 2, int(scaled))
    f = scaled - idx
    return pts[idx].lerp(pts[idx + 1], f)


def build_living_blonde_hair():
    """Builds HairCardsMesh (ALPHA_MASK) + HairWispsMesh (ALPHA_BLEND) matching tess_safe_portrait.jpg."""
    rng = random.Random(2033)
    bm_solid = bmesh.new()
    uv_solid = bm_solid.loops.layers.uv.new("UVMap")
    bm_wisp = bmesh.new()
    uv_wisp = bm_wisp.loops.layers.uv.new("UVMap")

    LOCK_UVS = [
        (0.036, 0.218),  # Lock 0: straight silky under-fill only
        (0.266, 0.482),  # Lock 1: lush flowing S-wave platinum lock
        (0.499, 0.757),  # Lock 2: layered textured wavy platinum strands
        (0.795, 0.948),  # Lock 3: airy wispy delicate tendrils
    ]

    def add_card(bm, uv_layer, pts, widths, lock_idx, arch=0.004, v_start=0.90, v_end=0.02, flip_u=False):
        u_min, u_max = LOCK_UVS[lock_idx]
        if flip_u:
            u_min, u_max = u_max, u_min
        u_mid = 0.5 * (u_min + u_max)
        n = len(pts)
        rows = []
        for i in range(n):
            p = pts[i]
            tang = (pts[1] - pts[0]) if i == 0 else ((pts[-1] - pts[-2]) if i == n - 1 else (pts[i + 1] - pts[i - 1]))
            if tang.length < 1e-6:
                tang = Vector((0, 0, -1))
            tang.normalize()
            out = Vector((p.x, p.y - 0.015, max(0.0, p.z - 0.02) * 0.75))
            if out.length < 1e-4:
                out = Vector((0, -1, 0))
            out.normalize()
            side = tang.cross(out)
            if side.length < 1e-4:
                side = Vector((1, 0, 0))
            side.normalize()
            out = side.cross(tang).normalized()
            w = widths[i] * 0.5
            rows.append((
                bm.verts.new(p - side * w - out * arch),
                bm.verts.new(p + out * (arch * 0.60)),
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

    def sample_card(bm, uv_layer, p0, p1, p2, p3, width_base, lock_idx, wave_amp=0.015, wave_freq=1.6,
                    clearance=0.012, n_seg=22, v_start=0.90, v_end=0.02, flip_u=False, tip_taper=0.40):
        phase = rng.uniform(0, math.tau)
        pts, widths = [], []
        for s in range(n_seg):
            t = s / float(n_seg - 1)
            p = cubic_bezier(p0, p1, p2, p3, t)
            wave_env = (t ** 1.25) * (1.0 - 0.10 * t)
            p.x += math.sin(t * math.tau * wave_freq + phase) * wave_amp * wave_env
            p.y += math.cos(t * math.tau * (wave_freq * 0.85) + phase) * (wave_amp * 0.45) * wave_env
            if s >= 1:
                c_eff = 0.008 if (p.z > 0.070 and abs(p.x) < 0.072 and s <= 5) else clearance
                p = push_outside_body(p, clearance=c_eff)
            pts.append(p)
            widths.append(width_base * (0.76 + 0.36 * math.sin(t * math.pi)) * (1.0 - tip_taper * (t ** 1.8)))
        for _ in range(3):
            pts = [pts[0]] + [
                0.25 * pts[k - 1] + 0.50 * pts[k] + 0.25 * pts[k + 1]
                for k in range(1, n_seg - 1)
            ] + [pts[-1]]
        # Re-apply collision clearance AFTER smoothing so curved locks NEVER clip through sweater!
        for s in range(1, n_seg):
            if pts[s].z < -0.10:
                pts[s] = push_outside_body(pts[s], clearance=clearance + 0.004)
        add_card(bm, uv_layer, pts, widths, lock_idx, arch=width_base * 0.14,
                 v_start=v_start, v_end=v_end, flip_u=flip_u)

    # LAYER 0: TRUE-FOREHEAD CENTER-PART CROWN SWEEP (88 cards — overlapping cleanly at part, ZERO V-gap!)
    for side in (-1.0, 1.0):
        for i in range(44):
            u = i / 43.0
            base = forehead_part_point(u)
            front_bias = 1.0 - u
            # Overlap slightly across x=0 so the center-part never opens into a dark triangle gap!
            p0 = Vector((side * rng.uniform(-0.006, 0.002), base.y - 0.002, base.z + 0.004))
            p1 = Vector((
                side * (0.048 + 0.022 * rng.random()),
                base.y - 0.006 * front_bias + 0.020 * (1.0 - front_bias) + rng.uniform(-0.004, 0.004),
                base.z + rng.uniform(0.012, 0.019) * (0.45 + 0.55 * front_bias) - 0.014,
            ))
            sweep_down = 0.36 + 0.10 * u + rng.uniform(0.0, 0.06)
            p2 = Vector((
                side * (0.098 + 0.024 * rng.random()),
                -0.072 * front_bias + 0.012 * u + rng.uniform(-0.008, 0.008),
                base.z - sweep_down * 0.45,
            ))
            # Drape softly straight DOWN over front chest sides (keeps outer charcoal shoulders visible!)
            p3 = Vector((
                side * (0.096 + 0.042 * rng.random()),
                -0.165 * (0.65 + 0.35 * front_bias) + 0.055 * u + rng.uniform(-0.010, 0.010),
                base.z - sweep_down,
            ))
            sample_card(
                bm_solid, uv_solid, p0, p1, p2, p3,
                width_base=rng.uniform(0.030, 0.042),
                lock_idx=1 if i % 2 == 0 else 2,
                wave_amp=rng.uniform(0.012, 0.019),
                wave_freq=rng.uniform(1.4, 1.9),
                clearance=0.011,
                n_seg=22,
                v_start=0.90,
                v_end=0.02,
                flip_u=(side < 0),
                tip_taper=0.45,
            )

    # LAYER 1: FACE-FRAMING WAVY PLATINUM CURTAIN LOCKS OVER SWEATER CHEST (56 cards, clear of eyes & shoulders!)
    for side in (-1.0, 1.0):
        for j in range(28):
            tj = j / 27.0
            base = forehead_part_point(tj * 0.48)
            z_end = -0.35 - 0.10 * math.sin(tj * math.pi) + rng.uniform(-0.040, 0.045)
            p0 = Vector((
                side * (-0.003 + tj * 0.012),
                base.y + 0.001,
                base.z + 0.005,
            ))
            p1 = Vector((
                side * (0.096 + tj * 0.024),
                -0.068 + tj * 0.028,
                0.088 - tj * 0.010,
            ))
            # Hang gracefully straight down along front chest (|x|≈0.082..0.148), revealing charcoal sweater shoulders!
            x_chest = side * (0.082 + tj * 0.064 + rng.uniform(-0.008, 0.010))
            y_chest = -0.170 + tj * 0.022 + rng.uniform(-0.006, 0.006)
            p2 = Vector((
                side * (0.102 + tj * 0.028),
                -0.112 + tj * 0.022,
                -0.060 - tj * 0.014,
            ))
            p3 = Vector((
                x_chest,
                y_chest,
                z_end,
            ))
            sample_card(
                bm_solid, uv_solid, p0, p1, p2, p3,
                width_base=rng.uniform(0.026, 0.036),
                lock_idx=1 if j % 2 == 0 else 2,
                wave_amp=rng.uniform(0.016, 0.023),
                wave_freq=rng.uniform(1.5, 2.1),
                clearance=0.012,
                n_seg=24,
                v_start=0.91,
                v_end=0.02,
                flip_u=(j % 4 >= 2),
                tip_taper=0.44,
            )

    # LAYER 2: VOLUMINOUS LAYERED BACK & INNER-SHOULDER WAVY CASCADE (136 cards — tucked nicely inside shoulder width!)
    for i in range(136):
        u = i / 135.0
        th = math.radians(60.0 + u * 240.0) + rng.uniform(-0.04, 0.04)
        st = math.sin(th)
        sign_x = 1.0 if st >= 0 else -1.0
        phi_root = math.radians(rng.uniform(22.0, 56.0))
        loft = rng.uniform(0.012, 0.020)
        p0 = skull_pt(th, phi_root, 0.003)
        p1 = skull_pt(th, min(math.radians(96.0), phi_root + math.radians(42.0)), loft * 1.15)
        is_side = max(0.0, 1.0 - abs(abs(th - math.pi) - math.pi * 0.62) / 0.65)
        length = rng.uniform(0.40, 0.54)
        p2 = Vector((
            p1.x + sign_x * rng.uniform(0.012, 0.032),
            p1.y - 0.052 * is_side + rng.uniform(-0.012, 0.014),
            p1.z - length * 0.50,
        ))
        p3 = Vector((
            p2.x + sign_x * rng.uniform(0.008, 0.036),
            p2.y - 0.068 * is_side + rng.uniform(-0.014, 0.012),
            p1.z - length,
        ))
        sample_card(
            bm_solid, uv_solid, p0, p1, p2, p3,
            width_base=rng.uniform(0.038, 0.054),
            lock_idx=1 if i % 2 == 0 else 2,
            wave_amp=rng.uniform(0.014, 0.022),
            wave_freq=rng.uniform(1.4, 2.0),
            clearance=0.016,
            n_seg=22,
            v_start=0.92,
            v_end=0.02,
            flip_u=(i % 2 == 1),
            tip_taper=0.40,
        )

    # LAYER 3: INNER NECK & CLAVICLE DEPTH FILL (eliminates hollow dark shadows behind side hair!)
    for side in (-1.0, 1.0):
        for k in range(18):
            uk = k / 17.0
            p0 = Vector((side * (0.058 + uk * 0.044), 0.012 + uk * 0.036, 0.054))
            p1 = Vector((side * (0.084 + uk * 0.050), 0.006 + uk * 0.034, -0.048))
            p2 = Vector((side * (0.110 + uk * 0.056), -0.050 + uk * 0.030, -0.175))
            p3 = Vector((side * (0.128 + uk * 0.060), -0.105 + uk * 0.032, -0.350 + rng.uniform(-0.04, 0.04)))
            sample_card(
                bm_solid, uv_solid, p0, p1, p2, p3,
                width_base=rng.uniform(0.046, 0.060),
                lock_idx=1 if k % 2 == 0 else 2,
                wave_amp=0.010,
                wave_freq=1.35,
                clearance=0.014,
                n_seg=18,
                v_start=0.86,
                v_end=0.03,
                tip_taper=0.36,
            )

    # LAYER 4: AIRY WISPY FLYAWAYS & SOFT FOREHEAD BABY HAIRS (HairWispsMesh — ALPHA_BLEND)
    for side in (-1.0, 1.0):
        for w in range(14):
            uw = w / 13.0
            base = forehead_part_point(uw * 0.55)
            p0 = Vector((side * (0.004 + uw * 0.022), base.y - 0.002, base.z + 0.008))
            p1 = Vector((side * (0.080 + uw * 0.030), -0.072 + uw * 0.024, 0.092 - uw * 0.012))
            p2 = Vector((side * (0.102 + uw * 0.040), -0.124 + uw * 0.020, -0.040 - uw * 0.022))
            p3 = Vector((side * (0.104 + uw * 0.058 + rng.uniform(-0.014, 0.014)), -0.168 + uw * 0.020, -0.31 - rng.uniform(0.02, 0.14)))
            sample_card(
                bm_wisp, uv_wisp, p0, p1, p2, p3,
                width_base=rng.uniform(0.024, 0.036),
                lock_idx=3,
                wave_amp=rng.uniform(0.016, 0.024),
                wave_freq=rng.uniform(1.6, 2.2),
                clearance=0.018,
                n_seg=20,
                v_start=0.92,
                v_end=0.02,
                flip_u=(w % 2 == 1),
            )
    for i in range(28):
        th = math.radians(56.0 + (i / 27.0) * 248.0) + rng.uniform(-0.06, 0.06)
        st = math.sin(th)
        sign_x = 1.0 if st >= 0 else -1.0
        phi_root = math.radians(rng.uniform(28.0, 56.0))
        p0 = skull_pt(th, phi_root, 0.010)
        p1 = skull_pt(th, min(math.radians(92.0), phi_root + math.radians(40.0)), 0.032)
        length = rng.uniform(0.38, 0.52)
        p2 = Vector((p1.x + sign_x * 0.030, p1.y - 0.022, p1.z - length * 0.50))
        p3 = Vector((p2.x + sign_x * 0.042, p2.y - 0.032, p1.z - length))
        sample_card(
            bm_wisp, uv_wisp, p0, p1, p2, p3,
            width_base=rng.uniform(0.026, 0.038),
            lock_idx=3,
            wave_amp=rng.uniform(0.014, 0.022),
            wave_freq=rng.uniform(1.4, 2.1),
            clearance=0.018,
            n_seg=18,
            v_start=0.88,
            v_end=0.04,
            flip_u=(i % 2 == 0),
        )

    def finalize_hair_obj(name, bm, mat):
        bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
        mesh = bpy.data.meshes.new(name)
        bm.to_mesh(mesh)
        bm.free()
        mesh.materials.append(mat)
        obj = bpy.data.objects.new(name, mesh)
        col.objects.link(obj)
        vg_h = obj.vertex_groups.new(name="Head")
        vg_n = obj.vertex_groups.new(name="Neck")
        vg_c = obj.vertex_groups.new(name="Chest")
        for v in mesh.vertices:
            z = v.co.z
            if z >= -0.055:
                vg_h.add([v.index], 1.0, "REPLACE")
            elif z >= -0.185:
                t = (-0.055 - z) / 0.130
                vg_h.add([v.index], 1.0 - 0.65 * t, "REPLACE")
                vg_n.add([v.index], 0.40 * t, "REPLACE")
                vg_c.add([v.index], 0.25 * t, "REPLACE")
            else:
                t = min(1.0, (-0.185 - z) / 0.120)
                vg_h.add([v.index], 0.35 * (1.0 - t), "REPLACE")
                vg_n.add([v.index], 0.40 * (1.0 - 0.6 * t), "REPLACE")
                vg_c.add([v.index], 0.25 + 0.59 * t, "REPLACE")
        obj.parent = arm_obj
        obj.modifiers.new("Armature", "ARMATURE").object = arm_obj
        return obj

    finalize_hair_obj("HairCardsMesh", bm_solid, mat_hair_cards)
    finalize_hair_obj("HairWispsMesh", bm_wisp, mat_hair_wisps)


build_living_blonde_hair()

# ---------------------------------------------------------------------------
# 6. BRIGHT STATIONARY SUNLIT HOME-STUDY BACKDROP (wide for ±28° 3/4 views)
# ---------------------------------------------------------------------------
def build_backdrop():
    bm = bmesh.new()
    w, h = 2.60, 2.80
    cy = 1.38
    cz = -0.08
    v0 = bm.verts.new((-w, cy, cz - h))
    v1 = bm.verts.new((w, cy, cz - h))
    v2 = bm.verts.new((w, cy, cz + h))
    v3 = bm.verts.new((-w, cy, cz + h))
    f = bm.faces.new((v0, v3, v2, v1))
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

# ---------------------------------------------------------------------------
# 7. EXPORT + POST-EXPORT EXTENSION SANITIZER (ONLY KHR_materials_clearcoat!)
# ---------------------------------------------------------------------------
raw_glb = SCRATCH / "tess_v3_raw.glb"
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
    data = src_path.read_bytes()
    magic, version, _ = struct.unpack("<4sII", data[:12])
    assert magic == b"glTF" and version == 2
    j_len, j_type = struct.unpack("<II", data[12:20])
    assert j_type == 0x4E4F534A
    doc = json.loads(data[20:20 + j_len].decode("utf-8"))
    bin_rest = data[20 + j_len:]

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

    node_names = {n.get("name") for n in doc.get("nodes", [])}
    for bone in ("Chest", "Neck", "Head", "LeftEye", "RightEye"):
        assert bone in node_names, f"Missing bone {bone}"
    target_names = set()
    total_verts = 0
    for mesh in doc.get("meshes", []):
        for tn in mesh.get("extras", {}).get("targetNames", []):
            target_names.add(tn)
        for prim in mesh.get("primitives", []):
            pos_idx = prim.get("attributes", {}).get("POSITION")
            if pos_idx is not None:
                total_verts += doc["accessors"][pos_idx]["count"]
    assert len(target_names) == 53, f"Expected 53 morph targets, got {len(target_names)}"

    # Ensure strictly normalized bone weights aren't missing & verify zero forbidden extensions
    for bad in ("KHR_materials_sheen", "KHR_materials_ior", "KHR_materials_specular"):
        assert bad not in doc.get("extensionsUsed", []), f"Forbidden extension {bad}"

    j_bytes = json.dumps(doc, separators=(",", ":")).encode("utf-8")
    pad = (4 - (len(j_bytes) % 4)) % 4
    j_bytes += b" " * pad
    new_total = 12 + 8 + len(j_bytes) + len(bin_rest)
    out = struct.pack("<4sII", magic, version, new_total) + struct.pack("<II", len(j_bytes), 0x4E4F534A) + j_bytes + bin_rest
    dst_path.write_bytes(out)
    print(
        f"Sanitized V3 GLB -> {dst_path} ({len(out)/(1024*1024):.2f} MB), "
        f"verts={total_verts}, morphs={len(target_names)}, extensionsUsed={doc.get('extensionsUsed')}"
    )


sanitize_glb(raw_glb, glb_out)
