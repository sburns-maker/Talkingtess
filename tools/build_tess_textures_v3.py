"""Build upgraded v3 canonical Tess PBR textures matching tess_safe_portrait.jpg.

Outputs to <ART>/scratch/textures_v3/ and updates nothing outside scratch/
(studio_backdrop.jpg is kept bright & airy for both Filament 3D and Cycles verification).
"""

import json
import math
import pathlib
import numpy as np
from PIL import Image, ImageDraw, ImageFilter
from scipy.ndimage import distance_transform_edt, gaussian_filter

ART = pathlib.Path(
    "/home/antigravity/.gemini/jetski/brain/v1/default/jetski_remote_agents_3p_devbox/943f3d5f-b66e-40a9-8078-855691bc7a94"
)
SCRATCH = ART / "scratch"
TEX_DIR = SCRATCH / "textures_v3"
TEX_DIR.mkdir(parents=True, exist_ok=True)
REPO = pathlib.Path("/home/antigravity/TalkingTess-hotfix")

obj_path = SCRATCH / "tess_sculpted_neutral.obj"
verts, uvs = [], []
faces_by_mtl = {}
mtl = None
with open(obj_path) as f:
    for line in f:
        if line.startswith("v "):
            verts.append([float(x) for x in line.split()[1:4]])
        elif line.startswith("vt "):
            uvs.append([float(x) for x in line.split()[1:3]])
        elif line.startswith("usemtl "):
            mtl = line.split()[1].strip()
            faces_by_mtl.setdefault(mtl, [])
        elif line.startswith("f "):
            face = []
            for tok in line.split()[1:]:
                p = tok.split("/")
                face.append((int(p[0]) - 1, int(p[1]) - 1 if len(p) > 1 and p[1] else -1))
            faces_by_mtl[mtl].append(face)

verts = np.array(verts, dtype=np.float64) * 0.01
uvs = np.array(uvs, dtype=np.float64)

vnorm = np.zeros_like(verts)
for flist in faces_by_mtl.values():
    for face in flist:
        for i in range(1, len(face) - 1):
            i0, i1, i2 = face[0][0], face[i][0], face[i + 1][0]
            n = np.cross(verts[i1] - verts[i0], verts[i2] - verts[i0])
            vnorm[i0] += n
            vnorm[i1] += n
            vnorm[i2] += n
vnorm = np.divide(vnorm, np.maximum(np.linalg.norm(vnorm, axis=1, keepdims=True), 1e-8))

# Measure sclera iris UV radius
sclera_vi = sorted({vi for f in faces_by_mtl["M_ScleraLeft"] for vi, _ in f})
eye_c = verts[sclera_vi].mean(axis=0)
sclera_uv_map = {vi: uvs[uvi] for f in faces_by_mtl["M_ScleraLeft"] for vi, uvi in f if uvi >= 0}
pairs = []
for vi, uv in sclera_uv_map.items():
    d = verts[vi] - eye_c
    d /= np.linalg.norm(d)
    ang = math.acos(max(-1.0, min(1.0, d[2])))
    r_uv = math.hypot(uv[0] - 0.5, uv[1] - 0.5)
    if r_uv < 0.48:
        pairs.append((ang, r_uv))
pairs.sort()
r_iris_uv = np.interp(math.radians(28.5), [p[0] for p in pairs], [p[1] for p in pairs])

# ---------------------------------------------------------------------------
# 1. WARM-FAIR CANONICAL FACE ALBEDO (matches tess_safe_portrait.jpg warmth)
# ---------------------------------------------------------------------------
cam = json.load(open(SCRATCH / "ortho_cam.json"))
ortho_scale, cx, cy = cam["ortho_scale"], cam["center_x"], cam["center_z"]

ref_face_path = sorted(ART.glob("tess_canonical_face_albedo_*.jpg"))[-1]
ref_arr = np.array(Image.open(ref_face_path).convert("RGB"), dtype=np.float32) / 255.0
ref_h, ref_w = ref_arr.shape[:2]

cheek_patch = ref_arr[int(ref_h * 0.48):int(ref_h * 0.56), int(ref_w * 0.57):int(ref_w * 0.63)]
neck_patch = ref_arr[int(ref_h * 0.72):int(ref_h * 0.80), int(ref_w * 0.44):int(ref_w * 0.56)]


def calibrate_skin_srgb(rgb):
    """Preserve natural warm-fair rose-peach complexion while rolling off harsh highlights."""
    out = rgb.copy()
    hi = np.maximum(0.0, out - 0.79)
    out = np.where(out > 0.79, 0.79 + hi * 0.50, out)
    # Sunlit warm-fair balance matching tess_safe_portrait.jpg (removes pale gray-blue cast)
    out = out * np.array([0.96, 0.915, 0.865], dtype=np.float32)
    lum = 0.299 * out[..., 0] + 0.587 * out[..., 1] + 0.114 * out[..., 2]
    out = lum[..., None] + (out - lum[..., None]) * 1.12
    return np.clip(out, 0.0, 1.0)


ref_cal = calibrate_skin_srgb(ref_arr)
skin_mean = calibrate_skin_srgb(cheek_patch).mean(axis=(0, 1))
neck_mean = calibrate_skin_srgb(neck_patch).mean(axis=(0, 1))
print("V3 cheek RGB:", np.round(skin_mean * 255, 1), "neck RGB:", np.round(neck_mean * 255, 1))

RES = 1024


def rasterize_uv_attributes(flist, u_offset=0.0):
    pos_map = np.zeros((RES, RES, 3), dtype=np.float32)
    nrm_map = np.zeros((RES, RES, 3), dtype=np.float32)
    mask = np.zeros((RES, RES), dtype=bool)
    for face in flist:
        for i in range(1, len(face) - 1):
            tri = [face[0], face[i], face[i + 1]]
            pts_uv = np.array([[uvs[uvi][0] - u_offset, 1.0 - uvs[uvi][1]] for _, uvi in tri]) * (RES - 1)
            pts_p = np.array([verts[vi] for vi, _ in tri], dtype=np.float32)
            pts_n = np.array([vnorm[vi] for vi, _ in tri], dtype=np.float32)
            minx = max(0, int(math.floor(pts_uv[:, 0].min())))
            maxx = min(RES - 1, int(math.ceil(pts_uv[:, 0].max())))
            miny = max(0, int(math.floor(pts_uv[:, 1].min())))
            maxy = min(RES - 1, int(math.ceil(pts_uv[:, 1].max())))
            if minx > maxx or miny > maxy:
                continue
            gx, gy = np.meshgrid(
                np.arange(minx, maxx + 1, dtype=np.float32),
                np.arange(miny, maxy + 1, dtype=np.float32),
            )
            v0x, v0y = pts_uv[1, 0] - pts_uv[0, 0], pts_uv[1, 1] - pts_uv[0, 1]
            v1x, v1y = pts_uv[2, 0] - pts_uv[0, 0], pts_uv[2, 1] - pts_uv[0, 1]
            denom = v0x * v1y - v1x * v0y
            if abs(denom) < 1e-8:
                continue
            rx, ry = gx - pts_uv[0, 0], gy - pts_uv[0, 1]
            b1 = (rx * v1y - ry * v1x) / denom
            b2 = (v0x * ry - v0y * rx) / denom
            b0 = 1.0 - b1 - b2
            inside = (b0 >= -1e-4) & (b1 >= -1e-4) & (b2 >= -1e-4)
            if not np.any(inside):
                continue
            pos_map[miny:maxy + 1, minx:maxx + 1][inside] = (
                b0[..., None] * pts_p[0] + b1[..., None] * pts_p[1] + b2[..., None] * pts_p[2]
            )[inside]
            nrm_map[miny:maxy + 1, minx:maxx + 1][inside] = (
                b0[..., None] * pts_n[0] + b1[..., None] * pts_n[1] + b2[..., None] * pts_n[2]
            )[inside]
            mask[miny:maxy + 1, minx:maxx + 1][inside] = True
    return pos_map, nrm_map, mask


uv_pos, uv_nrm, uv_mask = rasterize_uv_attributes(faces_by_mtl["M_Face"], 0.0)
uv_nrm = np.divide(uv_nrm, np.maximum(np.linalg.norm(uv_nrm, axis=-1, keepdims=True), 1e-6))

proj_u = (uv_pos[..., 0] - cx) / ortho_scale + 0.5
proj_v = 0.5 - (uv_pos[..., 1] - cy) / ortho_scale
px = np.clip(proj_u * (ref_w - 1), 0, ref_w - 1.001)
py = np.clip(proj_v * (ref_h - 1), 0, ref_h - 1.001)
x0, y0 = px.astype(np.int32), py.astype(np.int32)
fx, fy = (px - x0)[..., None], (py - y0)[..., None]
sampled = (
    ref_cal[y0, x0] * (1 - fx) * (1 - fy)
    + ref_cal[y0, x0 + 1] * fx * (1 - fy)
    + ref_cal[y0 + 1, x0] * (1 - fx) * fy
    + ref_cal[y0 + 1, x0 + 1] * fx * fy
)

sat = sampled.max(axis=-1) - sampled.min(axis=-1)
is_bg = (sat < 0.04) & (sampled.mean(axis=-1) < 0.42)

rng = np.random.default_rng(108)
grain = gaussian_filter(rng.normal(0, 0.0085, (RES, RES)), sigma=0.75)
macro_var = gaussian_filter(rng.normal(0, 0.011, (RES, RES)), sigma=14.0)
y_grad = np.linspace(0, 1, RES, dtype=np.float32)[:, None]
base_skin = (1 - y_grad)[..., None] * skin_mean + y_grad[..., None] * neck_mean
base_skin = np.clip(base_skin + (grain + macro_var)[..., None], 0.0, 1.0)

front_w = np.clip((uv_nrm[..., 2] - 0.14) / 0.42, 0.0, 1.0)
front_w[is_bg] = 0.0
front_w = gaussian_filter(front_w, sigma=2.5)
front_w[~uv_mask] = 0.0

face_albedo = sampled * front_w[..., None] + base_skin * (1.0 - front_w[..., None])

# Warm natural rose-peach cheeks & subtle nose-tip warmth matching tess_safe_portrait.jpg
cheek_l = np.exp(-(((uv_pos[..., 0] + 0.042) / 0.027) ** 2 + ((uv_pos[..., 1] - 0.003) / 0.022) ** 2))
cheek_r = np.exp(-(((uv_pos[..., 0] - 0.042) / 0.027) ** 2 + ((uv_pos[..., 1] - 0.003) / 0.022) ** 2))
nose_tip = np.exp(-((uv_pos[..., 0] / 0.014) ** 2 + ((uv_pos[..., 1] + 0.006) / 0.013) ** 2)) * 0.34
blush_w = np.clip(cheek_l + cheek_r + nose_tip, 0.0, 1.0) * (uv_nrm[..., 2] > 0.25) * uv_mask
blush_w = gaussian_filter(blush_w.astype(np.float32), sigma=7.5)[..., None]
blush_tint = np.array([0.86, 0.56, 0.52], dtype=np.float32)
face_albedo = face_albedo * (1.0 - 0.16 * blush_w) + blush_tint * (0.16 * blush_w)

# Soft muted rose-mauve lips matching tess_safe_portrait.jpg
lip_box = (
    (np.abs(uv_pos[..., 0]) < 0.031)
    & (uv_pos[..., 1] > -0.056)
    & (uv_pos[..., 1] < -0.026)
    & (uv_pos[..., 2] > 0.082)
    & uv_mask
)
red_excess = face_albedo[..., 0] - 0.5 * (face_albedo[..., 1] + face_albedo[..., 2])
lip_detect = lip_box & (red_excess > 0.062)
lip_f = gaussian_filter(lip_detect.astype(np.float32), sigma=2.0)[..., None]
lip_rich = np.array([0.62, 0.35, 0.37], dtype=np.float32)
face_albedo = face_albedo * (1.0 - 0.34 * lip_f) + (face_albedo * 0.42 + lip_rich * 0.58) * (0.34 * lip_f)

# Dilate valid UV islands smoothly into borders
_, idx_nearest = distance_transform_edt(~uv_mask, return_indices=True)
face_albedo_dilated = face_albedo[idx_nearest[0], idx_nearest[1]]

# Inner mouth gap tint
yy_i, xx_i = np.mgrid[0:RES, 0:RES]
in_mouth_hole = (~uv_mask) & (xx_i > 380) & (xx_i < 644) & (yy_i > 520) & (yy_i < 625)
if np.any(in_mouth_hole):
    dist_m = distance_transform_edt(~in_mouth_hole)
    hole_soft = gaussian_filter((in_mouth_hole | ((~uv_mask) & (dist_m < 14))).astype(np.float32), sigma=6.0)[..., None]
    inner_lip_col = np.array([0.48, 0.25, 0.27], dtype=np.float32)
    face_albedo_dilated = face_albedo_dilated * (1.0 - hole_soft * 0.78) + inner_lip_col * (hole_soft * 0.78)

# Soft dark-brown lash-line tightline along eyelid opening borders
in_eye_hole_l = (~uv_mask) & (xx_i > 240) & (xx_i < 430) & (yy_i > 240) & (yy_i < 330)
in_eye_hole_r = (~uv_mask) & (xx_i > 590) & (xx_i < 785) & (yy_i > 240) & (yy_i < 330)
in_eye_holes = in_eye_hole_l | in_eye_hole_r
if np.any(in_eye_holes):
    dist_eye = distance_transform_edt(~in_eye_holes)
    tightline = np.exp(-((dist_eye / 4.8) ** 2)) * uv_mask
    tightline = gaussian_filter(tightline.astype(np.float32), sigma=1.1)[..., None]
    liner_col = np.array([0.13, 0.095, 0.085], dtype=np.float32)
    face_albedo_dilated = face_albedo_dilated * (1.0 - 0.68 * tightline) + liner_col * (0.68 * tightline)

# Subtle sculpted ash-taupe eyebrows matching tess_safe_portrait.jpg
brow_zone = (
    (np.abs(uv_pos[..., 0]) > 0.012)
    & (np.abs(uv_pos[..., 0]) < 0.056)
    & (uv_pos[..., 1] > 0.044)
    & (uv_pos[..., 1] < 0.072)
    & (uv_pos[..., 2] > 0.080)
    & uv_mask
)
brow_lum = face_albedo_dilated.mean(axis=-1)
brow_hair = brow_zone & (brow_lum < skin_mean.mean() * 0.90)
if np.any(brow_hair):
    brow_w = gaussian_filter(brow_hair.astype(np.float32), sigma=1.5)[..., None]
    face_albedo_dilated = face_albedo_dilated * (1.0 - 0.30 * brow_w) + np.array([0.29, 0.23, 0.19], dtype=np.float32) * (0.30 * brow_w)

# Soft feathered ash-blonde root/baby-hair shadow right at top/temple forehead margin
# so the crown hair blends seamlessly into the forehead instead of a stark bald edge
scalp_edge = np.clip((uv_pos[..., 1] - 0.096) / 0.022, 0.0, 1.0)
temple_edge = np.clip((np.abs(uv_pos[..., 0]) - 0.062) / 0.018, 0.0, 1.0) * np.clip((uv_pos[..., 1] - 0.058) / 0.032, 0.0, 1.0)
hair_wisp_noise = gaussian_filter(rng.normal(0.5, 0.22, (RES, RES)), sigma=(1.2, 5.5))
soft_root_w = np.clip((np.maximum(scalp_edge * 0.85, temple_edge * 0.65)) * (0.65 + 0.55 * hair_wisp_noise), 0.0, 0.88)
soft_root_w = gaussian_filter(soft_root_w.astype(np.float32), sigma=3.5) * uv_mask
ash_root_col = np.array([0.48, 0.42, 0.35], dtype=np.float32)
face_albedo_dilated = face_albedo_dilated * (1.0 - soft_root_w[..., None] * 0.68) + ash_root_col * (soft_root_w[..., None] * 0.68)

Image.fromarray((np.clip(face_albedo_dilated, 0, 1) * 255).astype(np.uint8)).save(TEX_DIR / "face_albedo.png")

# ---------------------------------------------------------------------------
# 2. FACE NORMAL & ORM (realistic soft skin micro-detail + dewy lips)
# ---------------------------------------------------------------------------
gray = (
    0.299 * face_albedo_dilated[..., 0]
    + 0.587 * face_albedo_dilated[..., 1]
    + 0.114 * face_albedo_dilated[..., 2]
)
highpass = gray - gaussian_filter(gray, sigma=2.2)
pore_noise = gaussian_filter(rng.normal(0, 0.0052, (RES, RES)), sigma=0.7)
# Fine vertical lip micro-creases
lip_crease = np.sin(np.linspace(0, 1, RES, dtype=np.float32)[None, :] * 240.0 * math.pi) * 0.0025
lip_mask_f = gaussian_filter(lip_box.astype(np.float32), sigma=3.0)
height = (highpass * 1.15 + pore_noise * 0.48) * (1.0 + 0.9 * lip_mask_f) + lip_crease * lip_f[..., 0]
gy, gx = np.gradient(height)
nx, ny, nz_m = -gx * 2.6, gy * 2.6, np.ones_like(gx)
inv_l = 1.0 / np.sqrt(nx * nx + ny * ny + nz_m * nz_m)
nrm_rgb = np.stack([(nx * inv_l) * 0.5 + 0.5, (ny * inv_l) * 0.5 + 0.5, (nz_m * inv_l) * 0.5 + 0.5], axis=-1)
Image.fromarray((np.clip(nrm_rgb, 0, 1) * 255).astype(np.uint8)).save(TEX_DIR / "face_normal.png")

rough = np.full((RES, RES), 0.53, dtype=np.float32)
tzone = (
    ((np.abs(uv_pos[..., 0]) < 0.022) & (uv_pos[..., 1] > -0.02) & (uv_pos[..., 1] < 0.075))
    | ((np.abs(uv_pos[..., 0]) < 0.046) & (uv_pos[..., 1] > 0.055) & (uv_pos[..., 1] < 0.095))
) & uv_mask
tzone_f = gaussian_filter(tzone.astype(np.float32), sigma=10.0)
rough = rough * (1 - tzone_f) + 0.40 * tzone_f
rough = rough * (1 - lip_f[..., 0]) + 0.30 * lip_f[..., 0]
rough = np.clip(rough + pore_noise * 1.6, 0.24, 0.82)

ao = np.ones((RES, RES), dtype=np.float32)
nostril = (
    (np.abs(uv_pos[..., 0]) < 0.018)
    & (uv_pos[..., 1] > -0.020)
    & (uv_pos[..., 1] < -0.005)
    & (uv_nrm[..., 1] < -0.5)
    & uv_mask
)
ao[nostril] = 0.48
# Subtle eye socket upper crease & under-chin shadow AO
upper_socket = (
    (np.abs(uv_pos[..., 0]) > 0.016)
    & (np.abs(uv_pos[..., 0]) < 0.046)
    & (uv_pos[..., 1] > 0.038)
    & (uv_pos[..., 1] < 0.054)
    & (uv_pos[..., 2] > 0.076)
    & uv_mask
)
ao[upper_socket] = 0.86
under_chin = (uv_pos[..., 1] < -0.078) & (uv_pos[..., 1] > -0.135) & (uv_nrm[..., 1] < -0.22) & uv_mask
ao[under_chin] = 0.74
ao = gaussian_filter(ao, sigma=3.5)
Image.fromarray((np.clip(np.stack([ao, rough, np.zeros_like(rough)], axis=-1), 0, 1) * 255).astype(np.uint8)).save(
    TEX_DIR / "face_orm.png"
)

# ---------------------------------------------------------------------------
# 3. BACKHEAD + WARM MATCHED NECK + ASH-BLONDE SCALP (512x512)
# ---------------------------------------------------------------------------
BRES = 512
bh_pos, _, bh_mask = rasterize_uv_attributes(faces_by_mtl["M_BackHead"], 1.0)
bh_pos5, bh_mask5 = bh_pos[::2, ::2], bh_mask[::2, ::2]
scalp = ((bh_pos5[..., 1] > 0.056) | ((bh_pos5[..., 1] > -0.036) & (bh_pos5[..., 2] < 0.016))) & bh_mask5
scalp_f = gaussian_filter(scalp.astype(np.float32), sigma=10.0)[..., None]
bh_grain = gaussian_filter(rng.normal(0, 0.009, (BRES, BRES)), sigma=0.9)[..., None]
blonde_scalp_col = np.array([0.45, 0.39, 0.32], dtype=np.float32)
bh_albedo = np.clip(neck_mean * (1 - scalp_f) + blonde_scalp_col * scalp_f + bh_grain, 0.0, 1.0)
Image.fromarray((bh_albedo * 255).astype(np.uint8)).save(TEX_DIR / "backhead_albedo.png")

# ---------------------------------------------------------------------------
# 4. RICH NATURAL BLUE-GREEN / SLATE-TEAL EYES (natural warm sclera + top AO)
# ---------------------------------------------------------------------------
iris_path = sorted(ART.glob("tess_canonical_iris_*.jpg"))[-1]
iris_src = np.array(Image.open(iris_path).convert("RGB"), dtype=np.float32) / 255.0
# Enrich blue-green / slate-teal depth so iris never washes out icy-white under bright studio light
iris_deep = iris_src * np.array([0.66, 0.77, 0.78], dtype=np.float32)
i_lum = 0.299 * iris_deep[..., 0] + 0.587 * iris_deep[..., 1] + 0.114 * iris_deep[..., 2]
iris_deep = np.clip(i_lum[..., None] + (iris_deep - i_lum[..., None]) * 1.24, 0.0, 1.0)

ERES = 1024
yy, xx = np.mgrid[0:ERES, 0:ERES].astype(np.float32) / (ERES - 1)
dx, dy = xx - 0.5, yy - 0.5
rr = np.hypot(dx, dy)
periph = np.clip((rr - r_iris_uv * 1.12) / 0.28, 0.0, 1.0)
mottle = gaussian_filter(rng.normal(0, 0.009, (ERES, ERES)), sigma=12.0) * periph
# Warm natural off-white sclera (never stark glowing paper white!)
sclera_col = np.stack([
    0.81 - 0.05 * periph + mottle,
    0.78 - 0.09 * periph + mottle * 0.5,
    0.76 - 0.11 * periph + mottle * 0.5,
], axis=-1)

iris_scale = 0.452 / (r_iris_uv * 1.13)
ix = np.clip((dx * iris_scale + 0.5) * (iris_deep.shape[1] - 1), 0, iris_deep.shape[1] - 1.001)
iy = np.clip((dy * iris_scale + 0.5) * (iris_deep.shape[0] - 1), 0, iris_deep.shape[0] - 1.001)
iris_mapped = iris_deep[iy.astype(np.int32), ix.astype(np.int32)]
iris_alpha = np.clip((r_iris_uv * 1.13 - rr) / (r_iris_uv * 0.085), 0.0, 1.0)

# Defined dark slate-blue outer limbal ring matching tess_safe_portrait.jpg
limbus = np.exp(-(((rr - r_iris_uv * 1.03) / (r_iris_uv * 0.075)) ** 2)) * 0.62
eye_albedo = sclera_col * (1 - iris_alpha[..., None]) + iris_mapped * iris_alpha[..., None]
eye_albedo = eye_albedo * (1 - limbus[..., None]) + np.array([0.07, 0.11, 0.14]) * limbus[..., None]

# Subtle smooth upper-eyelid shadow gradient (no hard horizontal crease!)
top_shadow = (0.5 + 0.5 * np.tanh((-dy - 0.085) * 9.5)) * 0.24
eye_albedo = eye_albedo * (1.0 - top_shadow[..., None])

pupil_r = r_iris_uv * 0.315
pupil_a = np.clip((pupil_r - rr) / (pupil_r * 0.11), 0.0, 1.0)[..., None]
eye_albedo = eye_albedo * (1 - pupil_a) + np.array([0.010, 0.012, 0.016]) * pupil_a
Image.fromarray((np.clip(eye_albedo, 0, 1) * 255).astype(np.uint8)).save(TEX_DIR / "eye_albedo.png")

# ---------------------------------------------------------------------------
# 5. FULLER, NATURAL DARK-ESPRESSO EYELASHES (1024x1024, 6 rows x 2 cols)
# ---------------------------------------------------------------------------
LRES = 1024
lash_img = Image.new("RGBA", (LRES, LRES), (0, 0, 0, 0))
draw = ImageDraw.Draw(lash_img)
rng_l = np.random.default_rng(79)
for row in range(6):
    y_top = int(row * (LRES / 6.0))
    y_bot = int((row + 1) * (LRES / 6.0))
    strip_h = y_bot - y_top
    is_upper = row < 3
    for col in range(2):
        x_start = int(col * (LRES / 2.0)) + 4
        x_end = int((col + 1) * (LRES / 2.0)) - 4
        root_alpha = 215 if is_upper else 120
        draw.rectangle(
            [(x_start, y_bot - (10 if is_upper else 5)), (x_end, y_bot)],
            fill=(26, 18, 15, root_alpha),
        )
        n_hairs = 136 if is_upper else 84
        for h in range(n_hairs):
            t = h / float(n_hairs - 1)
            arch = (0.48 + 0.56 * math.sin((t ** 0.82) * math.pi)) * (0.90 + 0.25 * t)
            if not is_upper:
                arch *= 0.58
            x0 = x_start + t * (x_end - x_start) + float(rng_l.normal(0, 1.4))
            curl = (t - 0.30) * (24.0 if is_upper else 12.0) + float(rng_l.normal(0, 3.2))
            length = strip_h * (0.90 if is_upper else 0.56) * min(1.0, arch)
            col_r = int(28 + rng_l.integers(0, 14))
            col_g = int(20 + rng_l.integers(0, 11))
            col_b = int(17 + rng_l.integers(0, 9))
            a_base = int(min(255, (242 if is_upper else 175) * min(1.0, arch)))
            xm = x0 + curl * 0.34
            ym = y_bot - 3 - length * 0.50
            xt = x0 + curl
            yt = y_bot - 3 - length
            draw.line([(x0, y_bot - 1), (xm, ym)], fill=(col_r, col_g, col_b, a_base), width=4 if is_upper else 2)
            draw.line([(xm, ym), (xt, yt)], fill=(col_r, col_g, col_b, int(a_base * 0.85)), width=2 if is_upper else 1)
lash_img = lash_img.filter(ImageFilter.GaussianBlur(radius=0.55))
lash_img.save(TEX_DIR / "lashes_rgba.png")

# Eye occlusion soft shadow (warm upper lid ambient depth)
oy = np.linspace(0, 1, 256, dtype=np.float32)[:, None]
ox = np.linspace(0, 1, 256, dtype=np.float32)[None, :]
edge_shadow = np.exp(-((oy - 0.0) / 0.36) ** 2) * 0.54 + np.exp(-((oy - 1.0) / 0.24) ** 2) * 0.20
side_fade = np.maximum(0.0, np.sin(ox * math.pi)) ** 0.45
occ_alpha = np.clip(edge_shadow * side_fade, 0.0, 0.54)
occ_rgba = np.zeros((256, 256, 4), dtype=np.uint8)
occ_rgba[..., 0] = 32
occ_rgba[..., 1] = 22
occ_rgba[..., 2] = 20
occ_rgba[..., 3] = (occ_alpha * 255).astype(np.uint8)
Image.fromarray(occ_rgba).save(TEX_DIR / "eye_occlusion_rgba.png")

# ---------------------------------------------------------------------------
# 6. NATURAL SHADED IVORY TEETH & HEALTHY ROSE GUMS
# ---------------------------------------------------------------------------
TRES = 512
ty, tx = np.mgrid[0:TRES, 0:TRES].astype(np.float32) / (TRES - 1)
# Soft tooth arch shading: brighter center incisors, softer shadowed side molars
center_fade = np.exp(-(((tx - 0.5) / 0.42) ** 2))
# Subtle vertical tooth divisions
tooth_wave = np.abs(np.sin(tx * math.pi * 12.0)) ** 0.28
# Soft vertical gum-line root tinting (warmer near roots, slightly brighter ivory at biting edge)
root_grad = 0.86 + 0.14 * np.sin(ty * math.pi)
ivory_base = np.array([0.82, 0.78, 0.71], dtype=np.float32)
teeth_col = ivory_base * (0.46 + 0.54 * center_fade)[..., None] * (0.86 + 0.14 * tooth_wave)[..., None] * root_grad[..., None]
teeth_col += gaussian_filter(rng.normal(0, 0.008, (TRES, TRES)), sigma=1.2)[..., None]
Image.fromarray((np.clip(teeth_col, 0, 1) * 255).astype(np.uint8)).save(TEX_DIR / "teeth_albedo.png")

gum_base = np.array([0.56, 0.27, 0.28], dtype=np.float32)
gum_var = gaussian_filter(rng.normal(0, 0.018, (TRES, TRES)), sigma=4.5)[..., None]
gum_ao = (0.65 + 0.35 * center_fade)[..., None]
gums_col = np.clip((gum_base + gum_var) * gum_ao, 0.0, 1.0)
Image.fromarray((gums_col * 255).astype(np.uint8)).save(TEX_DIR / "gums_albedo.png")

# ---------------------------------------------------------------------------
# 7. LUMINOUS PLATINUM / CHAMPAGNE-BLONDE HAIR ATLAS (ZERO BLACK FRINGES!)
# ---------------------------------------------------------------------------
hair_path = sorted(ART.glob("tess_canonical_blonde_hair_*.jpg"))[-1]
hair_src = np.array(Image.open(hair_path).convert("RGB").resize((1024, 1024), Image.LANCZOS), dtype=np.float32) / 255.0
h_lum = hair_src.max(axis=-1)

# Clean soft alpha ramp tuned to preserve fine wispy ends AND darker ash-blonde roots
yy_h = np.linspace(0, 1, 1024, dtype=np.float32)[:, None]
# Near roots (top of image, y < 140), keep slightly lower threshold so darker ash-blonde roots stay solid
root_thresh_bias = np.clip((140.0 - yy_h * 1023.0) / 140.0, 0.0, 1.0) * 0.045
h_alpha = np.clip((h_lum - (0.095 - root_thresh_bias)) / 0.24, 0.0, 1.0)
# Smooth fade at very bottom tips and top edge so cards NEVER look hard-cut
tip_fade = np.clip((1.0 - yy_h) / 0.035, 0.0, 1.0)
h_alpha *= tip_fade

# Premultiply-safe color dilation from confident interior blonde strands (prevents dark mipmap fringes!)
core = h_lum > 0.28
_, hair_nn = distance_transform_edt(~core, return_indices=True)
hair_dilated = hair_src[hair_nn[0], hair_nn[1]]
hair_clean = np.where(core[..., None], hair_src, hair_dilated)

# Warm luminous platinum / champagne-blonde calibration matching tess_safe_portrait.jpg
# Keep roots gently darker ash-blonde (top y < 190) while lifting mid-lengths & ends
root_band_w = np.clip((195.0 - yy_h * 1023.0) / 145.0, 0.0, 1.0) ** 1.35
# Gamma lift removes harsh dusty/gray micro-crevices between strands
hair_lifted = np.power(np.clip(hair_clean, 0.001, 1.0), 0.78)
# Prevent muddy dark stripes inside opaque strand cores
strand_floor = np.array([0.46, 0.41, 0.34], dtype=np.float32)
hair_lifted = np.maximum(hair_lifted, strand_floor * (1.0 - 0.28 * root_band_w[..., None]))
root_tint = np.array([0.80, 0.74, 0.66], dtype=np.float32)
platinum_tint = np.array([1.06, 1.01, 0.92], dtype=np.float32)
hair_grade = platinum_tint * (1.0 - root_band_w[..., None]) + root_tint * root_band_w[..., None]
hair_clean = np.clip(hair_lifted * hair_grade, 0.0, 1.0)

Image.fromarray((np.clip(np.concatenate([hair_clean, h_alpha[..., None]], axis=-1), 0, 1) * 255).astype(np.uint8)).save(
    TEX_DIR / "hair_cards_rgba.png"
)

# Very gentle silky hair normal map (no harsh cardboard shadows!)
h_gray = 0.299 * hair_clean[..., 0] + 0.587 * hair_clean[..., 1] + 0.114 * hair_clean[..., 2]
hgy, hgx = np.gradient(gaussian_filter(h_gray, sigma=1.1))
hnx, hny, hnz = -hgx * 1.8, hgy * 0.75, np.ones_like(hgx)
hinv = 1.0 / np.sqrt(hnx * hnx + hny * hny + hnz * hnz)
Image.fromarray((np.clip(np.stack([(hnx * hinv) * 0.5 + 0.5, (hny * hinv) * 0.5 + 0.5, (hnz * hinv) * 0.5 + 0.5], axis=-1), 0, 1) * 255).astype(np.uint8)).save(
    TEX_DIR / "hair_cards_normal.png"
)

# Hair ORM (bright silky AO + natural hair roughness 0.34..0.46)
h_ao = np.clip(0.84 + 0.16 * h_gray, 0.78, 1.0)
h_rough = np.clip(0.46 - 0.12 * h_gray, 0.32, 0.48)
Image.fromarray((np.stack([h_ao, h_rough, np.zeros_like(h_ao)], axis=-1) * 255).astype(np.uint8)).save(
    TEX_DIR / "hair_cards_orm.png"
)

# Subtle airy wispy texture (using Lock 3 with softer translucent alpha for flyaways)
wisp_alpha = np.clip(h_alpha * 0.80, 0.0, 0.88)
Image.fromarray((np.clip(np.concatenate([hair_clean, wisp_alpha[..., None]], axis=-1), 0, 1) * 255).astype(np.uint8)).save(
    TEX_DIR / "hair_wisps_rgba.png"
)

# Seamless ash-blonde HairCap texture (hidden underneath swept crown cards, zero hard forehead rim!)
lock0 = hair_clean[50:680, 84:186].copy()
root_band = lock0[:90]
root_lum = root_band.max(axis=-1)
root_med = np.median(root_band[root_lum > 0.20], axis=0) if np.any(root_lum > 0.20) else np.array([0.46, 0.40, 0.34])
dark_px = lock0.max(axis=-1) < 0.20
lock0[dark_px] = root_med * np.array([0.90, 0.88, 0.84], dtype=np.float32)
# Softly deepen root end at top so center-part scalp looks realistic
cap_h = lock0.shape[0]
cap_root = np.clip((110.0 - np.arange(cap_h)[:, None]) / 110.0, 0.0, 1.0)
lock0 = lock0 * (1.0 - 0.32 * cap_root[..., None]) + np.array([0.36, 0.31, 0.26], dtype=np.float32) * (0.32 * cap_root[..., None])
lock0_tile = np.concatenate([lock0, lock0[:, ::-1]], axis=1)
Image.fromarray((np.clip(lock0_tile, 0, 1) * 255).astype(np.uint8)).resize((512, 512), Image.LANCZOS).save(
    TEX_DIR / "hair_cap_albedo.png"
)

# ---------------------------------------------------------------------------
# 8. CHUNKY CHARCOAL-HEATHER RIBBED KNIT SWEATER (matches tess_safe_portrait.jpg)
# ---------------------------------------------------------------------------
SRES = 512
ky, kx = np.mgrid[0:SRES, 0:SRES].astype(np.float32)
# Crisp chunky vertical knit columns with alternating V-stitch texture
rib_freq = 24.0  # crisp visible knit ribs across tile
phase = (kx / SRES) * rib_freq * math.tau
rib = np.power(0.5 + 0.5 * np.cos(phase), 1.35)
rib_col_idx = (np.floor((kx / SRES) * rib_freq)).astype(np.int32)
v_row = (ky / SRES) * 56.0
chevron = 0.5 + 0.5 * np.cos(v_row * math.tau + np.abs((kx / SRES * rib_freq) % 1.0 - 0.5) * 4.2)
yarn_fuzzy = gaussian_filter(rng.normal(0, 0.085, (SRES, SRES)), sigma=0.7)
col_jitter = (rng.normal(0, 0.025, int(rib_freq) + 2))[rib_col_idx % int(rib_freq)]
weave = np.clip(0.58 * rib + 0.28 * chevron + yarn_fuzzy + col_jitter, 0.0, 1.0)

sw_base = np.array([0.105, 0.110, 0.118], dtype=np.float32)
sw_col = np.clip(sw_base * (0.62 + 0.68 * weave[..., None]), 0.0, 1.0)
Image.fromarray((sw_col * 255).astype(np.uint8)).save(TEX_DIR / "sweater_albedo.png")

sgy, sgx = np.gradient(weave)
snx, sny, snz = -sgx * 4.2, sgy * 3.8, np.ones_like(sgx)
sinv = 1.0 / np.sqrt(snx * snx + sny * sny + snz * snz)
Image.fromarray((np.clip(np.stack([(snx * sinv) * 0.5 + 0.5, (sny * sinv) * 0.5 + 0.5, (snz * sinv) * 0.5 + 0.5], axis=-1), 0, 1) * 255).astype(np.uint8)).save(
    TEX_DIR / "sweater_normal.png"
)

sw_ao = np.clip(0.58 + 0.42 * rib, 0.50, 1.0)
sw_rough = np.clip(0.94 - 0.06 * rib + yarn_fuzzy * 0.15, 0.85, 0.98)
Image.fromarray((np.stack([sw_ao, sw_rough, np.zeros_like(sw_ao)], axis=-1) * 255).astype(np.uint8)).save(
    TEX_DIR / "sweater_orm.png"
)

# ---------------------------------------------------------------------------
# 9. BRIGHT WARM SUNLIT HOME-STUDY BACKDROP (NO muddy 0.82 crush!)
# ---------------------------------------------------------------------------
bg_src = Image.open(REPO / "android/app/src/main/res/drawable/studio_backdrop.jpg").convert("RGB")
bg_arr = np.array(bg_src, dtype=np.float32) / 255.0
# Keep bright airy daylight tone matching tess_safe_portrait.jpg under AgX + studio lighting
bg_warm = np.clip(bg_arr * np.array([1.03, 1.01, 0.98], dtype=np.float32), 0.0, 1.0)
Image.fromarray((bg_warm * 255).astype(np.uint8)).save(TEX_DIR / "studio_backdrop.jpg", quality=92)

print("ALL V3 LIVING AVATAR TEXTURES BUILT ->", TEX_DIR)
