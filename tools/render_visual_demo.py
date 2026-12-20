"""Render a 6-panel studio video-call visual demonstration directly from the exported tess_v2.glb."""
import math
import pathlib
import bpy
from mathutils import Vector, Euler

REPO = pathlib.Path("/home/antigravity/Talkingtess")
GLB_PATH = REPO / "android/app/src/main/assets/models/tess_v2.glb"
BG_PATH = REPO / "android/app/src/main/res/drawable/studio_backdrop.jpg"
OUT_DIR = pathlib.Path(
    "/home/antigravity/.gemini/jetski/brain/v1/default/jetski_remote_agents_3p_devbox/943f3d5f-b66e-40a9-8078-855691bc7a94/scratch/demo_frames"
)
OUT_DIR.mkdir(parents=True, exist_ok=True)

bpy.ops.wm.read_factory_settings(use_empty=True)
scene = bpy.context.scene
col = scene.collection

# Import the exact GLB shipped inside the Android APK!
bpy.ops.import_scene.gltf(filepath=str(GLB_PATH))

arm_obj = next(o for o in scene.objects if o.type == "ARMATURE")
head_obj = next(o for o in scene.objects if o.type == "MESH" and o.data.shape_keys is not None)

# Studio camera matching TessFilamentRenderer portrait framing
cam_data = bpy.data.cameras.new("CallCam")
cam_data.lens = 56.0
cam_obj = bpy.data.objects.new("CallCam", cam_data)
col.objects.link(cam_obj)
scene.camera = cam_obj
cam_obj.location = Vector((0.0, -0.66, -0.02))
cam_obj.rotation_euler = (Vector((0.0, 0.0, -0.02)) - cam_obj.location).to_track_quat("-Z", "Y").to_euler()


def add_area(name, loc, target, energy, size, color):
    ld = bpy.data.lights.new(name, type="AREA")
    ld.energy = energy
    ld.size = size
    ld.color = color
    lo = bpy.data.objects.new(name, ld)
    col.objects.link(lo)
    lo.location = Vector(loc)
    lo.rotation_euler = (Vector(target) - Vector(loc)).to_track_quat("-Z", "Y").to_euler()


# Sunlit home-study 3-point lighting matching TessFilamentRenderer & studio_backdrop.jpg
add_area("WindowKey", (0.52, -0.58, 0.24), (0.0, 0.0, 0.0), 15.5, 0.58, (1.0, 0.96, 0.91))
add_area("CoolFill", (-0.50, -0.52, 0.06), (0.0, 0.0, 0.0), 6.8, 0.65, (0.88, 0.94, 1.0))
add_area("WarmRim", (0.22, 0.52, 0.36), (0.0, 0.0, 0.04), 12.5, 0.42, (1.0, 0.94, 0.85))
add_area("EyeCatch", (0.16, -0.45, 0.14), (0.0, -0.08, 0.035), 1.8, 0.14, (1.0, 0.99, 0.97))

world = bpy.data.worlds.new("StudioWorld")
scene.world = world
world.use_nodes = True
world.node_tree.nodes["Background"].inputs["Color"].default_value = (0.18, 0.16, 0.14, 1.0)
world.node_tree.nodes["Background"].inputs["Strength"].default_value = 0.42

# Transparent film so we composite cleanly over studio_backdrop.jpg just like Android Filament!
scene.render.film_transparent = True
scene.render.engine = "CYCLES"
scene.cycles.device = "CPU"
scene.cycles.samples = 24
scene.cycles.transparent_max_bounces = 24
scene.cycles.use_denoising = False
scene.view_settings.view_transform = "AgX"
scene.render.resolution_x = 480
scene.render.resolution_y = 640
scene.render.image_settings.file_format = "PNG"
scene.render.image_settings.color_mode = "RGBA"


def apply_pose(shapes, head_rot, eye_rot):
    for sk in head_obj.data.shape_keys.key_blocks:
        sk.value = 0.0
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


poses = [
    ("01_warm_contact.png", "Warm Eye Contact",
     {"mouthSmile_L": 0.24, "mouthSmile_R": 0.26, "cheekSquint_L": 0.12, "cheekSquint_R": 0.12, "eyeSquint_L": 0.08, "eyeSquint_R": 0.08},
     (0.0, 0.0, 0.0), (0.0, 0.0)),
    ("02_listening_attentive.png", "Attentive Listening",
     {"mouthSmile_L": 0.30, "mouthSmile_R": 0.32, "browInnerUp_L": 0.22, "browInnerUp_R": 0.22, "browOuterUp_L": 0.16, "browOuterUp_R": 0.16, "eyeSquint_L": 0.12, "eyeSquint_R": 0.12},
     (-0.04, 0.09, -0.05), (0.02, 0.04)),
    ("03_smile_laugh.png", "Natural Smile & Laugh",
     {"mouthSmile_L": 0.86, "mouthSmile_R": 0.88, "cheekSquint_L": 0.64, "cheekSquint_R": 0.64, "eyeSquint_L": 0.44, "eyeSquint_R": 0.44, "jawOpen": 0.26, "mouthUpperUp_L": 0.18, "mouthUpperUp_R": 0.18, "browInnerUp_L": 0.16, "browInnerUp_R": 0.16},
     (-0.05, 0.06, 0.05), (0.0, 0.0)),
    ("04_speech_lipsync.png", "Speech Lip-Sync (OH)",
     {"jawOpen": 0.48, "mouthFunnel": 0.64, "mouthPucker": 0.24, "browInnerUp_L": 0.28, "browInnerUp_R": 0.28, "browOuterUp_L": 0.22, "browOuterUp_R": 0.22, "eyeWide_L": 0.12, "eyeWide_R": 0.12},
     (0.03, -0.05, -0.05), (0.02, 0.03)),
    ("05_curious_asymmetric.png", "Curious & Thoughtful",
     {"browOuterUp_L": 0.42, "browInnerUp_L": 0.26, "browDown_R": 0.10, "mouthSmile_L": 0.16, "mouthSmile_R": 0.28, "mouthDimple_R": 0.20, "eyeWide_L": 0.14},
     (0.03, -0.09, 0.09), (0.05, -0.10)),
    ("06_natural_blink.png", "Natural Blink & Warmth",
     {"eyeBlink_L": 0.96, "eyeBlink_R": 0.94, "mouthSmile_L": 0.34, "mouthSmile_R": 0.36, "cheekSquint_L": 0.20, "cheekSquint_R": 0.20},
     (-0.03, 0.04, 0.04), (0.0, 0.0)),
]

for fname, label, shp, hrot, erot in poses:
    apply_pose(shp, hrot, erot)
    scene.render.filepath = str(OUT_DIR / fname)
    bpy.ops.render.render(write_still=True)
    print(f"Rendered demo panel: {fname} ({label})")
