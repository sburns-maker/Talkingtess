"""Visual verification renderer for TalkingTess v2.3.0 Living Avatar.

Imports the ACTUAL exported android/app/src/main/assets/models/tess_v2.glb into Blender 4.0.2
Cycles (NOT intermediate memory!) and renders:
  - Front neutral (plus side-by-side comparison vs tess_safe_portrait.jpg)
  - Three-quarter Left & Three-quarter Right
  - Warm smile, natural blink, attentive listening, curious thinking
  - Speech mouth shapes: AA, OH, EE, PP (bilabial closed)
Assembles a labeled high-res contact sheet in the artifacts directory.
"""

import math
import pathlib
import bpy
from mathutils import Vector, Euler

REPO = pathlib.Path("/home/antigravity/TalkingTess-hotfix")
GLB_PATH = REPO / "android/app/src/main/assets/models/tess_v2.glb"
PORTRAIT_REF = REPO / "android/app/src/main/res/drawable/tess_safe_portrait.jpg"
ART = pathlib.Path(
    "/home/antigravity/.gemini/jetski/brain/v1/default/jetski_remote_agents_3p_devbox/943f3d5f-b66e-40a9-8078-855691bc7a94"
)
OUT_DIR = ART / "scratch/v23_renders"
OUT_DIR.mkdir(parents=True, exist_ok=True)

bpy.ops.wm.read_factory_settings(use_empty=True)
bpy.ops.import_scene.gltf(filepath=str(GLB_PATH))
scene = bpy.context.scene
col = scene.collection

# Locate armature & head mesh with morph targets
arm_obj = next((o for o in bpy.data.objects if o.type == "ARMATURE"), None)
head_objs = [o for o in bpy.data.objects if o.type == "MESH" and o.data.shape_keys]
print("Imported armature:", arm_obj.name if arm_obj else None)
print("Shape-key meshes:", [o.name for o in head_objs])

# Soft warm sunlit studio lighting matching TessFilamentRenderer v2.3.0
cam_data = bpy.data.cameras.new("VerifyCam")
cam_data.lens = 50.0
cam_obj = bpy.data.objects.new("VerifyCam", cam_data)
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


add_area("WindowKey", (0.62, -0.78, 0.28), (0.0, 0.0, -0.05), 11.5, 0.72, (1.0, 0.96, 0.90))
add_area("RoomFill", (-0.64, -0.76, 0.10), (0.0, 0.0, -0.05), 5.6, 0.85, (0.94, 0.96, 1.0))
add_area("HairRim", (0.30, 0.56, 0.42), (0.0, 0.0, 0.02), 11.0, 0.55, (1.0, 0.95, 0.87))
add_area("EyeCatch", (0.16, -0.58, 0.12), (0.0, -0.08, 0.035), 1.4, 0.16, (1.0, 0.99, 0.97))

world = bpy.data.worlds.new("SunlitRoom")
scene.world = world
world.use_nodes = True
world.node_tree.nodes["Background"].inputs["Color"].default_value = (0.28, 0.25, 0.22, 1.0)
world.node_tree.nodes["Background"].inputs["Strength"].default_value = 0.52

scene.render.engine = "CYCLES"
scene.cycles.device = "CPU"
scene.cycles.samples = 40
scene.cycles.transparent_max_bounces = 24
scene.cycles.use_denoising = False
scene.view_settings.view_transform = "AgX"
scene.render.resolution_x = 420
scene.render.resolution_y = 560


def set_pose(shapes=None, head_rot=(0.0, 0.0, 0.0), eye_pitch=0.0, eye_yaw=0.0):
    for ho in head_objs:
        for sk in ho.data.shape_keys.key_blocks:
            sk.value = 0.0
        if shapes:
            for k, v in shapes.items():
                if k in ho.data.shape_keys.key_blocks:
                    ho.data.shape_keys.key_blocks[k].value = v
    if arm_obj:
        pb = arm_obj.pose.bones
        for bn in ("Chest", "Neck", "Head", "LeftEye", "RightEye"):
            if bn in pb:
                pb[bn].rotation_mode = "XYZ"
                pb[bn].rotation_euler = Euler((0.0, 0.0, 0.0))
        if "Neck" in pb:
            pb["Neck"].rotation_euler = Euler((head_rot[0] * 0.38, head_rot[1] * 0.38, head_rot[2] * 0.38))
        if "Head" in pb:
            pb["Head"].rotation_euler = Euler((head_rot[0] * 0.62, head_rot[1] * 0.62, head_rot[2] * 0.62))
        if "LeftEye" in pb:
            pb["LeftEye"].rotation_euler = Euler((eye_pitch, 0.0, eye_yaw - 0.030))
        if "RightEye" in pb:
            pb["RightEye"].rotation_euler = Euler((eye_pitch, 0.0, eye_yaw + 0.030))
    bpy.context.view_layer.update()


def orbit_cam(yaw_deg, dist=0.94, cam_z=0.028, tgt_z=-0.068):
    rad = math.radians(yaw_deg)
    return (dist * math.sin(rad), -dist * math.cos(rad), cam_z), (0.0, 0.0, tgt_z)


# Note: Exact eye-to-camera pitch calibrated to cam_z=0.028 vs eye_z=0.035 at dist=0.94 -> -0.006 rad
SHOTS = [
    ("01_front_neutral", "Front Neutral", orbit_cam(0),
     {"mouthSmile_L": 0.16, "mouthSmile_R": 0.17, "eyeSquint_L": 0.07, "eyeSquint_R": 0.07},
     (0.0, 0.0, 0.0), -0.006, 0.0),
    ("02_threequarter_left", "3/4 Left (-28°)", orbit_cam(-28),
     {"mouthSmile_L": 0.16, "mouthSmile_R": 0.17, "eyeSquint_L": 0.07, "eyeSquint_R": 0.07},
     (0.0, 0.0, 0.0), -0.006, -0.06),
    ("03_threequarter_right", "3/4 Right (+28°)", orbit_cam(28),
     {"mouthSmile_L": 0.16, "mouthSmile_R": 0.17, "eyeSquint_L": 0.07, "eyeSquint_R": 0.07},
     (0.0, 0.0, 0.0), -0.006, 0.06),
    ("04_warm_smile", "Warm Smile", orbit_cam(0),
     {"mouthSmile_L": 0.54, "mouthSmile_R": 0.56, "cheekSquint_L": 0.34, "cheekSquint_R": 0.34,
      "eyeSquint_L": 0.22, "eyeSquint_R": 0.22, "browOuterUp_L": 0.10, "browOuterUp_R": 0.10, "jawOpen": 0.06},
     (0.015, 0.04, 0.04), -0.008, 0.0),
    ("05_blink", "Natural Blink", orbit_cam(0),
     {"eyeBlink_L": 0.98, "eyeBlink_R": 0.96, "cheekSquint_L": 0.08, "cheekSquint_R": 0.08,
      "mouthSmile_L": 0.18, "mouthSmile_R": 0.19},
     (0.0, 0.0, -0.02), -0.006, 0.0),
    ("06_listening", "Listening (Tilt)", orbit_cam(0),
     {"mouthSmile_L": 0.24, "mouthSmile_R": 0.25, "browInnerUp_L": 0.14, "browInnerUp_R": 0.14,
      "browOuterUp_L": 0.10, "browOuterUp_R": 0.10, "eyeSquint_L": 0.08, "eyeSquint_R": 0.08},
     (-0.02, 0.06, 0.06), -0.004, 0.0),
    ("07_thinking", "Thinking", orbit_cam(0),
     {"mouthPress_L": 0.16, "mouthPress_R": 0.16, "mouthPucker": 0.10,
      "browInnerUp_L": 0.18, "browDown_R": 0.12},
     (0.04, -0.06, -0.07), 0.10, 0.12),
    ("08_viseme_AA", "Mouth: AA (Open)", orbit_cam(0, dist=0.72, cam_z=0.015, tgt_z=-0.025),
     {"jawOpen": 0.48, "mouthLowerDown_L": 0.28, "mouthLowerDown_R": 0.28,
      "mouthUpperUp_L": 0.14, "mouthUpperUp_R": 0.14, "mouthSmile_L": 0.12, "mouthSmile_R": 0.12},
     (0.0, 0.0, 0.0), -0.006, 0.0),
    ("09_viseme_OH", "Mouth: OH (Round)", orbit_cam(0, dist=0.72, cam_z=0.015, tgt_z=-0.025),
     {"jawOpen": 0.36, "mouthFunnel": 0.48, "mouthPucker": 0.22},
     (0.0, 0.0, 0.0), -0.006, 0.0),
    ("10_viseme_EE", "Mouth: EE (Spread)", orbit_cam(0, dist=0.72, cam_z=0.015, tgt_z=-0.025),
     {"jawOpen": 0.22, "mouthStretch_L": 0.38, "mouthStretch_R": 0.38,
      "mouthSmile_L": 0.26, "mouthSmile_R": 0.26, "mouthLowerDown_L": 0.18, "mouthLowerDown_R": 0.18},
     (0.0, 0.0, 0.0), -0.006, 0.0),
    ("11_viseme_PP", "Mouth: PP (Closed)", orbit_cam(0, dist=0.72, cam_z=0.015, tgt_z=-0.025),
     {"mouthClose": 0.52, "mouthPress_L": 0.38, "mouthPress_R": 0.38,
      "mouthRollUpper": 0.16, "mouthRollLower": 0.18},
     (0.0, 0.0, 0.0), -0.006, 0.0),
]

rendered = []
for key, label, (cloc, ctgt), shp, hrot, ep, ey in SHOTS:
    set_pose(shp, hrot, ep, ey)
    aim_cam(cloc, ctgt)
    out_p = OUT_DIR / f"{key}.png"
    scene.render.filepath = str(out_p)
    bpy.ops.render.render(write_still=True)
    rendered.append((label, out_p))
    print("Rendered:", out_p.name)

import json
manifest = [{"label": lbl, "path": str(p)} for lbl, p in rendered]
(OUT_DIR / "manifest.json").write_text(json.dumps(manifest, indent=2))
print("Saved manifest ->", OUT_DIR / "manifest.json")

try:
    from PIL import Image, ImageDraw
except ImportError:
    print("PIL not available in Blender Python; run system python3 stitcher.")
else:
    # Build 4x3 labeled contact sheet with Reference Portrait in slot 0!
    cw, ch = 420, 560
    pad = 14
    cols, rows = 4, 3
    sheet = Image.new("RGB", (cols * cw + (cols + 1) * pad, rows * ch + (rows + 1) * pad + 56), (18, 22, 28))
    draw = ImageDraw.Draw(sheet)
    draw.text((pad, 16), "TalkingTess v2.3.0 — Living Avatar Actual GLB Cycles Verification vs. Canonical Reference Portrait", fill=(235, 240, 245))

    ref_im = Image.open(PORTRAIT_REF).convert("RGB")
    rw, rh = ref_im.size
    target_r = cw / ch
    if rw / rh > target_r:
        nw = int(rh * target_r)
        ref_im = ref_im.crop(((rw - nw) // 2, 0, (rw + nw) // 2, rh))
    else:
        nh = int(rw / target_r)
        ref_im = ref_im.crop((0, (rh - nh) // 2, rw, (rh + nh) // 2))
    ref_im = ref_im.resize((cw, ch), Image.LANCZOS)

    tiles = [("REFERENCE PORTRAIT", ref_im)] + [(lbl, Image.open(p).convert("RGB")) for lbl, p in rendered]
    for idx, (lbl, im) in enumerate(tiles[:cols * rows]):
        r, c = divmod(idx, cols)
        x = pad + c * (cw + pad)
        y = 56 + pad + r * (ch + pad)
        sheet.paste(im, (x, y))
        draw.rectangle([x, y, x + cw, y + 32], fill=(12, 16, 22))
        color = (140, 215, 220) if idx == 0 else (240, 244, 248)
        draw.text((x + 12, y + 9), lbl, fill=color)

    sheet_path = ART / "tess_v23_living_avatar_verification.png"
    sheet.save(sheet_path)
    print("Saved contact sheet ->", sheet_path)
