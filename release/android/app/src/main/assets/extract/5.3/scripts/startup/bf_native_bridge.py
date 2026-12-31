"""
bf_native_bridge.py (V16) - 5-Layer Universal Blender RNA + bmesh Smart Voice & Keymap Engine.
Auto-loaded by Blender 5.3 from 5.3/scripts/startup/ on every launch.

Layers:
  1. Global Phonetic & Verb Normalizer + Custom User JSON Aliases (/sdcard/Download/bf_voice_aliases.json)
  2. Unlimited Multi-Step Sentence Chainer ("Add cube and grab 5 X and add bevel 0.2 segments 4")
  3. Live Blender RNA Modifier & Property Engine (controls ALL 50+ modifiers & their parameters dynamically!)
  4. Workspace Tab Switcher, Properties Tab Navigator, "Go Back" History Stack, Scene Object & Collection Resolver
  5. Relative Modeling ("thinner / taller / more"), Bounding-Box Alignment ("put on floor / snap under /
     front left corner / mirror 4 corners"), Plain-English Shape Intents ("make it round / flat / hollow /
     smooth / connect"), Camera-Space bmesh Smart Selections ("bottom part / below cut / diagonal /
     holes / last N faces / shortest path"), & Quick Materials ("color red / gold / glass / wood")!
"""

import collections
import difflib
import json
import math
import os
import re
import struct
import time
import bpy
import bmesh
from mathutils import Vector, Euler

_POLL_INTERVAL = 0.04
_REGISTERED = False
_OP_INDEX = None
_LAST_EDITOR_HINT = ""
_CUSTOM_ALIASES_CACHE = None
_CUSTOM_ALIASES_MTIME = 0.0

_MAX_STEPS_PER_TICK = 18
_MAX_TICK_BUDGET_SEC = 0.028
_PENDING_QUEUE = collections.deque()
_BATCH_STATE = {
    "active": False,
    "batch_id": "",
    "total": 0,
    "done": 0,
    "errors": 0,
    "t0": 0.0,
}
_HIGHLIGHT_STATE = {
    "obj_name": None,
    "orig_color": None,
    "orig_mats": None,
    "orig_active_idx": 0,
    "orig_show_wire": False,
    "orig_color_type": None,
}
_RECIPES_CACHE = {}

# State memory for fluent interactive voice modeling
_STATE = {
    "active_mod_name": "",
    "active_target_kind": "",  # "modifier" | "material" | "light" | "camera"
    "last_object_name": "",
    "prev_object_name": "",
    "last_relative_cmd": "",
    "last_cut_z": None,
    "nav_history": [],  # list of ("workspace", name) | ("prop_tab", ctx) | ("mode", mode)
}

_TOOL_FOR_OP = {
    "G": "builtin.move",
    "R": "builtin.rotate",
    "S": "builtin.scale",
    "W": "builtin.select_box",
    "C": "builtin.select_circle",
    "E": "builtin.extrude_region",
    "I": "builtin.inset_faces",
    "K": "builtin.knife",
}

_KEY_TO_BLENDER_TYPE = {
    "0": "ZERO", "1": "ONE", "2": "TWO", "3": "THREE", "4": "FOUR",
    "5": "FIVE", "6": "SIX", "7": "SEVEN", "8": "EIGHT", "9": "NINE",
    "TAB": "TAB", "SPACE": "SPACE", "ENTER": "RET", "RETURN": "RET",
    "ESC": "ESC", "ESCAPE": "ESC", "DEL": "DEL", "DELETE": "DEL",
    "BACKSPACE": "BACK_SPACE", "BKSP": "BACK_SPACE",
    "HOME": "HOME", "END": "END", "PGUP": "PAGE_UP", "PGDN": "PAGE_DOWN",
    "UP": "UP_ARROW", "DOWN": "DOWN_ARROW", "LEFT": "LEFT_ARROW", "RIGHT": "RIGHT_ARROW",
    ".": "PERIOD", ",": "COMMA", "/": "SLASH", "\\": "BACK_SLASH",
    "-": "MINUS", "+": "PLUS", "=": "EQUAL", ";": "SEMI_COLON", "'": "QUOTE",
    "[": "LEFT_BRACKET", "]": "RIGHT_BRACKET", "`": "ACCENT_GRAVE", "~": "ACCENT_GRAVE",
    "NUM0": "NUMPAD_0", "NUM1": "NUMPAD_1", "NUM2": "NUMPAD_2", "NUM3": "NUMPAD_3",
    "NUM4": "NUMPAD_4", "NUM5": "NUMPAD_5", "NUM6": "NUMPAD_6", "NUM7": "NUMPAD_7",
    "NUM8": "NUMPAD_8", "NUM9": "NUMPAD_9", "NUM.": "NUMPAD_PERIOD",
    "NUM/": "NUMPAD_SLASH", "NUM+": "NUMPAD_PLUS", "NUM-": "NUMPAD_MINUS",
    "NUM*": "NUMPAD_ASTERIX", "NUMENTER": "NUMPAD_ENTER",
}
for _ch in "ABCDEFGHIJKLMNOPQRSTUVWXYZ":
    _KEY_TO_BLENDER_TYPE[_ch] = _ch
for _fn in range(1, 13):
    _KEY_TO_BLENDER_TYPE[f"F{_fn}"] = f"F{_fn}"

_MODE_KEYMAPS = {
    "OBJECT": ["Object Mode", "Object Non-modal"],
    "EDIT_MESH": ["Mesh", "Object Non-modal"],
    "SCULPT": ["Sculpt", "Object Non-modal"],
    "EDIT_CURVE": ["Curve", "Object Non-modal"],
    "EDIT_SURFACE": ["Curve", "Object Non-modal"],
    "EDIT_ARMATURE": ["Armature", "Object Non-modal"],
    "POSE": ["Pose", "Object Non-modal"],
    "PAINT_WEIGHT": ["Weight Paint", "Object Non-modal"],
    "PAINT_VERTEX": ["Vertex Paint", "Object Non-modal"],
    "PAINT_TEXTURE": ["Image Paint", "Object Non-modal"],
    "EDIT_GPENCIL": ["Grease Pencil", "Grease Pencil Edit Mode"],
    "PAINT_GPENCIL": ["Grease Pencil", "Grease Pencil Draw Mode"],
    "SCULPT_GPENCIL": ["Grease Pencil", "Grease Pencil Sculpt Mode"],
    "EDIT_GREASE_PENCIL": ["Grease Pencil", "Grease Pencil Edit Mode"],
    "PAINT_GREASE_PENCIL": ["Grease Pencil", "Grease Pencil Draw Mode"],
}

_AREA_KEYMAPS = {
    "VIEW_3D": ["3D View", "3D View Generic", "Frames"],
    "IMAGE_EDITOR": ["UV Editor", "Image", "Image Generic"],
    "NODE_EDITOR": ["Node Editor", "Node Generic"],
    "OUTLINER": ["Outliner"],
    "FILE_BROWSER": ["File Browser", "File Browser Main", "File Browser Buttons"],
    "DOPESHEET_EDITOR": ["Dopesheet", "Dopesheet Generic", "Frames"],
    "GRAPH_EDITOR": ["Graph Editor", "Graph Editor Generic", "Frames"],
    "NLA_EDITOR": ["NLA Editor", "NLA Generic", "Frames"],
    "SEQUENCE_EDITOR": ["Sequencer", "SequencerCommon", "Frames"],
    "PROPERTIES": ["Property Editor"],
    "TEXT_EDITOR": ["Text", "Text Generic"],
}

_SKIP_OP_MODULES = frozenset({"ui", "buttons", "preferences", "script", "wm_debug"})

# Preferred Blender editor area per bpy.ops module so EVERY tab works natively!
_MODULE_PREFERRED_AREAS = {
    "uv": ("IMAGE_EDITOR", "VIEW_3D"),
    "image": ("IMAGE_EDITOR", "VIEW_3D"),
    "paint": ("VIEW_3D", "IMAGE_EDITOR"),
    "node": ("NODE_EDITOR", "VIEW_3D"),
    "graph": ("GRAPH_EDITOR", "DOPESHEET_EDITOR", "VIEW_3D"),
    "action": ("DOPESHEET_EDITOR", "GRAPH_EDITOR", "VIEW_3D"),
    "nla": ("NLA_EDITOR", "DOPESHEET_EDITOR", "VIEW_3D"),
    "sequencer": ("SEQUENCE_EDITOR", "VIEW_3D"),
    "clip": ("CLIP_EDITOR", "VIEW_3D"),
    "mask": ("CLIP_EDITOR", "IMAGE_EDITOR"),
    "outliner": ("OUTLINER", "VIEW_3D"),
    "file": ("FILE_BROWSER", "VIEW_3D"),
    "text": ("TEXT_EDITOR", "VIEW_3D"),
    "console": ("CONSOLE", "VIEW_3D"),
    "info": ("INFO", "VIEW_3D"),
    "spreadsheet": ("SPREADSHEET", "VIEW_3D"),
    "asset": ("FILE_BROWSER", "VIEW_3D"),
    "mesh": ("VIEW_3D",),
    "object": ("VIEW_3D",),
    "armature": ("VIEW_3D",),
    "pose": ("VIEW_3D",),
    "sculpt": ("VIEW_3D",),
    "sculpt_curves": ("VIEW_3D",),
    "curve": ("VIEW_3D",),
    "curves": ("VIEW_3D",),
    "surface": ("VIEW_3D",),
    "mball": ("VIEW_3D",),
    "font": ("VIEW_3D",),
    "lattice": ("VIEW_3D",),
    "grease_pencil": ("VIEW_3D",),
    "gpencil": ("VIEW_3D",),
    "view3d": ("VIEW_3D",),
    "transform": ("VIEW_3D", "IMAGE_EDITOR", "NODE_EDITOR", "GRAPH_EDITOR", "DOPESHEET_EDITOR"),
    "anim": ("VIEW_3D", "DOPESHEET_EDITOR", "GRAPH_EDITOR"),
    "marker": ("DOPESHEET_EDITOR", "GRAPH_EDITOR", "SEQUENCE_EDITOR", "VIEW_3D"),
    "render": ("VIEW_3D", "IMAGE_EDITOR", "PROPERTIES"),
    "scene": ("VIEW_3D", "PROPERTIES"),
    "world": ("VIEW_3D", "NODE_EDITOR", "PROPERTIES"),
    "material": ("VIEW_3D", "NODE_EDITOR", "PROPERTIES"),
    "constraint": ("VIEW_3D", "PROPERTIES"),
    "rigidbody": ("VIEW_3D", "PROPERTIES"),
    "particle": ("VIEW_3D", "PROPERTIES"),
    "fluid": ("VIEW_3D", "PROPERTIES"),
    "cloth": ("VIEW_3D", "PROPERTIES"),
    "dpaint": ("VIEW_3D", "PROPERTIES"),
    "ptcache": ("VIEW_3D", "PROPERTIES"),
    "camera": ("VIEW_3D", "PROPERTIES"),
    "light": ("VIEW_3D", "PROPERTIES"),
    "collection": ("VIEW_3D", "OUTLINER"),
}

# Modal interactive operators that produce 0 change under INVOKE_DEFAULT without mouse drag:
# Run EXEC_DEFAULT with real non-zero defaults (or user-specified RNA params)!
_MODAL_EXEC_DEFAULTS = {
    "mesh.bevel": {"offset": 0.1, "segments": 2, "affect": "EDGES"},
    "mesh.inset": {"thickness": 0.1, "depth": 0.0},
    "mesh.subdivide": {"number_cuts": 2},
    "mesh.solidify": {"thickness": 0.1},
    "mesh.extrude_region_move": {"TRANSFORM_OT_translate": {"value": (0.0, 0.0, 0.5)}},
    "mesh.vertices_smooth": {"factor": 0.5, "repeat": 2},
    "mesh.remove_doubles": {"threshold": 0.001},
    "mesh.poke": {},
    "mesh.fill": {},
    "mesh.fill_grid": {},
    "mesh.bridge_edge_loops": {},
    "mesh.quads_convert_to_tris": {},
    "mesh.tris_convert_to_quads": {},
    "mesh.normals_make_consistent": {"inside": False},
    "mesh.flip_normals": {},
    "mesh.mark_seam": {"clear": False},
    "mesh.mark_sharp": {"clear": False},
    "uv.unwrap": {"method": "ANGLE_BASED", "margin": 0.02},
    "uv.smart_project": {"angle_limit": 1.1519, "island_margin": 0.02},
    "uv.cube_project": {},
    "uv.cylinder_project": {},
    "uv.sphere_project": {},
    "uv.pack_islands": {"margin": 0.02},
    "uv.average_islands_scale": {},
    "uv.reset": {},
    "armature.extrude_move": {"TRANSFORM_OT_translate": {"value": (0.0, 0.0, 1.0)}},
    "armature.subdivide": {"number_cuts": 2},
    "armature.symmetrize": {},
}

_MODIFIER_MAP = {
    "bevel": "BEVEL",
    "subdivision": "SUBSURF",
    "subsurf": "SUBSURF",
    "subdiv": "SUBSURF",
    "mirror": "MIRROR",
    "solidify": "SOLIDIFY",
    "thickness": "SOLIDIFY",
    "array": "ARRAY",
    "boolean": "BOOLEAN",
    "smooth": "SMOOTH",
    "decimate": "DECIMATE",
    "wireframe": "WIREFRAME",
    "skin": "SKIN",
    "screw": "SCREW",
    "triangulate": "TRIANGULATE",
    "displace": "DISPLACE",
    "remesh": "REMESH",
    "weld": "WELD",
    "weighted normal": "WEIGHTED_NORMAL",
    "simple deform": "SIMPLE_DEFORM",
    "bend": "SIMPLE_DEFORM",
    "twist": "SIMPLE_DEFORM",
    "lattice": "LATTICE",
    "shrinkwrap": "SHRINKWRAP",
    "curve": "CURVE",
}

_RNA_PROP_ALIASES = {
    "shape": "profile",
    "curve": "profile",
    "amount": "width",
    "size": "width",
    "bevel": "width",
    "segment": "segments",
    "segments": "segments",
    "level": "levels",
    "levels": "levels",
    "render levels": "render_levels",
    "thick": "thickness",
    "thickness": "thickness",
    "count": "count",
    "copies": "count",
    "repeat": "count",
    "factor": "factor",
    "ratio": "ratio",
    "iterations": "iterations",
    "angle": "angle_limit",
    "clamp": "use_clamp_overlap",
    "clipping": "use_clip",
    "merge": "use_mirror_merge",
    "strength": "strength",
    "energy": "energy",
    "power": "energy",
    "focal": "lens",
    "focal length": "lens",
    "lens": "lens",
    "samples": "taa_render_samples",
    "roughness": "roughness",
    "metallic": "metallic",
}

_PROP_TABS = {
    "modifiers": "MODIFIER",
    "modifier": "MODIFIER",
    "materials": "MATERIAL",
    "material": "MATERIAL",
    "world": "WORLD",
    "render": "RENDER",
    "output": "OUTPUT",
    "scene": "SCENE",
    "object": "OBJECT",
    "physics": "PHYSICS",
    "constraints": "CONSTRAINT",
    "constraint": "CONSTRAINT",
    "data": "DATA",
    "object data": "DATA",
    "particles": "PARTICLES",
    "texture": "TEXTURE",
    "textures": "TEXTURE",
    "tool": "TOOL",
}

_WORKSPACE_ALIASES = {
    "layout": "Layout",
    "modeling": "Modeling",
    "modelling": "Modeling",
    "sculpting": "Sculpting",
    "sculpt": "Sculpting",
    "uv": "UV Editing",
    "uv editing": "UV Editing",
    "texture paint": "Texture Paint",
    "shading": "Shading",
    "animation": "Animation",
    "rendering": "Rendering",
    "compositing": "Compositing",
    "geometry nodes": "Geometry Nodes",
    "scripting": "Scripting",
}

_COLOR_PRESETS = {
    "red": ((0.82, 0.08, 0.08, 1.0), 0.0, 0.45, 0.0),
    "blue": ((0.08, 0.28, 0.85, 1.0), 0.0, 0.45, 0.0),
    "green": ((0.09, 0.62, 0.18, 1.0), 0.0, 0.48, 0.0),
    "yellow": ((0.92, 0.78, 0.08, 1.0), 0.0, 0.42, 0.0),
    "orange": ((0.92, 0.36, 0.05, 1.0), 0.0, 0.45, 0.0),
    "purple": ((0.48, 0.12, 0.78, 1.0), 0.0, 0.45, 0.0),
    "pink": ((0.92, 0.32, 0.62, 1.0), 0.0, 0.42, 0.0),
    "white": ((0.92, 0.92, 0.92, 1.0), 0.0, 0.45, 0.0),
    "black": ((0.04, 0.04, 0.05, 1.0), 0.0, 0.40, 0.0),
    "grey": ((0.35, 0.36, 0.38, 1.0), 0.0, 0.52, 0.0),
    "gray": ((0.35, 0.36, 0.38, 1.0), 0.0, 0.52, 0.0),
    "brown": ((0.32, 0.16, 0.06, 1.0), 0.0, 0.68, 0.0),
    "wood": ((0.36, 0.19, 0.08, 1.0), 0.0, 0.65, 0.0),
    "stone": ((0.42, 0.41, 0.39, 1.0), 0.0, 0.82, 0.0),
    "gold": ((0.95, 0.74, 0.22, 1.0), 1.0, 0.20, 0.0),
    "silver": ((0.82, 0.84, 0.86, 1.0), 1.0, 0.18, 0.0),
    "metal": ((0.65, 0.68, 0.72, 1.0), 1.0, 0.25, 0.0),
    "copper": ((0.85, 0.42, 0.24, 1.0), 1.0, 0.24, 0.0),
    "glass": ((0.95, 0.98, 1.0, 1.0), 0.0, 0.05, 1.0),
}

_VOICE_ALIASES = {
    "add cube": ("mesh.primitive_cube_add", {}),
    "add box": ("mesh.primitive_cube_add", {}),
    "add sphere": ("mesh.primitive_uv_sphere_add", {}),
    "add uv sphere": ("mesh.primitive_uv_sphere_add", {}),
    "add icosphere": ("mesh.primitive_ico_sphere_add", {}),
    "add ico sphere": ("mesh.primitive_ico_sphere_add", {}),
    "add cylinder": ("mesh.primitive_cylinder_add", {}),
    "add pipe": ("mesh.primitive_cylinder_add", {}),
    "add rod": ("mesh.primitive_cylinder_add", {}),
    "add plane": ("mesh.primitive_plane_add", {}),
    "add cone": ("mesh.primitive_cone_add", {}),
    "add torus": ("mesh.primitive_torus_add", {}),
    "add circle": ("mesh.primitive_circle_add", {}),
    "add monkey": ("mesh.primitive_monkey_add", {}),
    "add suzanne": ("mesh.primitive_monkey_add", {}),
    "add grid": ("mesh.primitive_grid_add", {}),
    "add light": ("object.light_add", {"type": "POINT"}),
    "add sun": ("object.light_add", {"type": "SUN"}),
    "add area light": ("object.light_add", {"type": "AREA"}),
    "add camera": ("object.camera_add", {}),
    "add empty": ("object.empty_add", {}),
    "add text": ("object.text_add", {}),
    "add menu": ("wm.call_menu", {"name": "VIEW3D_MT_add"}),
    "undo": ("ed.undo", {}),
    "redo": ("ed.redo", {}),
    "save": ("wm.save_mainfile", {}),
    "delete": ("object.delete", {"use_global": False}),
    "duplicate": ("object.duplicate", {"linked": False}),
    "shade smooth": ("object.shade_smooth", {}),
    "smooth shading": ("object.shade_smooth", {}),
    "shade flat": ("object.shade_flat", {}),
    "flat shading": ("object.shade_flat", {}),
    "subdivide": ("mesh.subdivide", {}),
    "spin": ("mesh.spin", {}),
    "extrude": ("mesh.extrude_region_move", {}),
    "inset": ("mesh.inset", {}),
    "bevel": ("mesh.bevel", {}),
    "fill": ("mesh.edge_face_add", {}),
    "fill face": ("mesh.edge_face_add", {}),
    "grid fill": ("mesh.fill_grid", {}),
    "poke": ("mesh.poke", {}),
    "triangulate": ("mesh.quads_convert_to_tris", {}),
    "quads": ("mesh.tris_convert_to_quads", {}),
    "merge by distance": ("mesh.remove_doubles", {}),
    "bridge edge loops": ("mesh.bridge_edge_loops", {}),
    "bridge": ("mesh.bridge_edge_loops", {}),
    "recalculate normals": ("mesh.normals_make_consistent", {"inside": False}),
    "flip normals": ("mesh.flip_normals", {}),
    "select linked": ("mesh.select_linked", {}),
    "select path": ("mesh.shortest_path_select", {}),
    "shortest path": ("mesh.shortest_path_select", {}),
    "unwrap": ("uv.unwrap", {}),
    "smart uv project": ("uv.smart_project", {}),
    "join": ("object.join", {}),
    "origin to geometry": ("object.origin_set", {"type": "ORIGIN_GEOMETRY"}),
    "origin to cursor": ("object.origin_set", {"type": "ORIGIN_CURSOR"}),
    "apply scale": ("object.transform_apply", {"location": False, "rotation": False, "scale": True}),
    "apply rotation": ("object.transform_apply", {"location": False, "rotation": True, "scale": False}),
    "apply all": ("object.transform_apply", {"location": True, "rotation": True, "scale": True}),
    "reset scale": ("object.scale_clear", {}),
    "clear scale": ("object.scale_clear", {}),
    "reset rotation": ("object.rotation_clear", {}),
    "clear rotation": ("object.rotation_clear", {}),
    "reset location": ("object.location_clear", {}),
    "clear location": ("object.location_clear", {}),
    "top view": ("view3d.view_axis", {"type": "TOP"}),
    "bottom view": ("view3d.view_axis", {"type": "BOTTOM"}),
    "front view": ("view3d.view_axis", {"type": "FRONT"}),
    "back view": ("view3d.view_axis", {"type": "BACK"}),
    "right view": ("view3d.view_axis", {"type": "RIGHT"}),
    "side view": ("view3d.view_axis", {"type": "RIGHT"}),
    "left view": ("view3d.view_axis", {"type": "LEFT"}),
    "camera view": ("view3d.view_camera", {}),
    "focus": ("view3d.view_selected", {}),
    "frame selected": ("view3d.view_selected", {}),
    "aim": ("view3d.view_selected", {}),
    "frame all": ("view3d.view_all", {}),
    "view all": ("view3d.view_all", {}),
    "home": ("view3d.view_all", {}),
    "isolate": ("view3d.localview", {}),
    "local view": ("view3d.localview", {}),
    "ortho": ("view3d.view_persportho", {}),
    "perspective": ("view3d.view_persportho", {}),
    "zoom in": ("view3d.zoom", {"delta": 4}),
    "zoom out": ("view3d.zoom", {"delta": -4}),
    "play": ("screen.animation_play", {}),
    "pause": ("screen.animation_play", {}),
    "search": ("wm.search_menu", {}),
    "rename": ("wm.call_panel", {"name": "TOPBAR_PT_name", "keep_open": False}),
    "render image": ("render.render", {"use_viewport": True}),
    "preferences": ("screen.userpref_show", {}),
    "open preferences": ("screen.userpref_show", {}),
    "settings": ("screen.userpref_show", {}),
    "file menu": ("wm.call_menu", {"name": "TOPBAR_MT_file"}),
    "edit menu": ("wm.call_menu", {"name": "TOPBAR_MT_edit"}),
    "render menu": ("wm.call_menu", {"name": "TOPBAR_MT_render"}),
}


def _tmp_file(name):
    tmp = os.environ.get("TMPDIR") or "/tmp"
    return os.path.join(tmp, name)


def _write_status(msg):
    try:
        with open(_tmp_file("bf_cmd_status.txt"), "w", encoding="utf-8") as f:
            f.write(str(msg or ""))
    except Exception:
        pass


def _load_custom_aliases():
    global _CUSTOM_ALIASES_CACHE, _CUSTOM_ALIASES_MTIME
    path = "/sdcard/Download/bf_voice_aliases.json"
    if not os.path.isfile(path):
        return {}
    try:
        mt = os.path.getmtime(path)
        if _CUSTOM_ALIASES_CACHE is None or mt != _CUSTOM_ALIASES_MTIME:
            with open(path, "r", encoding="utf-8") as f:
                data = json.load(f)
            if isinstance(data, dict):
                _CUSTOM_ALIASES_CACHE = {str(k).strip().lower(): str(v).strip() for k, v in data.items()}
                _CUSTOM_ALIASES_MTIME = mt
    except Exception:
        return {}
    return _CUSTOM_ALIASES_CACHE or {}


def _get_all_area_overrides():
    wm = getattr(bpy.context, "window_manager", None)
    if not wm:
        return []
    out = []
    for win in wm.windows:
        scr = win.screen
        if not scr:
            continue
        for area in scr.areas:
            region = next((r for r in area.regions if r.type == "WINDOW"), None)
            if region is None:
                continue
            out.append({"window": win, "screen": scr, "area": area, "region": region})
    return out


def _get_overrides_for_module(mod_name):
    all_ovs = _get_all_area_overrides()
    if not all_ovs:
        return []
    prefs = _MODULE_PREFERRED_AREAS.get(mod_name, ("VIEW_3D",))
    ordered = []
    used = set()
    for ptype in prefs:
        for idx, ov in enumerate(all_ovs):
            if idx not in used and ov["area"].type == ptype:
                ordered.append(ov)
                used.add(idx)
    for idx, ov in enumerate(all_ovs):
        if idx not in used:
            ordered.append(ov)
    return ordered


def _get_target_override():
    all_ovs = _get_all_area_overrides()
    if not all_ovs:
        return None
    for ov in all_ovs:
        if ov["area"].type == "VIEW_3D":
            return ov
    return all_ovs[0]


def _track_active_object(ctx):
    obj = getattr(ctx, "active_object", None)
    if obj is not None:
        cur = obj.name
        if cur != _STATE["last_object_name"]:
            if _STATE["last_object_name"]:
                _STATE["prev_object_name"] = _STATE["last_object_name"]
            _STATE["last_object_name"] = cur


def _push_nav(kind, value):
    hist = _STATE["nav_history"]
    entry = (kind, value)
    if not hist or hist[-1] != entry:
        hist.append(entry)
        if len(hist) > 12:
            hist.pop(0)


def _ensure_edit_mode(ctx):
    if ctx.mode == "EDIT_MESH":
        return True
    obj = ctx.active_object
    if obj and obj.type == "MESH":
        try:
            _push_nav("mode", "OBJECT")
            bpy.ops.object.mode_set(mode="EDIT")
            return True
        except Exception:
            pass
    return False


def _set_tool(tool_id):
    if not tool_id:
        return False
    try:
        bpy.ops.wm.tool_set_by_id(name=tool_id)
        return True
    except Exception:
        return False


def _push_undo(msg):
    if _BATCH_STATE["active"]:
        return
    try:
        bpy.ops.ed.undo_push(message=msg)
    except Exception:
        pass


def _ensure_selection(ctx):
    if ctx.mode == "OBJECT":
        if not ctx.selected_objects and ctx.active_object is not None:
            try:
                ctx.active_object.select_set(True)
            except Exception:
                pass


def _world_bbox(obj):
    pts = [obj.matrix_world @ Vector(corner) for corner in obj.bound_box]
    xs = [p.x for p in pts]
    ys = [p.y for p in pts]
    zs = [p.z for p in pts]
    return Vector((min(xs), min(ys), min(zs))), Vector((max(xs), max(ys), max(zs)))


def _resolve_op(idname):
    if not idname or "." not in idname:
        return None
    mod_name, op_name = idname.split(".", 1)
    mod = getattr(bpy.ops, mod_name, None)
    if mod is None:
        return None
    return getattr(mod, op_name, None)


def _extract_kmi_props(kmi):
    props = {}
    kmi_props = getattr(kmi, "properties", None)
    if kmi_props is None:
        return props
    try:
        for prop in kmi_props.bl_rna.properties:
            pid = prop.identifier
            if pid == "rna_type" or prop.is_readonly:
                continue
            if kmi_props.is_property_set(pid):
                val = getattr(kmi_props, pid)
                if isinstance(val, (bool, int, float, str)):
                    props[pid] = val
                elif hasattr(val, "__len__") and not isinstance(val, (str, bytes)):
                    try:
                        props[pid] = tuple(val)
                    except Exception:
                        pass
    except Exception:
        pass
    return props


def _ensure_edit_has_selection(ctx):
    """If in EDIT_MESH with 0 elements selected, select all so bevel/subdivide/inset/unwrap visibly work!"""
    if ctx.mode != "EDIT_MESH":
        return
    obj = getattr(ctx, "active_object", None)
    if obj is None or obj.type != "MESH":
        return
    try:
        bm = bmesh.from_edit_mesh(obj.data)
        has_sel = any(v.select for v in bm.verts) or any(e.select for e in bm.edges) or any(f.select for f in bm.faces)
        if not has_sel and len(bm.verts) > 0:
            for v in bm.verts:
                v.select = True
            for e in bm.edges:
                e.select = True
            for f in bm.faces:
                f.select = True
            bm.select_flush(True)
            bmesh.update_edit_mesh(obj.data)
    except Exception:
        pass


def _filter_valid_op_kwargs(op, raw_kwargs):
    """Keep ONLY parameters genuinely declared in this operator's live Blender RNA."""
    if not raw_kwargs:
        return {}
    try:
        rna = op.get_rna_type()
        valid_ids = {p.identifier for p in rna.properties}
        return {k: v for k, v in raw_kwargs.items() if k in valid_ids}
    except Exception:
        return dict(raw_kwargs)


def _extract_dynamic_op_kwargs(op, q_clean):
    """Dynamically bind numbers/booleans from natural speech to any real Blender operator's RNA properties."""
    kwargs = {}
    try:
        rna = op.get_rna_type()
        props = getattr(rna, "properties", ())
    except Exception:
        return kwargs

    # Explicit named number pairs ("segments 4", "offset 0.15", "cuts 3", "thickness 0.08", "factor 0.5")
    for m in re.finditer(r"\b([a-z][a-z_]{1,18})\s+(-?\d+(?:\.\d+)?)", q_clean):
        key_w = m.group(1)
        val_f = float(m.group(2))
        alias_map = {
            "cuts": "number_cuts", "cut": "number_cuts",
            "amount": "offset", "width": "offset", "size": "size",
            "depth": "depth", "thick": "thickness", "margin": "margin",
            "angle": "angle", "steps": "steps", "count": "count",
            "repeat": "repeat", "iterations": "repeat", "radius": "radius",
        }
        mapped = alias_map.get(key_w, key_w)
        for p in props:
            if p.identifier == "rna_type" or p.is_readonly:
                continue
            if p.identifier == mapped or p.identifier == key_w:
                if p.type == "INT":
                    kwargs[p.identifier] = int(round(val_f))
                elif p.type == "FLOAT":
                    kwargs[p.identifier] = val_f
                break

    # Single trailing bare number (e.g. "subdivide 3", "bevel 0.15", "inset 0.08")
    if not kwargs:
        m_num = re.search(r"\s+(-?\d+(?:\.\d+)?)$", q_clean)
        if m_num:
            val_f = float(m_num.group(1))
            pref_order = ("number_cuts", "offset", "thickness", "factor", "distance", "threshold", "size", "radius", "steps", "repeat", "count")
            prop_map = {p.identifier: p for p in props if p.identifier != "rna_type" and not p.is_readonly}
            for cand in pref_order:
                if cand in prop_map:
                    p = prop_map[cand]
                    if p.type == "INT":
                        kwargs[cand] = max(1, int(round(abs(val_f))))
                        break
                    elif p.type == "FLOAT":
                        kwargs[cand] = val_f
                        break
    return kwargs


def _invoke_operator(idname, props=None, prefer_exec=False):
    op = _resolve_op(idname)
    if op is None:
        return False, ""
    mod_name = idname.split(".", 1)[0]

    # Merge sensible EXEC_DEFAULT parameters for modal geometry operators that would otherwise do 0.0!
    merged = {}
    if idname in _MODAL_EXEC_DEFAULTS:
        merged.update(_MODAL_EXEC_DEFAULTS[idname])
        prefer_exec = True
    if props:
        merged.update(props)
    kwargs = _filter_valid_op_kwargs(op, merged)

    label = idname.split(".", 1)[-1].replace("_", " ").title()
    try:
        rna = op.get_rna_type()
        if rna and getattr(rna, "name", ""):
            label = rna.name
    except Exception:
        pass

    exec_modes = ("EXEC_DEFAULT", "INVOKE_DEFAULT") if prefer_exec else ("INVOKE_DEFAULT", "EXEC_DEFAULT")

    def _try_now():
        try:
            if not op.poll():
                return False
        except Exception:
            pass
        for em in exec_modes:
            try:
                res = op(em, **kwargs)
                if res != {"CANCELLED"}:
                    return True
            except Exception:
                pass
        return False

    # 1. Try current context first
    if _try_now():
        return True, label

    # 2. Try native area overrides for this module (IMAGE_EDITOR for UV, NODE_EDITOR for Shading, GRAPH/DOPESHEET for Anim, etc.)
    for ov in _get_overrides_for_module(mod_name):
        try:
            with bpy.context.temp_override(**ov):
                if _try_now():
                    try:
                        ov["area"].tag_redraw()
                    except Exception:
                        pass
                    return True, label
        except Exception:
            pass

    return False, ""


def _build_operator_index():
    """Dynamically introspects EVERY real registered operator across ALL bpy.ops modules in Blender 5.3!"""
    global _OP_INDEX
    if _OP_INDEX is not None:
        return _OP_INDEX
    entries = []
    seen = set()
    try:
        all_modules = sorted(dir(bpy.ops))
    except Exception:
        all_modules = list(_MODULE_PREFERRED_AREAS.keys())

    for mod_name in all_modules:
        if mod_name.startswith("_") or mod_name in _SKIP_OP_MODULES:
            continue
        mod = getattr(bpy.ops, mod_name, None)
        if mod is None:
            continue
        try:
            op_names = dir(mod)
        except Exception:
            continue
        for op_name in op_names:
            if op_name.startswith("_"):
                continue
            idname = f"{mod_name}.{op_name}"
            if idname in seen:
                continue
            seen.add(idname)
            label = op_name.replace("_", " ").strip()
            desc = ""
            try:
                op = getattr(mod, op_name)
                rna = op.get_rna_type()
                if rna is not None:
                    r_name = (getattr(rna, "name", "") or "").strip()
                    if r_name:
                        label = r_name
                    desc = (getattr(rna, "description", "") or "").strip().lower()
            except Exception:
                pass
            norm_label = re.sub(r"[^a-z0-9]+", " ", label.lower()).strip()
            norm_op = re.sub(r"[^a-z0-9]+", " ", op_name.lower()).strip()
            mod_norm = mod_name.replace("_", " ")
            combo = f"{mod_norm} {norm_label}".strip()
            if norm_label:
                entries.append((norm_label, norm_op, combo, desc[:120], idname, label, mod_name))
    _OP_INDEX = entries
    print(f"[BFBridge V22] Dynamically indexed {len(entries)} REAL Blender 5.3 operators across ALL modules.")
    return _OP_INDEX


# ==============================================================================
# LAYER 3: LIVE BLENDER RNA MODIFIER & PROPERTY ENGINE
# ==============================================================================
def _set_rna_property(target, prop_query, raw_value):
    if target is None or not hasattr(target, "bl_rna"):
        return False, ""
    pq = re.sub(r"[^a-z0-9]+", " ", str(prop_query).lower()).strip()
    mapped = _RNA_PROP_ALIASES.get(pq, pq.replace(" ", "_"))
    props = target.bl_rna.properties

    chosen_prop = None
    if mapped in props and not props[mapped].is_readonly:
        chosen_prop = props[mapped]
    else:
        for p in props:
            if p.identifier == "rna_type" or p.is_readonly:
                continue
            pname = re.sub(r"[^a-z0-9]+", " ", (p.name or "").lower()).strip()
            pid = p.identifier.replace("_", " ")
            if pq == pname or pq == pid or mapped == p.identifier:
                chosen_prop = p
                break
        if chosen_prop is None:
            for p in props:
                if p.identifier == "rna_type" or p.is_readonly:
                    continue
                pname = re.sub(r"[^a-z0-9]+", " ", (p.name or "").lower()).strip()
                if pq and (pq in pname or pq in p.identifier):
                    chosen_prop = p
                    break

    if chosen_prop is None:
        return False, ""

    pid = chosen_prop.identifier
    ptype = chosen_prop.type
    try:
        if ptype == "FLOAT":
            val = float(raw_value)
            setattr(target, pid, val)
            return True, f"{chosen_prop.name}: {val:g}"
        if ptype == "INT":
            val = int(round(float(raw_value)))
            setattr(target, pid, val)
            return True, f"{chosen_prop.name}: {val}"
        if ptype == "BOOLEAN":
            s = str(raw_value).lower().strip()
            val = s in ("1", "true", "on", "yes", "enable", "enabled")
            setattr(target, pid, val)
            return True, f"{chosen_prop.name}: {'On' if val else 'Off'}"
        if ptype == "ENUM":
            s = re.sub(r"[^a-z0-9]+", " ", str(raw_value).lower()).strip()
            for item in chosen_prop.enum_items:
                if s in item.identifier.lower() or s in item.name.lower():
                    setattr(target, pid, item.identifier)
                    return True, f"{chosen_prop.name}: {item.name}"
    except Exception:
        return False, ""
    return False, ""


def _get_active_modifier(ctx):
    obj = getattr(ctx, "active_object", None)
    if obj is None or not obj.modifiers:
        return None
    name = _STATE.get("active_mod_name", "")
    if name and name in obj.modifiers:
        return obj.modifiers[name]
    return obj.modifiers[-1]


def _apply_inline_modifier_params(mod, text):
    """Parse inline modifier parameters like 'width 0.2 segments 4 shape 0.7 mirror x gap 2'."""
    applied = []
    # Axis toggles for Mirror / Array
    if mod.type == "MIRROR":
        if re.search(r"\bx\b", text):
            mod.use_axis = (True, False, False)
            applied.append("X")
        elif re.search(r"\by\b", text):
            mod.use_axis = (False, True, False)
            applied.append("Y")
        elif re.search(r"\bz\b", text):
            mod.use_axis = (False, False, True)
            applied.append("Z")
    elif mod.type == "ARRAY":
        m_cnt = re.search(r"(?:array|count|copies)\s+(\d+)", text)
        if m_cnt:
            mod.count = max(1, int(m_cnt.group(1)))
            applied.append(f"x{mod.count}")
        m_gap = re.search(r"(?:gap|offset|spacing|distance)\s+(-?\d+(?:\.\d+)?)", text)
        gap_val = float(m_gap.group(1)) if m_gap else 1.2
        if re.search(r"\by\b", text):
            mod.relative_offset_displace = (0.0, gap_val, 0.0)
            applied.append(f"Y:{gap_val:g}")
        elif re.search(r"\bz\b", text):
            mod.relative_offset_displace = (0.0, 0.0, gap_val)
            applied.append(f"Z:{gap_val:g}")
        elif m_gap or re.search(r"\bx\b", text):
            mod.relative_offset_displace = (gap_val, 0.0, 0.0)
            applied.append(f"X:{gap_val:g}")

    # Named numeric parameters ("segments 4", "width 0.2", "shape 0.7", "levels 2", "thickness 0.05")
    for m in re.finditer(r"\b(segments?|width|amount|shape|curve|profile|levels?|thickness|count|ratio|factor|iterations|angle)\s+(-?\d+(?:\.\d+)?)", text):
        ok, lbl = _set_rna_property(mod, m.group(1), m.group(2))
        if ok:
            applied.append(lbl)

    # Leading bare number right after modifier name ("add bevel 0.2", "add subdivision 2", "add solidify 0.05")
    if not applied:
        m_bare = re.search(r"(?:bevel|subdivision|subsurf|subdiv|solidify|thickness|smooth|decimate|wireframe)\s+(?:modifier\s+)?(-?\d+(?:\.\d+)?)", text)
        if m_bare:
            num = float(m_bare.group(1))
            if mod.type == "BEVEL":
                mod.width = abs(num)
                applied.append(f"Width {abs(num):g}")
            elif mod.type == "SUBSURF":
                lvl = max(1, min(5, int(round(abs(num)))))
                mod.levels = lvl
                mod.render_levels = lvl
                applied.append(f"Lvl {lvl}")
            elif mod.type == "SOLIDIFY":
                mod.thickness = num
                applied.append(f"Thick {num:g}")
            elif mod.type == "DECIMATE":
                mod.ratio = max(0.05, min(1.0, abs(num)))
                applied.append(f"Ratio {mod.ratio:g}")
            elif mod.type == "WIREFRAME":
                mod.thickness = abs(num)
                applied.append(f"Thick {abs(num):g}")

    if "vertices" in text or "vertex" in text:
        if mod.type == "BEVEL":
            mod.affect = "VERTICES"
            applied.append("Vertices")
    return applied


def _exec_modifier_command(ctx, q_clean):
    obj = getattr(ctx, "active_object", None)
    if obj is None:
        return False, ""

    # Apply / Remove active modifier
    if q_clean in ("apply modifier", "apply bevel", "apply mirror", "apply subdivision", "apply solidify", "apply array"):
        mod = _get_active_modifier(ctx)
        if mod is None:
            return False, ""
        mname = mod.name
        try:
            if ctx.mode != "OBJECT":
                bpy.ops.object.mode_set(mode="OBJECT")
            bpy.ops.object.modifier_apply(modifier=mname)
            _push_undo(f"Apply {mname}")
            return True, f"Applied {mname}"
        except Exception:
            return False, ""

    if q_clean in ("remove modifier", "delete modifier", "clear modifier"):
        mod = _get_active_modifier(ctx)
        if mod is None:
            return False, ""
        mname = mod.name
        obj.modifiers.remove(mod)
        _push_undo(f"Remove {mname}")
        return True, f"Removed {mname}"

    # Add modifier (e.g. "add bevel 0.2 segments 4 shape 0.7", "add mirror x", "add subdivision 2")
    if re.search(r"\b(add|put|create|make)\b", q_clean) and (
        "modifier" in q_clean or any(re.search(rf"\b{k}\b", q_clean) for k in _MODIFIER_MAP)
    ):
        for kw, mtype in _MODIFIER_MAP.items():
            if re.search(rf"\b{re.escape(kw)}\b", q_clean):
                # Avoid colliding with "add curve" or Edit-mode plain "bevel" unless modifier/params given
                if kw == "curve" and "modifier" not in q_clean:
                    continue
                mod = obj.modifiers.new(name=kw.title(), type=mtype)
                if kw == "bend":
                    mod.deform_method = "BEND"
                elif kw == "twist":
                    mod.deform_method = "TWIST"
                _STATE["active_mod_name"] = mod.name
                _STATE["active_target_kind"] = "modifier"
                applied = _apply_inline_modifier_params(mod, q_clean)
                _push_undo(f"Add {mod.name}")
                extra = (" (" + ", ".join(applied) + ")") if applied else ""
                return True, f"{mod.name}{extra}"

    # Follow-up RNA property adjustments on active modifier ("segments 4", "width 0.15", "shape 0.7")
    mod = _get_active_modifier(ctx)
    if mod is not None:
        m_prop = re.match(
            r"^(?:set\s+|change\s+|make\s+)?([a-z][a-z ]{1,20}?)\s+(?:to\s+)?(-?\d+(?:\.\d+)?|on|off|true|false|vertices|edges)$",
            q_clean,
        )
        if m_prop:
            pname = m_prop.group(1).strip()
            pval = m_prop.group(2).strip()
            if pname in _RNA_PROP_ALIASES or pname in ("width", "segments", "profile", "levels", "thickness", "count", "offset", "affect"):
                ok, lbl = _set_rna_property(mod, pname, pval)
                if ok:
                    if mod.type == "SUBSURF" and pname in ("level", "levels"):
                        try:
                            mod.render_levels = mod.levels
                        except Exception:
                            pass
                    _push_undo(f"{mod.name} {lbl}")
                    return True, f"{mod.name} {lbl}"

    return False, ""


# ==============================================================================
# LAYER 4: WORKSPACES, PROPERTIES TABS, GO BACK, OBJECTS & COLLECTIONS
# ==============================================================================
def _exec_navigation_or_scene(ctx, area, q_clean):
    # 1. Close Preferences / Go Back
    if q_clean in ("close preferences", "exit preferences", "back to 3d", "back to view", "go back", "back"):
        wm = getattr(bpy.context, "window_manager", None)
        if wm:
            for win in wm.windows:
                scr = getattr(win, "screen", None)
                if scr and len(scr.areas) == 1 and scr.areas[0].type in ("PREFERENCES", "FILE_BROWSER"):
                    try:
                        bpy.ops.screen.back_to_previous()
                        return True, "Back to 3D View"
                    except Exception:
                        try:
                            scr.areas[0].type = "VIEW_3D"
                            return True, "Back to 3D View"
                        except Exception:
                            pass
        if _STATE["nav_history"]:
            kind, prev_val = _STATE["nav_history"].pop()
            if kind == "workspace" and prev_val in bpy.data.workspaces:
                ctx.window.workspace = bpy.data.workspaces[prev_val]
                return True, f"Back: {prev_val}"
            if kind == "prop_tab":
                for a in ctx.screen.areas:
                    if a.type == "PROPERTIES":
                        try:
                            a.spaces.active.context = prev_val
                            return True, f"Back: {prev_val.title()}"
                        except Exception:
                            pass
            if kind == "mode" and ctx.active_object:
                try:
                    bpy.ops.object.mode_set(mode=prev_val)
                    return True, f"Back: {prev_val.title()}"
                except Exception:
                    pass
        if ctx.mode == "EDIT_MESH":
            try:
                bpy.ops.object.mode_set(mode="OBJECT")
                return True, "Object Mode"
            except Exception:
                pass
        return False, ""

    # 2. Switch Workspace Tabs ("Modeling", "UV Editing", "Shading", "Scripting", "Layout"...)
    ws_q = re.sub(r"^(?:go to|open|switch to|show)\s+", "", q_clean)
    ws_q = re.sub(r"\s+(?:tab|workspace|mode)$", "", ws_q).strip()
    target_ws = _WORKSPACE_ALIASES.get(ws_q)
    if target_ws is None:
        for ws in bpy.data.workspaces:
            wname = getattr(ws, "name", str(ws))
            if wname.lower() == ws_q:
                target_ws = wname
                break
    if target_ws is not None and target_ws in bpy.data.workspaces:
        if ws_q != "shading" or ("tab" in q_clean or "workspace" in q_clean or "go to" in q_clean or "switch" in q_clean or "open" in q_clean):
            _push_nav("workspace", ctx.window.workspace.name)
            ctx.window.workspace = bpy.data.workspaces[target_ws]
            return True, f"Tab: {target_ws}"

    # 3. Switch Properties Tabs ("Go to modifiers", "Open materials", "Go to render", "Go to world")
    if re.match(r"^(?:go to|open|show|switch to)\s+", q_clean) or q_clean.endswith(" tab"):
        tab_q = re.sub(r"^(?:go to|open|show|switch to)\s+", "", q_clean)
        tab_q = re.sub(r"\s+(?:tab|panel|properties|settings)$", "", tab_q).strip()
        if tab_q in _PROP_TABS:
            target_ctx = _PROP_TABS[tab_q]
            for a in ctx.screen.areas:
                if a.type == "PROPERTIES" and a.spaces.active:
                    try:
                        _push_nav("prop_tab", a.spaces.active.context)
                        a.spaces.active.context = target_ctx
                        a.tag_redraw()
                        return True, f"Props: {tab_q.title()}"
                    except Exception:
                        pass

    # 4. Collection Creation / Move ("create collection 1", "make it collection 1", "move to collection room")
    m_col = re.search(r"\b(?:create|make|new|move to|put in|add to)\s+(?:it\s+|a\s+)?collection(?:\s+(?:named|name|called))?\s+([a-z0-9 _-]+)$", q_clean)
    if m_col:
        cname = m_col.group(1).strip().title()
        if cname:
            col = bpy.data.collections.get(cname)
            if col is None:
                col = bpy.data.collections.new(cname)
                ctx.scene.collection.children.link(col)
            _ensure_selection(ctx)
            moved = 0
            for obj in list(ctx.selected_objects):
                for old_col in list(obj.users_collection):
                    old_col.objects.unlink(obj)
                if obj.name not in col.objects:
                    col.objects.link(obj)
                    moved += 1
            _push_undo(f"Collection {cname}")
            return True, f"Collection '{cname}' ({moved})"

    # 5. Select Scene Objects by Name ("select cube", "select cube and light", "select camera")
    if q_clean.startswith("select ") and not any(
        w in q_clean for w in (
            "all", "none", "invert", "linked", "bottom", "top", "left", "right",
            "front", "back", "below", "above", "hole", "holes", "diagonal", "cross",
            "last", "first", "path", "edge", "face", "vertex", "ring", "loop", "box", "tool"
        )
    ):
        target_str = q_clean[len("select "):].strip()
        parts = [p.strip() for p in re.split(r"\s+and\s+|\s*,\s*", target_str) if p.strip()]
        if parts and ctx.mode == "OBJECT":
            matched = []
            for p in parts:
                p_low = p.lower()
                for obj in ctx.scene.objects:
                    oname = obj.name.lower()
                    if oname == p_low or oname.startswith(p_low):
                        if obj not in matched:
                            matched.append(obj)
                            break
            if matched:
                bpy.ops.object.select_all(action="DESELECT")
                for obj in matched:
                    obj.select_set(True)
                ctx.view_layer.objects.active = matched[-1]
                _track_active_object(ctx)
                names = ", ".join(o.name for o in matched[:3])
                return True, f"Selected {names}"

    # 6. Reset All (rescues zoomed-out or distorted object completely!)
    if q_clean in ("reset all", "reset object", "fix zoom", "reset view"):
        _ensure_selection(ctx)
        if ctx.mode == "OBJECT" and ctx.selected_objects:
            bpy.ops.object.scale_clear()
            bpy.ops.object.rotation_clear()
            bpy.ops.object.location_clear()
            _push_undo("Reset All")
        try:
            bpy.ops.view3d.view_selected()
        except Exception:
            try:
                bpy.ops.view3d.view_all()
            except Exception:
                pass
        return True, "Reset All + Focus"

    return False, ""


# ==============================================================================
# LAYER 5: RELATIVE MODELING, BOUNDING-BOX ALIGNMENT, SHAPE INTENTS, BMESH SMART SELECT
# ==============================================================================
def _exec_relative_and_alignment(ctx, q_clean):
    obj = getattr(ctx, "active_object", None)
    if obj is None:
        return False, ""

    # Repeat last relative step ("more" / "again")
    if q_clean in ("more", "again", "one more", "do it again") and _STATE["last_relative_cmd"]:
        q_clean = _STATE["last_relative_cmd"]

    # 1. Exact Dimensions ("size 4 by 2 by 0.2" / "dimensions 5 by 3 by 0.1")
    m_sz = re.search(r"\b(?:size|dimensions?)\s+(\d+(?:\.\d+)?)\s+(?:by|x)\s+(\d+(?:\.\d+)?)(?:\s+(?:by|x)\s+(\d+(?:\.\d+)?))?", q_clean)
    if m_sz and ctx.mode == "OBJECT":
        dx = max(0.01, float(m_sz.group(1)))
        dy = max(0.01, float(m_sz.group(2)))
        dz = max(0.01, float(m_sz.group(3))) if m_sz.group(3) else obj.dimensions.z
        obj.dimensions = (dx, dy, dz)
        _push_undo(f"Size {dx:g}x{dy:g}x{dz:g}")
        return True, f"Size {dx:g}x{dy:g}x{dz:g}"

    # 2. Relative Sizing (Zero numbers needed — perfect for visual modeling!)
    step = 1.55 if ("much" in q_clean or "very" in q_clean or "way" in q_clean) else (
        1.12 if ("little" in q_clean or "bit" in q_clean or "slightly" in q_clean) else 1.28
    )
    inv = 1.0 / step
    rel_map = {
        "thinner": (inv, inv, 1.0),
        "slimmer": (inv, inv, 1.0),
        "narrower": (inv, 1.0, 1.0),
        "thicker": (step, step, 1.0),
        "fatter": (step, step, 1.0),
        "wider": (step, 1.0, 1.0),
        "longer": (step, 1.0, 1.0),
        "taller": (1.0, 1.0, step),
        "higher": (1.0, 1.0, step),
        "shorter": (1.0, 1.0, inv),
        "flatter": (1.0, 1.0, inv),
        "bigger": (step, step, step),
        "larger": (step, step, step),
        "smaller": (inv, inv, inv),
    }
    for kw, vec in rel_map.items():
        if re.search(rf"\b{kw}\b", q_clean):
            _ensure_selection(ctx)
            try:
                bpy.ops.transform.resize(value=vec)
            except Exception:
                obj.scale.x *= vec[0]
                obj.scale.y *= vec[1]
                obj.scale.z *= vec[2]
            _STATE["last_relative_cmd"] = q_clean
            _push_undo(f"Make {kw}")
            return True, f"{kw.title()}"

    # 3. Bounding-Box Placement & Alignment (Parent-Relative Math!)
    if ctx.mode == "OBJECT":
        if q_clean in ("put on floor", "drop to floor", "snap to floor", "on floor", "place on floor"):
            bmin, _ = _world_bbox(obj)
            obj.location.z -= bmin.z
            _push_undo("Put on Floor")
            return True, "On Floor (Z=0)"

        if q_clean in ("center object", "center", "move to center", "center all"):
            obj.location = (0.0, 0.0, obj.location.z)
            _push_undo("Center Object")
            return True, "Centered XY"

        # Find reference/parent object (second selected object, or previously active object)
        ref = None
        for o in ctx.selected_objects:
            if o != obj:
                ref = o
                break
        if ref is None and _STATE["prev_object_name"] in bpy.data.objects:
            cand = bpy.data.objects[_STATE["prev_object_name"]]
            if cand != obj:
                ref = cand

        if ref is not None:
            omin, omax = _world_bbox(obj)
            rmin, rmax = _world_bbox(ref)
            if any(p in q_clean for p in ("snap under", "put under", "place under", "move under")):
                obj.location.z += (rmin.z - omax.z)
                _push_undo(f"Snap under {ref.name}")
                return True, f"Under {ref.name}"
            if any(p in q_clean for p in ("snap on top", "put on top", "place on top", "move on top")):
                obj.location.z += (rmax.z - omin.z)
                _push_undo(f"On top of {ref.name}")
                return True, f"On Top of {ref.name}"
            if "corner" in q_clean:
                half_x = (omax.x - omin.x) * 0.5
                half_y = (omax.y - omin.y) * 0.5
                inset_x = half_x + (rmax.x - rmin.x) * 0.04
                inset_y = half_y + (rmax.y - rmin.y) * 0.04
                if "4 corners" in q_clean or "four corners" in q_clean or "all corners" in q_clean:
                    corners = [
                        (rmin.x + inset_x, rmin.y + inset_y),
                        (rmax.x - inset_x, rmin.y + inset_y),
                        (rmin.x + inset_x, rmax.y - inset_y),
                        (rmax.x - inset_x, rmax.y - inset_y),
                    ]
                    obj.location.x, obj.location.y = corners[0]
                    for cx_p, cy_p in corners[1:]:
                        dup = obj.copy()
                        dup.data = obj.data.copy()
                        dup.location.x = cx_p
                        dup.location.y = cy_p
                        for col in obj.users_collection:
                            col.objects.link(dup)
                    _push_undo("Mirror 4 Corners")
                    return True, "Copied to 4 Corners"
                tx = rmin.x + inset_x if "left" in q_clean else (rmax.x - inset_x if "right" in q_clean else obj.location.x)
                ty = rmin.y + inset_y if "front" in q_clean else (rmax.y - inset_y if "back" in q_clean else obj.location.y)
                obj.location.x = tx
                obj.location.y = ty
                _push_undo("Move to Corner")
                return True, "Moved to Corner"

    return False, ""


def _exec_plain_english_shape_and_color(ctx, q_clean):
    obj = getattr(ctx, "active_object", None)

    # 1. Quick Materials & Colors ("color red", "make it gold", "make it glass", "wood material")
    for cname, (rgba, metallic, rough, trans) in _COLOR_PRESETS.items():
        if q_clean == cname or re.search(rf"\b(?:color|colour|material|make it|paint|set)\s+(?:it\s+)?{cname}\b", q_clean) or q_clean == f"{cname} material":
            if obj is not None and obj.type in ("MESH", "CURVE", "SURFACE", "FONT"):
                mat_name = f"BF_{cname.title()}"
                mat = bpy.data.materials.get(mat_name)
                if mat is None:
                    mat = bpy.data.materials.new(name=mat_name)
                    mat.use_nodes = True
                    bsdf = next((n for n in mat.node_tree.nodes if n.type == "BSDF_PRINCIPLED"), None)
                    if bsdf is not None:
                        bsdf.inputs["Base Color"].default_value = rgba
                        bsdf.inputs["Metallic"].default_value = metallic
                        bsdf.inputs["Roughness"].default_value = rough
                        if trans > 0.0 and "Transmission Weight" in bsdf.inputs:
                            bsdf.inputs["Transmission Weight"].default_value = trans
                if obj.data.materials:
                    obj.data.materials[0] = mat
                else:
                    obj.data.materials.append(mat)
                _STATE["active_target_kind"] = "material"
                _push_undo(f"Material {cname.title()}")
                return True, f"Material: {cname.title()}"

    # 2. Plain-English Geometry Shape Intents!
    if any(p in q_clean for p in ("make it round", "make round", "spherical", "make it sphere", "make sphere", "to sphere", "round it")):
        _ensure_edit_mode(ctx)
        try:
            bpy.ops.transform.tosphere(value=1.0)
            _push_undo("To Sphere (Round)")
            return True, "Rounded (To Sphere)"
        except Exception:
            pass

    if any(p in q_clean for p in ("round edges", "round the edges", "smooth corners", "round corners")):
        if obj is not None:
            mod = obj.modifiers.new(name="Bevel", type="BEVEL")
            mod.width = 0.08
            mod.segments = 4
            _STATE["active_mod_name"] = mod.name
            _push_undo("Round Edges")
            return True, "Rounded Edges (Bevel 4)"

    if any(p in q_clean for p in ("make it flat", "flatten", "straighten")):
        if ctx.mode == "EDIT_MESH":
            bpy.ops.transform.resize(value=(1.0, 1.0, 0.0), constraint_axis=(False, False, True))
            _push_undo("Flatten Z")
            return True, "Flattened Z"

    if any(p in q_clean for p in ("make it smooth", "smooth it")):
        if ctx.mode == "EDIT_MESH":
            bpy.ops.mesh.vertices_smooth(factor=0.5, repeat=2)
            _push_undo("Smooth Vertices")
            return True, "Smoothed Vertices"
        elif obj is not None:
            bpy.ops.object.shade_smooth()
            return True, "Shade Smooth"

    if any(p in q_clean for p in ("make it sharp", "sharp edges", "crisp")):
        if obj is not None:
            bpy.ops.object.shade_flat()
            return True, "Shade Flat"

    if any(p in q_clean for p in ("make it hollow", "cut a hole", "cut hole")):
        if _ensure_edit_mode(ctx):
            try:
                bpy.ops.mesh.inset(thickness=0.12)
                bpy.ops.mesh.delete(type="FACE")
                _push_undo("Make Hollow")
                return True, "Hollowed Selection"
            except Exception:
                pass

    if any(p in q_clean for p in ("connect them", "join them", "merge them", "combine them")):
        if ctx.mode == "EDIT_MESH":
            # Try Bridge Edge Loops first (for separate loops/faces), fallback to Dissolve Faces (adjacent faces)
            try:
                res = bpy.ops.mesh.bridge_edge_loops()
                if res == {"FINISHED"}:
                    _push_undo("Bridge Edge Loops")
                    return True, "Bridged Loops"
            except Exception:
                pass
            try:
                bpy.ops.mesh.dissolve_faces()
                _push_undo("Join Faces")
                return True, "Joined Faces"
            except Exception:
                pass
        elif ctx.mode == "OBJECT":
            try:
                bpy.ops.object.join()
                _push_undo("Join Objects")
                return True, "Joined Objects"
            except Exception:
                pass

    return False, ""


def _exec_bmesh_smart_select(ctx, area, q_clean):
    """
    Camera-view-aware bmesh Smart Selections:
      - "select bottom part / top part / left part / right part / front part / back part"
      - "select below cut / above cut"
      - "select holes / select all holes / fill all holes"
      - "select diagonal / select cross / right corner to left corner"
      - "select bottom 10 faces / last 2 faces / right 3 faces / top 4 edges"
    """
    if not any(k in q_clean for k in ("select ", "holes", "fill all holes", "diagonal", "cross")):
        return False, ""

    obj = getattr(ctx, "active_object", None)
    if obj is None or obj.type != "MESH":
        return False, ""

    # 1. Holes detection & filling (boundary edges: len(e.link_faces) == 1)
    if "hole" in q_clean:
        if not _ensure_edit_mode(ctx):
            return False, ""
        bm = bmesh.from_edit_mesh(obj.data)
        bm.select_flush(False)
        for v in bm.verts: v.select = False
        for e in bm.edges: e.select = False
        for f in bm.faces: f.select = False
        count = 0
        for e in bm.edges:
            if e.is_boundary:
                e.select = True
                count += 1
        bm.select_flush(True)
        bmesh.update_edit_mesh(obj.data)
        if count == 0:
            return True, "No open holes found"
        if "grid" in q_clean:
            try:
                bpy.ops.mesh.fill_grid()
                _push_undo("Grid Fill Holes")
                return True, f"Grid Filled ({count} edges)"
            except Exception:
                pass
        if "fill" in q_clean:
            try:
                bpy.ops.mesh.fill()
                _push_undo("Fill Holes")
                return True, f"Filled Holes ({count} edges)"
            except Exception:
                pass
        return True, f"Selected Holes ({count} edges)"

    # 2. Diagonal / Cross Face Selection using live Camera View Projection!
    if "diagonal" in q_clean or "cross" in q_clean or ("corner" in q_clean and "to" in q_clean):
        if not _ensure_edit_mode(ctx):
            return False, ""
        bm = bmesh.from_edit_mesh(obj.data)
        if not bm.faces:
            return False, ""
        rv3d = area.spaces.active.region_3d if (area and area.spaces.active) else None
        view_mat = rv3d.view_matrix if rv3d else None
        mw = obj.matrix_world

        pts2d = []
        for f in bm.faces:
            wco = mw @ f.calc_center_median()
            vco = (view_mat @ wco) if view_mat else wco
            pts2d.append((f, vco.x, vco.y))

        xs = [p[1] for p in pts2d]
        ys = [p[2] for p in pts2d]
        min_x, max_x = min(xs), max(xs)
        min_y, max_y = min(ys), max(ys)
        rx = max(1e-5, max_x - min_x)
        ry = max(1e-5, max_y - min_y)

        # Anti-diagonal (bottom-left to top-right) vs main-diagonal (top-left to bottom-right)
        anti = ("right" in q_clean and "left" in q_clean) or ("anti" in q_clean)
        for v in bm.verts: v.select = False
        for e in bm.edges: e.select = False
        for f in bm.faces: f.select = False

        # Adaptive band width based on grid density
        tol = max(0.08, 1.35 / max(3.0, math.sqrt(len(bm.faces))))
        picked = 0
        for f, x, y in pts2d:
            nx = (x - min_x) / rx
            ny = (y - min_y) / ry
            dist = abs(nx - ny) if anti else abs(nx - (1.0 - ny))
            if dist <= tol:
                f.select = True
                picked += 1
        bm.select_flush(True)
        bmesh.update_edit_mesh(obj.data)
        ctx.tool_settings.mesh_select_mode = (False, False, True)
        return True, f"Diagonal ({picked} faces)"

    # 3. Directional / Counted Part Selection ("select bottom part", "select below cut", "select bottom 10 faces", "select last 2 faces")
    m_dir = re.search(
        r"\b(bottom|below|lower|top|above|upper|left|right|front|back|last|first)\b(?:\s+(?:cut|part|half|section|side))?(?:\s+(\d+))?\s*(faces?|edges?|vert(?:ex|ices)|part|half)?",
        q_clean,
    )
    if m_dir and q_clean.startswith("select"):
        direction = m_dir.group(1)
        count_m = re.search(r"\b(\d+)\b", q_clean)
        n_pick = int(count_m.group(1)) if count_m else None
        elem_kind = "edge" if "edge" in q_clean else ("vert" if "vert" in q_clean else "face")

        if not _ensure_edit_mode(ctx):
            return False, ""
        bm = bmesh.from_edit_mesh(obj.data)
        mw = obj.matrix_world
        rv3d = area.spaces.active.region_3d if (area and area.spaces.active) else None
        view_mat = rv3d.view_matrix if rv3d else None

        elems = list(bm.edges) if elem_kind == "edge" else (list(bm.verts) if elem_kind == "vert" else list(bm.faces))
        if not elems:
            return False, ""

        # Compute sorting key for each element
        scored = []
        for el in elems:
            if elem_kind == "vert":
                wco = mw @ el.co
            elif elem_kind == "edge":
                wco = mw @ ((el.verts[0].co + el.verts[1].co) * 0.5)
            else:
                wco = mw @ el.calc_center_median()
            vco = (view_mat @ wco) if view_mat else wco
            if direction in ("bottom", "below", "lower"):
                key = wco.z
            elif direction in ("top", "above", "upper"):
                key = -wco.z
            elif direction == "left":
                key = vco.x
            elif direction in ("right", "last"):
                key = -vco.x
            elif direction == "first":
                key = vco.x
            elif direction == "front":
                key = wco.y
            else:  # back
                key = -wco.y
            scored.append((key, wco.z, el))

        scored.sort(key=lambda item: item[0])

        for v in bm.verts: v.select = False
        for e in bm.edges: e.select = False
        for f in bm.faces: f.select = False

        if n_pick is not None and n_pick > 0:
            chosen = [el for _, _, el in scored[:n_pick]]
        else:
            # Split by midpoint (or last cut Z if available for below/above)
            zs = [item[1] for item in scored]
            mid_z = _STATE["last_cut_z"] if (_STATE["last_cut_z"] is not None and direction in ("below", "above")) else (min(zs) + max(zs)) * 0.5
            if direction in ("bottom", "below", "lower"):
                chosen = [el for _, z, el in scored if z <= mid_z + 1e-4]
            elif direction in ("top", "above", "upper"):
                chosen = [el for _, z, el in scored if z >= mid_z - 1e-4]
            else:
                half = max(1, len(scored) // 2)
                chosen = [el for _, _, el in scored[:half]]

        for el in chosen:
            el.select = True
        bm.select_flush(True)
        bmesh.update_edit_mesh(obj.data)
        if elem_kind == "face":
            ctx.tool_settings.mesh_select_mode = (False, False, True)
        elif elem_kind == "edge":
            ctx.tool_settings.mesh_select_mode = (False, True, False)
        else:
            ctx.tool_settings.mesh_select_mode = (True, False, False)
        return True, f"Selected {len(chosen)} {elem_kind}s"

    return False, ""


# ==============================================================================
# CORE KEYMAP + TRANSFORM + NATURAL DISPATCHERS
# ==============================================================================
def _exec_real_keymap(ctx, area, key_raw, ctrl, shift, alt):
    k = str(key_raw or "").strip().upper()
    if not k:
        return False, ""
    if ctrl and k == "Q":
        return True, "Ctrl+Q blocked (Safety)"

    if area and area.type == "VIEW_3D":
        if not ctrl and not shift and not alt:
            if k in ("W", "G", "R", "S", "C"):
                if _set_tool(_TOOL_FOR_OP[k]):
                    return True, f"{k}: {_TOOL_FOR_OP[k].split('.')[-1].title()}"
            if k in ("E", "I", "K") and ctx.mode == "EDIT_MESH":
                if _set_tool(_TOOL_FOR_OP[k]):
                    return True, f"{k}: {_TOOL_FOR_OP[k].split('.')[-1].title()}"
            if k == "N" and area.spaces.active:
                area.spaces.active.show_region_ui = not area.spaces.active.show_region_ui
                return True, "Sidebar"
            if k == "T" and area.spaces.active:
                area.spaces.active.show_region_toolbar = not area.spaces.active.show_region_toolbar
                return True, "Toolbar"
        if ctrl and not shift and not alt:
            if k == "R" and _ensure_edit_mode(ctx):
                _set_tool("builtin.loop_cut")
                return True, "Loop Cut"
            if k == "B" and _ensure_edit_mode(ctx):
                _set_tool("builtin.bevel")
                return True, "Bevel"

    bl_type = _KEY_TO_BLENDER_TYPE.get(k, k)
    kc = getattr(ctx.window_manager.keyconfigs, "active", None)
    if kc is None:
        return False, ""

    km_names = []
    km_names.extend(_MODE_KEYMAPS.get(ctx.mode, []))
    if area:
        km_names.extend(_AREA_KEYMAPS.get(area.type, []))
    km_names.extend(["3D View", "3D View Generic", "Window", "Screen"])

    ordered = []
    seen_km = set()
    for nm in km_names:
        if nm not in seen_km:
            seen_km.add(nm)
            ordered.append(nm)

    for nm in ordered:
        km = kc.keymaps.get(nm)
        if km is None:
            continue
        for kmi in km.keymap_items:
            if not kmi.active or kmi.type != bl_type:
                continue
            if bool(kmi.ctrl) != ctrl or bool(kmi.shift) != shift or bool(kmi.alt) != alt:
                continue
            if not kmi.idname or "." not in kmi.idname:
                continue
            props = _extract_kmi_props(kmi)
            ok, lbl = _invoke_operator(kmi.idname, props)
            if ok:
                return True, lbl

    return False, ""


def _exec_transform(ctx, cmd):
    op = str(cmd.get("op", "")).upper()
    axis = str(cmd.get("axis", "")).upper()
    val = cmd.get("value")
    if val is None:
        return False, ""
    try:
        num = float(val)
    except (TypeError, ValueError):
        return False, ""

    # Safety guard: Scale 0 flattens mesh to degenerate plane & breaks viewport zoom!
    if op == "S" and abs(num) < 1e-4:
        return False, "Blocked Scale 0"

    _ensure_selection(ctx)

    if op in _TOOL_FOR_OP:
        if op != "E" or ctx.mode == "EDIT_MESH":
            _set_tool(_TOOL_FOR_OP[op])

    cx = axis == "X"
    cy = axis == "Y"
    cz = axis == "Z"
    has_axis = cx or cy or cz

    if op == "S":
        vec = (num, 1.0, 1.0) if cx else ((1.0, num, 1.0) if cy else ((1.0, 1.0, num) if cz else (num, num, num)))
        try:
            if has_axis:
                bpy.ops.transform.resize(value=vec, constraint_axis=(cx, cy, cz))
            else:
                bpy.ops.transform.resize(value=vec)
        except Exception:
            for obj in ctx.selected_objects:
                obj.scale.x *= vec[0]
                obj.scale.y *= vec[1]
                obj.scale.z *= vec[2]
        lbl = f"Scale {axis} {num:g}".strip()
        _push_undo(lbl)
        return True, lbl

    if op == "R":
        rot_axis = axis if has_axis else "Z"
        rad = math.radians(num)
        try:
            bpy.ops.transform.rotate(
                value=rad,
                orient_axis=rot_axis,
                orient_type="GLOBAL",
                constraint_axis=(rot_axis == "X", rot_axis == "Y", rot_axis == "Z"),
            )
        except Exception:
            idx = {"X": 0, "Y": 1, "Z": 2}[rot_axis]
            for obj in ctx.selected_objects:
                obj.rotation_euler[idx] += rad
        lbl = f"Rotate {rot_axis} {num:g}"
        _push_undo(lbl)
        return True, lbl

    if op == "G":
        vec = (num, 0.0, 0.0) if cx else ((0.0, num, 0.0) if cy else ((0.0, 0.0, num) if cz else (num, 0.0, 0.0)))
        try:
            if has_axis:
                bpy.ops.transform.translate(value=vec, constraint_axis=(cx, cy, cz))
            else:
                bpy.ops.transform.translate(value=vec)
        except Exception:
            for obj in ctx.selected_objects:
                obj.location.x += vec[0]
                obj.location.y += vec[1]
                obj.location.z += vec[2]
        lbl = f"Move {axis} {num:g}".strip()
        _push_undo(lbl)
        return True, lbl

    if op == "E":
        if _ensure_edit_mode(ctx):
            vec = (num, 0.0, 0.0) if cx else ((0.0, num, 0.0) if cy else (0.0, 0.0, num))
            bpy.ops.mesh.extrude_region_move(
                TRANSFORM_OT_translate={
                    "value": vec,
                    "constraint_axis": (cx, cy, cz) if has_axis else (False, False, True),
                }
            )
            lbl = f"Extrude {axis} {num:g}".strip()
            _push_undo(lbl)
            return True, lbl

    return False, ""



# ==============================================================================
# V18 UPGRADES: FUZZY TYPO + TELUGU, BOOLEAN CUTTER, PROCEDURAL PBR, GLOW,
#               SKY LIGHTING, CURVED PIPE / ARCH / STAIRS, HIGHLIGHT & REBUILD
# ==============================================================================

_V18_TELUGU_MAP = {
    "క్యూబ్": "cube",
    "ఘనం": "cube",
    "సిలిండర్": "cylinder",
    "స్థూపం": "cylinder",
    "గోళం": "sphere",
    "స్పియర్": "sphere",
    "కోన్": "cone",
    "శంకువు": "cone",
    "టోరస్": "torus",
    "ప్లేన్": "plane",
    "మెట్లు": "stairs",
    "ఆర్చ్": "arch",
    "కమాను": "arch",
    "పైపు": "pipe",
    "వంగిన పైపు": "curved pipe",
    "రాయి": "stone",
    "చెక్క": "wood",
    "నీరు": "water",
    "ఇటుక": "brick",
    "పాలరాయి": "marble",
    "గడ్డి": "grass",
    "బంగారం": "gold",
    "వెండి": "silver",
    "గాజు": "glass",
    "మెరుపు": "glow",
    "సూర్యాస్తమయం": "sunset",
    "పగలు": "daylight",
    "రాత్రి": "night",
    "వెన్నెల": "moonlight",
    "స్టూడియో": "studio lights",
    "జరుపు": "move",
    "తిప్పు": "rotate",
    "పెంచు": "scale",
    "తొలగించు": "delete",
    "కట్": "cut",
    "జోడించు": "add",
    "సృజించు": "add",
    "మెత్తగా": "shade smooth",
    "ఎరుపు": "red",
    "నీలం": "blue",
    "ఆకుపచ్చ": "green",
    "తెలుపు": "white",
    "నలుపు": "black",
    "పసుపు": "yellow",
    "నారింజ": "orange",
    "metlu": "stairs",
    "rayi": "stone",
    "chekka": "wood",
    "neeru": "water",
    "ituka": "brick",
    "gaddi": "grass",
    "bangaram": "gold",
}

_V18_TYPO_MAP = {
    "bavel": "bevel", "bevl": "bevel", "bevell": "bevel", "beval": "bevel",
    "widht": "width", "wdith": "width", "widh": "width",
    "heigth": "height", "hight": "height", "heigh": "height",
    "lenght": "length", "lenth": "length", "dept": "depth", "deph": "depth",
    "cyllinder": "cylinder", "cylnder": "cylinder", "cilinder": "cylinder",
    "spher": "sphere", "spere": "sphere", "sphear": "sphere",
    "extude": "extrude", "extrud": "extrude", "subdivde": "subdivide",
    "bolean": "boolean", "boolen": "boolean", "boolian": "boolean",
    "subract": "subtract", "substract": "subtract", "unoin": "union",
    "intersec": "intersect", "materal": "material", "matrial": "material",
    "stares": "stairs", "stiars": "stairs", "curvd": "curved",
    "pype": "pipe", "arhc": "arch", "sunst": "sunset", "sunet": "sunset",
    "daylite": "daylight", "moonlite": "moonlight", "gloden": "golden",
    "marbel": "marble", "marbl": "marble", "brik": "brick", "birck": "brick",
    "woter": "water", "watr": "water", "stne": "stone", "ston": "stone",
    "gras": "grass", "grss": "grass", "glw": "glow", "gloww": "glow",
    "solify": "solidify", "solidfy": "solidify", "miror": "mirror",
    "aray": "array", "deleet": "delete", "renam": "rename", "selct": "select",
    "studoi": "studio", "lighs": "lights", "oragne": "orange", "cayn": "cyan",
}

_V18_GLOW_COLORS = {
    "orange": (1.0, 0.36, 0.04, 1.0),
    "blue": (0.08, 0.45, 1.0, 1.0),
    "white": (1.0, 0.98, 0.95, 1.0),
    "gold": (1.0, 0.72, 0.12, 1.0),
    "cyan": (0.04, 0.92, 1.0, 1.0),
    "red": (1.0, 0.08, 0.06, 1.0),
    "green": (0.10, 1.0, 0.26, 1.0),
    "purple": (0.62, 0.12, 1.0, 1.0),
    "pink": (1.0, 0.18, 0.62, 1.0),
    "yellow": (1.0, 0.92, 0.14, 1.0),
}


def _v18_normalize_query(raw_cmd):
    if not raw_cmd:
        return ""
    text = str(raw_cmd).strip()
    for k, v in _V18_TELUGU_MAP.items():
        if k in text:
            text = text.replace(k, " " + v + " ")
    text = re.sub(r"\s+", " ", text).strip()
    tokens = text.split(" ")
    out = []
    preserve_next = False
    for idx, tok in enumerate(tokens):
        low = tok.lower()
        clean = re.sub(r"[^a-z0-9_.-]", "", low)
        if preserve_next:
            out.append(tok)
            preserve_next = False
            continue
        if clean in ("rename", "select"):
            out.append(tok)
            preserve_next = True
            continue
        if clean == "of" and len(out) >= 2 and out[-2].lower() == "on" and out[-1].lower() == "top":
            out.append(tok)
            preserve_next = True
            continue
        if clean == "with":
            prev_low = out[-1].lower() if out else ""
            next_low = tokens[idx + 1].lower() if idx + 1 < len(tokens) else ""
            next_is_num = bool(re.match(r"^-?\d+(\.\d+)?$", next_low))
            if prev_low not in ("cut", "boolean", "align", "snap", "merge", "fill") and (
                next_is_num or prev_low in ("set", "make", "change")
            ):
                out.append("width")
                continue
            out.append(tok)
            continue
        if clean in _V18_TYPO_MAP:
            out.append(_V18_TYPO_MAP[clean])
            continue
        out.append(tok)
    if len(out) >= 2 and out[-1].lower() in ("add", "delete", "move", "rotate", "scale"):
        out = [out[-1]] + out[:-1]
    return " ".join(out)


def _v18_prune_orphans():
    try:
        for m in list(bpy.data.meshes):
            if m.users == 0:
                bpy.data.meshes.remove(m)
    except Exception:
        pass


def _v18_emit_step_ack(step_id, batch_id, obj_name, cmd, ok, msg):
    if step_id is None or int(step_id) <= 0:
        return
    try:
        payload = {
            "step_id": int(step_id),
            "batch_id": str(batch_id or ""),
            "obj_name": str(obj_name or ""),
            "cmd": str(cmd or ""),
            "ok": bool(ok),
            "msg": str(msg or "")[:180],
            "ts": int(time.time() * 1000),
        }
        with open(_tmp_file("bf_step_ack.jsonl"), "a", encoding="utf-8") as f:
            f.write(json.dumps(payload, ensure_ascii=False) + "\n")
    except Exception:
        pass


def _v18_record_recipe(obj, cmd_text, step_id=-1):
    if obj is None or not cmd_text:
        return
    try:
        raw = obj.get("bf_recipe_json", "[]")
        steps = json.loads(raw) if isinstance(raw, str) else []
        if not isinstance(steps, list):
            steps = []
    except Exception:
        steps = []
    steps.append({"step_id": int(step_id) if step_id is not None else -1, "cmd": str(cmd_text).strip()})
    try:
        obj["bf_recipe_json"] = json.dumps(steps, ensure_ascii=False)
    except Exception:
        pass
    _RECIPES_CACHE[obj.name] = steps


def _v18_is_heavy_cmd(cmd_low):
    heavy = (
        "boolean", "cut with", "remesh", "subsurf", "subdivision",
        "stairs", "arch", "curved pipe", "clear scene", "delete all",
        "golden hour", "sunset", "daylight", "moonlight", "studio light",
        "extrude", "bevel", "inset", "subdivide", "solidify", "edit mode",
    )
    return any(t in cmd_low for t in heavy)


def _v18_parse_float(text, key, default):
    m = re.search(r"\b" + key + r"\s*(?:=|:)?\s*(-?\d+(?:\.\d+)?)", text)
    if m:
        try:
            return float(m.group(1))
        except Exception:
            return default
    return default


def _v18_parse_int(text, key, default):
    m = re.search(r"\b" + key + r"\s*(?:=|:)?\s*(\d+)", text)
    if m:
        try:
            return int(m.group(1))
        except Exception:
            return default
    return default


def _v18_parse_vec3_after(text, keyword):
    m = re.search(
        r"\b" + keyword + r"\s+(-?\d+(?:\.\d+)?)\s*,?\s*(-?\d+(?:\.\d+)?)\s*,?\s*(-?\d+(?:\.\d+)?)",
        text,
    )
    if m:
        return (float(m.group(1)), float(m.group(2)), float(m.group(3)))
    return None


def _v18_set_active(ctx, obj, exclusive=True):
    if obj is None:
        return
    if exclusive:
        for o in list(ctx.view_layer.objects):
            try:
                o.select_set(False)
            except Exception:
                pass
    try:
        obj.select_set(True)
    except Exception:
        pass
    try:
        ctx.view_layer.objects.active = obj
    except Exception:
        pass
    _track_active_object(ctx)


def _v18_ensure_object_mode(ctx):
    if ctx.mode != "OBJECT" and ctx.active_object is not None:
        try:
            bpy.ops.object.mode_set(mode="OBJECT")
        except Exception:
            pass


def _v18_link_bm(ctx, name, bm, loc=(0.0, 0.0, 0.0), smooth=False):
    mesh = bpy.data.meshes.new(name + "_Mesh")
    bm.normal_update()
    bm.to_mesh(mesh)
    bm.free()
    if smooth:
        for p in mesh.polygons:
            p.use_smooth = True
    obj = bpy.data.objects.new(name, mesh)
    obj.location = Vector(loc)
    ctx.collection.objects.link(obj)
    _v18_set_active(ctx, obj, exclusive=True)
    return obj


def _v18_set_socket(node, names, val):
    for n in names:
        if n in node.inputs:
            try:
                node.inputs[n].default_value = val
                return node.inputs[n]
            except Exception:
                pass
    return None


def _v18_fresh_pbr(name):
    mat = bpy.data.materials.new(name=name)
    mat.use_nodes = True
    nt = mat.node_tree
    nt.nodes.clear()
    out = nt.nodes.new("ShaderNodeOutputMaterial")
    out.location = (520, 0)
    bsdf = nt.nodes.new("ShaderNodeBsdfPrincipled")
    bsdf.location = (220, 0)
    nt.links.new(bsdf.outputs["BSDF"], out.inputs["Surface"])
    return mat, nt, bsdf


def _v18_assign_mat(obj, mat):
    if obj is None or not hasattr(obj.data, "materials"):
        return
    if len(obj.data.materials) == 0:
        obj.data.materials.append(mat)
    else:
        obj.data.materials[0] = mat


def _v18_apply_procedural_pbr(obj, mat_kind):
    mat, nt, bsdf = _v18_fresh_pbr("BF_PBR_" + mat_kind.capitalize())
    tc = nt.nodes.new("ShaderNodeTexCoord")
    tc.location = (-760, 0)
    mp = nt.nodes.new("ShaderNodeMapping")
    mp.location = (-560, 0)
    nt.links.new(tc.outputs["Object"], mp.inputs["Vector"])

    # Normalize UV/Object mapping scale by object's real scale so tall pillars & wide floors NEVER stretch!
    try:
        sx = max(0.25, abs(float(obj.scale.x)))
        sy = max(0.25, abs(float(obj.scale.y)))
        sz = max(0.25, abs(float(obj.scale.z)))
    except Exception:
        sx, sy, sz = 1.0, 1.0, 1.0
    mp.inputs["Scale"].default_value = (sx, sy, sz)

    if mat_kind == "stone":
        vor = nt.nodes.new("ShaderNodeTexVoronoi")
        vor.location = (-360, 180)
        vor.inputs["Scale"].default_value = 6.5
        nt.links.new(mp.outputs["Vector"], vor.inputs["Vector"])
        noise = nt.nodes.new("ShaderNodeTexNoise")
        noise.location = (-360, -40)
        noise.inputs["Scale"].default_value = 14.0
        noise.inputs["Detail"].default_value = 12.0
        noise.inputs["Roughness"].default_value = 0.68
        nt.links.new(mp.outputs["Vector"], noise.inputs["Vector"])
        ramp = nt.nodes.new("ShaderNodeValToRGB")
        ramp.location = (-100, 140)
        ramp.color_ramp.elements[0].position = 0.22
        ramp.color_ramp.elements[0].color = (0.13, 0.13, 0.14, 1.0)
        ramp.color_ramp.elements[1].position = 0.80
        ramp.color_ramp.elements[1].color = (0.50, 0.48, 0.44, 1.0)
        nt.links.new(noise.outputs["Fac"], ramp.inputs["Fac"])
        nt.links.new(ramp.outputs["Color"], bsdf.inputs["Base Color"])
        bump = nt.nodes.new("ShaderNodeBump")
        bump.location = (-40, -140)
        bump.inputs["Strength"].default_value = 0.55
        bump.inputs["Distance"].default_value = 0.045
        nt.links.new(noise.outputs["Fac"], bump.inputs["Height"])
        nt.links.new(bump.outputs["Normal"], bsdf.inputs["Normal"])
        _v18_set_socket(bsdf, ("Roughness",), 0.85)
    elif mat_kind == "wood":
        mp.inputs["Scale"].default_value = (sx * 1.4, sy * 1.4, sz * 5.2)
        wave = nt.nodes.new("ShaderNodeTexWave")
        wave.wave_type = "RINGS"
        wave.rings_direction = "Z"
        wave.inputs["Scale"].default_value = 3.6
        wave.inputs["Distortion"].default_value = 7.2
        wave.inputs["Detail"].default_value = 8.0
        nt.links.new(mp.outputs["Vector"], wave.inputs["Vector"])
        ramp = nt.nodes.new("ShaderNodeValToRGB")
        ramp.color_ramp.elements[0].position = 0.18
        ramp.color_ramp.elements[0].color = (0.11, 0.048, 0.018, 1.0)
        ramp.color_ramp.elements[1].position = 0.82
        ramp.color_ramp.elements[1].color = (0.44, 0.23, 0.09, 1.0)
        nt.links.new(wave.outputs["Fac"], ramp.inputs["Fac"])
        nt.links.new(ramp.outputs["Color"], bsdf.inputs["Base Color"])
        bump = nt.nodes.new("ShaderNodeBump")
        bump.inputs["Strength"].default_value = 0.28
        bump.inputs["Distance"].default_value = 0.02
        nt.links.new(wave.outputs["Fac"], bump.inputs["Height"])
        nt.links.new(bump.outputs["Normal"], bsdf.inputs["Normal"])
        _v18_set_socket(bsdf, ("Roughness",), 0.50)
    elif mat_kind == "water":
        noise = nt.nodes.new("ShaderNodeTexNoise")
        noise.inputs["Scale"].default_value = 14.0
        noise.inputs["Detail"].default_value = 10.0
        noise.inputs["Roughness"].default_value = 0.52
        nt.links.new(mp.outputs["Vector"], noise.inputs["Vector"])
        bump = nt.nodes.new("ShaderNodeBump")
        bump.inputs["Strength"].default_value = 0.22
        bump.inputs["Distance"].default_value = 0.022
        nt.links.new(noise.outputs["Fac"], bump.inputs["Height"])
        nt.links.new(bump.outputs["Normal"], bsdf.inputs["Normal"])
        _v18_set_socket(bsdf, ("Base Color",), (0.04, 0.36, 0.48, 1.0))
        _v18_set_socket(bsdf, ("Roughness",), 0.02)
        _v18_set_socket(bsdf, ("IOR",), 1.333)
        _v18_set_socket(bsdf, ("Transmission Weight", "Transmission"), 0.94)
    elif mat_kind == "brick":
        brick = nt.nodes.new("ShaderNodeTexBrick")
        brick.inputs["Scale"].default_value = 3.8
        brick.inputs["Mortar Size"].default_value = 0.022
        if "Mortar Smooth" in brick.inputs:
            brick.inputs["Mortar Smooth"].default_value = 0.15
        brick.inputs["Color1"].default_value = (0.50, 0.15, 0.08, 1.0)
        brick.inputs["Color2"].default_value = (0.33, 0.10, 0.06, 1.0)
        brick.inputs["Mortar"].default_value = (0.64, 0.62, 0.58, 1.0)
        nt.links.new(mp.outputs["Vector"], brick.inputs["Vector"])
        nt.links.new(brick.outputs["Color"], bsdf.inputs["Base Color"])
        bump = nt.nodes.new("ShaderNodeBump")
        bump.inputs["Strength"].default_value = 0.44
        bump.inputs["Distance"].default_value = 0.03
        nt.links.new(brick.outputs["Fac"], bump.inputs["Height"])
        nt.links.new(bump.outputs["Normal"], bsdf.inputs["Normal"])
        _v18_set_socket(bsdf, ("Roughness",), 0.80)
    elif mat_kind == "marble":
        wave = nt.nodes.new("ShaderNodeTexWave")
        wave.wave_type = "BANDS"
        wave.inputs["Scale"].default_value = 1.8
        wave.inputs["Distortion"].default_value = 10.5
        wave.inputs["Detail"].default_value = 9.0
        nt.links.new(mp.outputs["Vector"], wave.inputs["Vector"])
        ramp = nt.nodes.new("ShaderNodeValToRGB")
        ramp.color_ramp.elements[0].position = 0.12
        ramp.color_ramp.elements[0].color = (0.20, 0.21, 0.23, 1.0)
        ramp.color_ramp.elements[1].position = 0.36
        ramp.color_ramp.elements[1].color = (0.94, 0.93, 0.90, 1.0)
        nt.links.new(wave.outputs["Fac"], ramp.inputs["Fac"])
        nt.links.new(ramp.outputs["Color"], bsdf.inputs["Base Color"])
        _v18_set_socket(bsdf, ("Roughness",), 0.10)
        _v18_set_socket(bsdf, ("Coat Weight", "Clearcoat"), 0.35)
    elif mat_kind == "grass":
        noise = nt.nodes.new("ShaderNodeTexNoise")
        noise.inputs["Scale"].default_value = 18.0
        noise.inputs["Detail"].default_value = 14.0
        noise.inputs["Roughness"].default_value = 0.78
        nt.links.new(mp.outputs["Vector"], noise.inputs["Vector"])
        ramp = nt.nodes.new("ShaderNodeValToRGB")
        ramp.color_ramp.elements[0].position = 0.25
        ramp.color_ramp.elements[0].color = (0.035, 0.14, 0.025, 1.0)
        ramp.color_ramp.elements[1].position = 0.78
        ramp.color_ramp.elements[1].color = (0.20, 0.44, 0.055, 1.0)
        nt.links.new(noise.outputs["Fac"], ramp.inputs["Fac"])
        nt.links.new(ramp.outputs["Color"], bsdf.inputs["Base Color"])
        bump = nt.nodes.new("ShaderNodeBump")
        bump.inputs["Strength"].default_value = 0.46
        bump.inputs["Distance"].default_value = 0.03
        nt.links.new(noise.outputs["Fac"], bump.inputs["Height"])
        nt.links.new(bump.outputs["Normal"], bsdf.inputs["Normal"])
        _v18_set_socket(bsdf, ("Roughness",), 0.86)

    _v18_assign_mat(obj, mat)
    _push_undo("PBR " + mat_kind.capitalize())
    return True, "PBR: " + mat_kind.capitalize()

def _v18_apply_glow(obj, color_name, strength=8.0):
    rgba = _V18_GLOW_COLORS.get(color_name, _V18_GLOW_COLORS["cyan"])
    mat, nt, bsdf = _v18_fresh_pbr("BF_Glow_" + color_name.capitalize())
    _v18_set_socket(bsdf, ("Base Color",), rgba)
    _v18_set_socket(bsdf, ("Emission Color", "Emission"), rgba)
    _v18_set_socket(bsdf, ("Emission Strength",), float(strength))
    _v18_set_socket(bsdf, ("Roughness",), 0.25)
    _v18_assign_mat(obj, mat)
    _push_undo("Glow " + color_name.capitalize())
    return True, f"Glow: {color_name.capitalize()} ({strength:g})"


def _v18_apply_lighting_preset(ctx, preset_key):
    scene = ctx.scene
    if scene.world is None:
        scene.world = bpy.data.worlds.new("BF_World")
    world = scene.world
    world.use_nodes = True
    nt = world.node_tree
    nt.nodes.clear()
    wout = nt.nodes.new("ShaderNodeOutputWorld")
    bg = nt.nodes.new("ShaderNodeBackground")
    nt.links.new(bg.outputs["Background"], wout.inputs["Surface"])

    for o in list(bpy.data.objects):
        if o.type == "LIGHT" and o.name.startswith("BF_Light_"):
            ld = o.data
            bpy.data.objects.remove(o, do_unlink=True)
            if ld and ld.users == 0:
                bpy.data.lights.remove(ld)

    def _spawn(name, ltype, energy, color, loc, rot_deg, size=3.0):
        ldata = bpy.data.lights.new(name=name + "_Data", type=ltype)
        ldata.energy = float(energy)
        ldata.color = color
        if ltype == "AREA":
            ldata.size = float(size)
        lobj = bpy.data.objects.new(name=name, object_data=ldata)
        lobj.location = Vector(loc)
        lobj.rotation_euler = Euler(
            (math.radians(rot_deg[0]), math.radians(rot_deg[1]), math.radians(rot_deg[2])), "XYZ"
        )
        ctx.collection.objects.link(lobj)

    def _nishita(elev_deg, rot_deg, air, dust, ozone, bg_str):
        try:
            sky = nt.nodes.new("ShaderNodeTexSky")
            if hasattr(sky, "sky_type"):
                try:
                    sky.sky_type = "NISHITA"
                except Exception:
                    pass
            if hasattr(sky, "sun_disc"):
                sky.sun_disc = True
            if hasattr(sky, "sun_elevation"):
                sky.sun_elevation = math.radians(elev_deg)
            if hasattr(sky, "sun_rotation"):
                sky.sun_rotation = math.radians(rot_deg)
            if hasattr(sky, "air_density"):
                sky.air_density = air
            if hasattr(sky, "dust_density"):
                sky.dust_density = dust
            if hasattr(sky, "ozone_density"):
                sky.ozone_density = ozone
            nt.links.new(sky.outputs["Color"], bg.inputs["Color"])
            bg.inputs["Strength"].default_value = bg_str
        except Exception:
            bg.inputs["Color"].default_value = (0.35, 0.55, 0.85, 1.0)
            bg.inputs["Strength"].default_value = 1.0

    if preset_key == "golden_hour":
        _nishita(8.0, 35.0, 1.6, 2.2, 1.2, 0.85)
        _spawn("BF_Light_Sun", "SUN", 4.5, (1.0, 0.72, 0.38), (0, 0, 12), (82, 0, 35))
        return True, "Golden Hour (Nishita + Sun 4.5)"
    if preset_key == "sunset":
        _nishita(2.8, 52.0, 2.1, 3.4, 2.0, 0.75)
        _spawn("BF_Light_Sun", "SUN", 4.5, (1.0, 0.45, 0.18), (0, 0, 12), (87, 0, 52))
        return True, "Sunset (Nishita + Sun 4.5)"
    if preset_key == "daylight":
        _nishita(52.0, 20.0, 1.0, 1.0, 1.0, 1.0)
        _spawn("BF_Light_Sun", "SUN", 4.5, (1.0, 0.97, 0.92), (0, 0, 14), (38, 0, 20))
        return True, "Daylight (Nishita + Sun 4.5)"
    if preset_key == "night":
        bg.inputs["Color"].default_value = (0.008, 0.014, 0.036, 1.0)
        bg.inputs["Strength"].default_value = 0.35
        _spawn("BF_Light_NightRim", "SUN", 0.6, (0.45, 0.58, 0.95), (0, 0, 12), (45, 0, 120))
        return True, "Night Sky"
    if preset_key == "moonlight":
        bg.inputs["Color"].default_value = (0.014, 0.028, 0.062, 1.0)
        bg.inputs["Strength"].default_value = 0.55
        _spawn("BF_Light_Moon", "SUN", 1.8, (0.72, 0.85, 1.0), (0, 0, 14), (42, 0, -40))
        return True, "Moonlight"
    if preset_key == "studio":
        bg.inputs["Color"].default_value = (0.075, 0.08, 0.09, 1.0)
        bg.inputs["Strength"].default_value = 0.5
        _spawn("BF_Light_StudioKey", "AREA", 420.0, (1.0, 0.96, 0.90), (5.0, -5.0, 6.0), (52, 0, 42), 3.5)
        _spawn("BF_Light_StudioFill", "AREA", 180.0, (0.82, 0.90, 1.0), (-5.5, -3.5, 4.0), (62, 0, -52), 4.0)
        _spawn("BF_Light_StudioRim", "AREA", 260.0, (1.0, 0.98, 0.95), (0.0, 6.0, 5.5), (-55, 0, 0), 3.0)
        return True, "Studio 3-Point Lights"
    return False, ""


def _v18_apply_boolean_clean(ctx, target, cutter, operation="DIFFERENCE"):
    _v18_ensure_object_mode(ctx)
    if target is None or cutter is None or target == cutter:
        return False, "Need target & cutter"
    if target.type != "MESH" or cutter.type != "MESH":
        return False, "Boolean needs MESH"

    orig_verts = len(getattr(target.data, "vertices", []))
    applied = False
    for solver_mode in ("EXACT", "FAST"):
        mod = target.modifiers.new(name="BF_Boolean", type="BOOLEAN")
        mod.operation = operation
        mod.object = cutter
        try:
            mod.solver = solver_mode
        except Exception:
            pass
        _v18_set_active(ctx, target, exclusive=True)
        try:
            deps = ctx.evaluated_depsgraph_get()
            eval_obj = target.evaluated_get(deps)
            new_mesh = bpy.data.meshes.new_from_object(eval_obj, preserve_all_data_layers=True, depsgraph=deps)
            new_verts = len(getattr(new_mesh, "vertices", []))
            if solver_mode == "EXACT" and orig_verts > 0 and new_verts == orig_verts:
                # Retry with FAST solver if EXACT produced zero geometric change
                target.modifiers.remove(mod)
                if new_mesh and new_mesh.users == 0:
                    bpy.data.meshes.remove(new_mesh)
                continue
            old_mesh = target.data
            target.modifiers.remove(mod)
            target.data = new_mesh
            if old_mesh and old_mesh.users == 0:
                bpy.data.meshes.remove(old_mesh)
            applied = True
            break
        except Exception:
            try:
                bpy.ops.object.modifier_apply(modifier=mod.name)
                applied = True
                break
            except Exception:
                try:
                    target.modifiers.remove(mod)
                except Exception:
                    pass

    if applied and target.type == "MESH":
        try:
            bm_fix = bmesh.new()
            bm_fix.from_mesh(target.data)
            bmesh.ops.remove_doubles(bm_fix, verts=bm_fix.verts, dist=1e-5)
            bmesh.ops.recalc_face_normals(bm_fix, faces=bm_fix.faces)
            bm_fix.to_mesh(target.data)
            bm_fix.free()
        except Exception:
            pass

    try:
        cm = cutter.data
        bpy.data.objects.remove(cutter, do_unlink=True)
        if cm and cm.users == 0:
            bpy.data.meshes.remove(cm)
    except Exception:
        pass
    _v18_set_active(ctx, target, exclusive=True)
    if applied:
        _push_undo("Boolean " + operation.title())
    return applied, (f"Boolean {operation.lower()} applied" if applied else "Boolean failed")


def _v18_smart_cut(ctx, cmd_low):
    target = ctx.active_object
    if target is None or target.type != "MESH":
        ms = [o for o in bpy.data.objects if o.type == "MESH"]
        target = ms[-1] if ms else None
    if target is None or target.type != "MESH":
        return False, "Select a mesh before cutting"
    shape = "cylinder" if "cylinder" in cmd_low else ("sphere" if "sphere" in cmd_low else "cube")
    bmin, bmax = _world_bbox(target)
    center = (bmin + bmax) * 0.5
    dims = target.dimensions
    min_dim = max(0.2, min(dims.x, dims.y, dims.z))
    max_dim = max(0.4, max(dims.x, dims.y, dims.z))
    custom_at = _v18_parse_vec3_after(cmd_low, "at")
    cutter_loc = Vector(custom_at) if custom_at else center.copy()
    offset = _v18_parse_vec3_after(cmd_low, "offset")
    if offset:
        cutter_loc += Vector(offset)
    bm = bmesh.new()
    if shape == "cube":
        bmesh.ops.create_cube(bm, size=_v18_parse_float(cmd_low, "size", min_dim * 0.65))
    elif shape == "cylinder":
        rad = _v18_parse_float(cmd_low, "radius", min_dim * 0.36)
        depth = _v18_parse_float(cmd_low, "depth", max_dim * 1.45)
        bmesh.ops.create_cone(bm, cap_ends=True, cap_tris=False, segments=32, radius1=rad, radius2=rad, depth=depth)
    else:
        bmesh.ops.create_uvsphere(bm, u_segments=24, v_segments=16, radius=_v18_parse_float(cmd_low, "radius", min_dim * 0.48))
    cutter = _v18_link_bm(ctx, "__BF_Cutter__", bm, loc=cutter_loc, smooth=False)
    # Support axis x / axis y for clean horizontal tunnel/doorway/window cuts!
    if re.search(r"\baxis\s+y\b", cmd_low):
        cutter.rotation_euler = Euler((math.radians(90.0), 0.0, 0.0), "XYZ")
    elif re.search(r"\baxis\s+x\b", cmd_low):
        cutter.rotation_euler = Euler((0.0, math.radians(90.0), 0.0), "XYZ")
    w = _v18_parse_float(cmd_low, "width", -1.0)
    h = _v18_parse_float(cmd_low, "height", -1.0)
    d = _v18_parse_float(cmd_low, "length", -1.0)
    if w > 0: cutter.dimensions.x = w * 1.04
    if d > 0: cutter.dimensions.y = d * 1.04
    if h > 0: cutter.dimensions.z = h * 1.04
    ctx.view_layer.update()
    return _v18_apply_boolean_clean(ctx, target, cutter, operation="DIFFERENCE")

def _v18_create_curved_pipe(ctx, cmd_low):
    _v18_ensure_object_mode(ctx)
    tube_r = max(0.02, _v18_parse_float(cmd_low, "radius", 0.16))
    bend_r = max(tube_r + 0.05, _v18_parse_float(cmd_low, "bend", _v18_parse_float(cmd_low, "length", 1.2)))
    angle_deg = max(15.0, min(360.0, _v18_parse_float(cmd_low, "angle", 90.0)))
    arc_segs = max(6, min(64, _v18_parse_int(cmd_low, "segments", 20)))
    ring_segs = max(6, min(32, _v18_parse_int(cmd_low, "rings", 16)))
    bm = bmesh.new()
    angle_rad = math.radians(angle_deg)
    rings = []
    for i in range(arc_segs + 1):
        theta = (i / float(arc_segs)) * angle_rad
        cx = bend_r * math.cos(theta) - bend_r
        cz = bend_r * math.sin(theta)
        rx, rz = math.cos(theta), math.sin(theta)
        ring = []
        for j in range(ring_segs):
            phi = 2.0 * math.pi * j / float(ring_segs)
            cp, sp = math.cos(phi), math.sin(phi)
            ring.append(bm.verts.new((cx + tube_r * cp * rx, tube_r * sp, cz + tube_r * cp * rz)))
        rings.append(ring)
    for i in range(arc_segs):
        r0, r1 = rings[i], rings[i + 1]
        for j in range(ring_segs):
            jn = (j + 1) % ring_segs
            bm.faces.new((r0[j], r0[jn], r1[jn], r1[j]))
    if angle_deg < 359.0:
        bm.faces.new(list(reversed(rings[0])))
        bm.faces.new(list(rings[-1]))
    bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
    loc = _v18_parse_vec3_after(cmd_low, "at") or (0.0, 0.0, 0.0)
    obj = _v18_link_bm(ctx, "CurvedPipe", bm, loc=loc, smooth=True)
    _push_undo("Add Curved Pipe")
    return True, "Added " + obj.name


def _v18_create_arch(ctx, cmd_low):
    _v18_ensure_object_mode(ctx)
    width = max(0.4, _v18_parse_float(cmd_low, "width", 2.4))
    height = max(0.6, _v18_parse_float(cmd_low, "height", 2.8))
    depth = max(0.1, _v18_parse_float(cmd_low, "depth", 0.6))
    thick = max(0.08, min(width * 0.4, _v18_parse_float(cmd_low, "thickness", 0.36)))
    segs = max(6, min(48, _v18_parse_int(cmd_low, "segments", 16)))
    outer_r = width * 0.5
    inner_r = max(0.1, outer_r - thick)
    pillar_h = max(0.2, height - outer_r)
    hy = depth * 0.5
    bm = bmesh.new()

    def _prism(x0, x1, z0, z1):
        v = [
            bm.verts.new((x0, -hy, z0)), bm.verts.new((x1, -hy, z0)),
            bm.verts.new((x1, -hy, z1)), bm.verts.new((x0, -hy, z1)),
            bm.verts.new((x0, hy, z0)), bm.verts.new((x1, hy, z0)),
            bm.verts.new((x1, hy, z1)), bm.verts.new((x0, hy, z1)),
        ]
        bm.faces.new((v[0], v[1], v[2], v[3]))
        bm.faces.new((v[5], v[4], v[7], v[6]))
        bm.faces.new((v[4], v[0], v[3], v[7]))
        bm.faces.new((v[1], v[5], v[6], v[2]))
        bm.faces.new((v[3], v[2], v[6], v[7]))
        bm.faces.new((v[4], v[5], v[1], v[0]))

    _prism(-outer_r, -inner_r, 0.0, pillar_h)
    _prism(inner_r, outer_r, 0.0, pillar_h)
    rings = []
    for i in range(segs + 1):
        ang = math.pi * (1.0 - i / float(segs))
        ca, sa = math.cos(ang), math.sin(ang)
        ix, iz = inner_r * ca, pillar_h + inner_r * sa
        ox, oz = outer_r * ca, pillar_h + outer_r * sa
        rings.append((
            bm.verts.new((ix, -hy, iz)), bm.verts.new((ox, -hy, oz)),
            bm.verts.new((ox, hy, oz)), bm.verts.new((ix, hy, iz)),
        ))
    for i in range(segs):
        a, b = rings[i], rings[i + 1]
        for k in range(4):
            kn = (k + 1) % 4
            bm.faces.new((a[k], a[kn], b[kn], b[k]))
    bmesh.ops.remove_doubles(bm, verts=bm.verts, dist=1e-4)
    bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
    loc = _v18_parse_vec3_after(cmd_low, "at") or (0.0, 0.0, 0.0)
    obj = _v18_link_bm(ctx, "Arch", bm, loc=loc, smooth=False)
    _push_undo("Add Arch")
    return True, "Added " + obj.name


def _v18_create_stairs(ctx, cmd_low):
    _v18_ensure_object_mode(ctx)
    m_num = re.search(r"\bstairs\s+(\d+)", cmd_low)
    n_steps = int(m_num.group(1)) if m_num else _v18_parse_int(cmd_low, "steps", 10)
    n_steps = max(1, min(200, n_steps))
    width = max(0.2, _v18_parse_float(cmd_low, "width", 1.4))
    step_h = max(0.05, _v18_parse_float(cmd_low, "height", 0.18))
    step_d = max(0.08, _v18_parse_float(cmd_low, "depth", 0.28))
    bm = bmesh.new()
    hw = width * 0.5
    for i in range(n_steps):
        y0, y1, z0, z1 = i * step_d, (i + 1) * step_d, 0.0, (i + 1) * step_h
        v = [
            bm.verts.new((-hw, y0, z0)), bm.verts.new((hw, y0, z0)),
            bm.verts.new((hw, y1, z0)), bm.verts.new((-hw, y1, z0)),
            bm.verts.new((-hw, y0, z1)), bm.verts.new((hw, y0, z1)),
            bm.verts.new((hw, y1, z1)), bm.verts.new((-hw, y1, z1)),
        ]
        bm.faces.new((v[0], v[3], v[2], v[1]))
        bm.faces.new((v[4], v[5], v[6], v[7]))
        bm.faces.new((v[0], v[1], v[5], v[4]))
        bm.faces.new((v[2], v[3], v[7], v[6]))
        bm.faces.new((v[0], v[4], v[7], v[3]))
        bm.faces.new((v[1], v[2], v[6], v[5]))
    bmesh.ops.remove_doubles(bm, verts=bm.verts, dist=1e-4)
    bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
    loc = _v18_parse_vec3_after(cmd_low, "at") or (0.0, 0.0, 0.0)
    obj = _v18_link_bm(ctx, "Stairs", bm, loc=loc, smooth=False)
    _push_undo("Add Stairs")
    return True, f"Added {obj.name} ({n_steps})"


def _v25_remove_pointer_arrow():
    arr = bpy.data.objects.get("__BF_Pointer_Arrow__")
    if arr is not None:
        ad = arr.data
        try:
            bpy.data.objects.remove(arr, do_unlink=True)
        except Exception:
            pass
        if ad and getattr(ad, "users", 1) == 0 and isinstance(ad, bpy.types.Mesh):
            try:
                bpy.data.meshes.remove(ad)
            except Exception:
                pass


def _v25_spawn_pointer_arrow(ctx, target_obj):
    _v25_remove_pointer_arrow()
    if target_obj is None:
        return
    try:
        bmin, bmax = _world_bbox(target_obj)
        span = bmax - bmin
        cx = (bmin.x + bmax.x) * 0.5
        cy = (bmin.y + bmax.y) * 0.5
        top_z = bmax.z
        sz = max(0.06, min(0.55, max(span.x, span.y, span.z) * 0.45))
        gap = max(0.04, sz * 0.35)
        bm = bmesh.new()
        # Downward pointing arrowhead cone (tip at z=0, base at z=sz)
        ret_c = bmesh.ops.create_cone(
            bm, cap_ends=True, cap_tris=False, segments=12,
            radius1=0.001, radius2=sz * 0.42, depth=sz,
        )
        for v in (ret_c.get("verts", ()) if isinstance(ret_c, dict) else ()):
            if hasattr(v, "co"):
                v.co.z += sz * 0.5
        # Vertical shaft above cone
        ret_s = bmesh.ops.create_cone(
            bm, cap_ends=True, cap_tris=False, segments=10,
            radius1=sz * 0.14, radius2=sz * 0.14, depth=sz * 1.1,
        )
        for v in (ret_s.get("verts", ()) if isinstance(ret_s, dict) else ()):
            if hasattr(v, "co"):
                v.co.z += sz * 1.55
        bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
        mesh = bpy.data.meshes.new("__BF_Pointer_Arrow___Mesh")
        bm.normal_update()
        bm.to_mesh(mesh)
        bm.free()
        arrow = bpy.data.objects.new("__BF_Pointer_Arrow__", mesh)
        arrow.location = Vector((cx, cy, top_z + gap))
        try:
            arrow.color = (1.0, 0.88, 0.05, 1.0)
        except Exception:
            pass
        ctx.collection.objects.link(arrow)
        amat = bpy.data.materials.get("__BF_ARROW_GLOW__")
        if amat is None:
            amat, _, bsdf = _v18_fresh_pbr("__BF_ARROW_GLOW__")
            _v18_set_socket(bsdf, ("Base Color",), (1.0, 0.88, 0.05, 1.0))
            _v18_set_socket(bsdf, ("Emission Color", "Emission"), (1.0, 0.88, 0.05, 1.0))
            _v18_set_socket(bsdf, ("Emission Strength",), 8.0)
            _v18_set_socket(bsdf, ("Roughness",), 0.15)
        _v18_assign_mat(arrow, amat)
    except Exception:
        pass


def _v18_clear_highlight(area=None):
    _v25_remove_pointer_arrow()
    obj_name = _HIGHLIGHT_STATE.get("obj_name")
    orig_ct = _HIGHLIGHT_STATE.get("orig_color_type")
    if orig_ct and area is not None and getattr(area, "spaces", None) and area.spaces.active:
        try:
            area.spaces.active.shading.color_type = orig_ct
        except Exception:
            pass
    _HIGHLIGHT_STATE["orig_color_type"] = None

    if not obj_name:
        _HIGHLIGHT_STATE["obj_name"] = None
        return
    obj = bpy.data.objects.get(obj_name)
    if obj is not None:
        try:
            if _HIGHLIGHT_STATE.get("orig_color") is not None:
                obj.color = _HIGHLIGHT_STATE["orig_color"]
        except Exception:
            pass
        try:
            obj.show_wire = bool(_HIGHLIGHT_STATE.get("orig_show_wire", False))
        except Exception:
            pass
        try:
            orig_mats = _HIGHLIGHT_STATE.get("orig_mats")
            if orig_mats is not None and hasattr(obj.data, "materials"):
                obj.data.materials.clear()
                for mn in orig_mats:
                    obj.data.materials.append(bpy.data.materials.get(mn) if mn else None)
                obj.active_material_index = _HIGHLIGHT_STATE.get("orig_active_idx", 0)
        except Exception:
            pass
    _HIGHLIGHT_STATE["obj_name"] = None
    _HIGHLIGHT_STATE["orig_color"] = None
    _HIGHLIGHT_STATE["orig_mats"] = None
    _HIGHLIGHT_STATE["orig_show_wire"] = False


def _v18_highlight_object(ctx, area, obj_name):
    if not obj_name:
        return False, "No object name"
    _v18_clear_highlight(area)
    _v18_ensure_object_mode(ctx)
    obj = bpy.data.objects.get(obj_name)
    if obj is None:
        for o in bpy.data.objects:
            if o.name.lower() == str(obj_name).lower():
                obj = o
                break
    if obj is None:
        return False, "Not found: " + str(obj_name)
    _v18_set_active(ctx, obj, exclusive=True)
    _HIGHLIGHT_STATE["obj_name"] = obj.name
    try:
        _HIGHLIGHT_STATE["orig_color"] = tuple(obj.color)
        obj.color = (0.06, 0.56, 1.0, 1.0)
    except Exception:
        pass
    try:
        _HIGHLIGHT_STATE["orig_show_wire"] = bool(getattr(obj, "show_wire", False))
        obj.show_wire = True
    except Exception:
        pass
    # Make bright electric blue immediately visible in Solid View too!
    if area is not None and getattr(area, "spaces", None) and area.spaces.active:
        try:
            sh = area.spaces.active.shading
            if getattr(sh, "type", "") == "SOLID":
                _HIGHLIGHT_STATE["orig_color_type"] = sh.color_type
                sh.color_type = "OBJECT"
        except Exception:
            pass
    try:
        if hasattr(obj.data, "materials"):
            _HIGHLIGHT_STATE["orig_mats"] = [m.name if m else None for m in obj.data.materials]
            _HIGHLIGHT_STATE["orig_active_idx"] = obj.active_material_index
            hl = bpy.data.materials.get("__BF_HIGHLIGHT_GLOW__")
            if hl is None:
                hl, _, bsdf = _v18_fresh_pbr("__BF_HIGHLIGHT_GLOW__")
                _v18_set_socket(bsdf, ("Base Color",), (0.08, 0.58, 1.0, 1.0))
                _v18_set_socket(bsdf, ("Emission Color", "Emission"), (0.10, 0.62, 1.0, 1.0))
                _v18_set_socket(bsdf, ("Emission Strength",), 5.5)
                _v18_set_socket(bsdf, ("Roughness",), 0.2)
            _v18_assign_mat(obj, hl)
    except Exception:
        pass
    _v25_spawn_pointer_arrow(ctx, obj)
    ctx.view_layer.update()
    return True, "Glowing: " + obj.name

def _v18_rebuild_single_object(ctx, area, obj_name, recipe_cmds, edited_step_id=-1):
    _v18_clear_highlight(area)
    _v18_ensure_object_mode(ctx)
    target = bpy.data.objects.get(obj_name)
    if target is None:
        for o in bpy.data.objects:
            if o.name.lower() == str(obj_name).lower():
                target = o
                break
    orig_name = target.name if target else str(obj_name)
    orig_cols = list(target.users_collection) if target else [ctx.collection]
    orig_parent = target.parent if target else None
    orig_children = list(target.children) if target else []

    if target is not None:
        old_data = target.data
        bpy.data.objects.remove(target, do_unlink=True)
        if old_data and getattr(old_data, "users", 1) == 0 and isinstance(old_data, bpy.types.Mesh):
            try:
                bpy.data.meshes.remove(old_data)
            except Exception:
                pass

    prev_active = _BATCH_STATE["active"]
    _BATCH_STATE["active"] = True
    rebuilt = None
    ran = 0
    try:
        for r_cmd in recipe_cmds:
            c_str = str(r_cmd).strip()
            if not c_str:
                continue
            ok, _lbl = _exec_natural_operator(ctx, area, c_str)
            if ctx.active_object is not None:
                rebuilt = ctx.active_object
            if ok:
                ran += 1
    finally:
        _BATCH_STATE["active"] = prev_active

    if rebuilt is not None:
        rebuilt.name = orig_name
        for c in list(rebuilt.users_collection):
            if c not in orig_cols:
                try:
                    c.objects.unlink(rebuilt)
                except Exception:
                    pass
        for c in orig_cols:
            if rebuilt.name not in c.objects:
                try:
                    c.objects.link(rebuilt)
                except Exception:
                    pass
        if orig_parent is not None:
            try:
                rebuilt.parent = orig_parent
            except Exception:
                pass
        for ch in orig_children:
            try:
                ch.parent = rebuilt
            except Exception:
                pass
        _v18_set_active(ctx, rebuilt, exclusive=True)
    ctx.view_layer.update()
    _push_undo("Rebuild " + orig_name)
    msg = f"Rebuilt {orig_name} ({ran}/{len(recipe_cmds)})"
    _v18_emit_step_ack(edited_step_id, "rebuild", orig_name, "REBUILD", rebuilt is not None, msg)
    return rebuilt is not None, msg


def _v18_exec_extensions(ctx, area, raw_norm):
    """Handles V18 commands cleanly before falling through to V17's 5-layer engine."""
    cmd_low = raw_norm.lower().strip()
    obj = ctx.active_object

    # 0. Direct Zoom Out / Zoom In synonyms from ML Kit translation
    if cmd_low in ("decrease zoom", "reduce zoom", "zoom down", "zoom less"):
        ok, _ = _invoke_operator("view3d.zoom", {"delta": -4})
        if ok:
            return True, "Zoom Out"
    if cmd_low in ("increase zoom", "zoom up", "zoom more"):
        ok, _ = _invoke_operator("view3d.zoom", {"delta": 4})
        if ok:
            return True, "Zoom In"

    # 1. Clear Scene
    if cmd_low in ("clear scene", "delete all", "reset scene", "new scene"):
        _v18_clear_highlight(area)
        _v18_ensure_object_mode(ctx)
        for o in list(bpy.data.objects):
            if o.type in ("MESH", "CURVE", "EMPTY", "TEXT", "LIGHT"):
                bpy.data.objects.remove(o, do_unlink=True)
        _v18_prune_orphans()
        _push_undo("Clear Scene")
        return True, "Scene Cleared"

    # 2. Rename <NewName> (bare "rename" falls through to V17 TOPBAR_PT_name panel)
    m_ren = re.match(r"^rename\s+(?:to\s+)?(.+)$", raw_norm.strip(), re.IGNORECASE)
    if m_ren and obj is not None:
        new_n = m_ren.group(1).strip()
        if new_n:
            old_n = obj.name
            obj.name = new_n
            if old_n in _RECIPES_CACHE:
                _RECIPES_CACHE[obj.name] = _RECIPES_CACHE.pop(old_n)
            _push_undo("Rename " + obj.name)
            return True, "Renamed: " + obj.name

    # 3. Sky & World Lighting Presets
    if "golden hour" in cmd_low:
        return _v18_apply_lighting_preset(ctx, "golden_hour")
    if "sunset" in cmd_low:
        return _v18_apply_lighting_preset(ctx, "sunset")
    if "daylight" in cmd_low or "day light" in cmd_low:
        return _v18_apply_lighting_preset(ctx, "daylight")
    if "moonlight" in cmd_low or "moon light" in cmd_low:
        return _v18_apply_lighting_preset(ctx, "moonlight")
    if cmd_low in ("night", "night sky", "night light", "night lighting") or "set night" in cmd_low:
        return _v18_apply_lighting_preset(ctx, "night")
    if "studio light" in cmd_low or cmd_low == "studio":
        return _v18_apply_lighting_preset(ctx, "studio")

    # 4. Architectural Primitives: Curved Pipe, Arch, Stairs N
    if "curved pipe" in cmd_low:
        return _v18_create_curved_pipe(ctx, cmd_low)
    if re.search(r"\b(?:add|create|make)\s+arch\b", cmd_low) or cmd_low.startswith("arch"):
        return _v18_create_arch(ctx, cmd_low)
    if re.search(r"\b(?:add|create|make)\s+stairs\b", cmd_low) or cmd_low.startswith("stairs"):
        return _v18_create_stairs(ctx, cmd_low)

    # 5. Smart 1-Command Boolean Cutter & Booleans
    if "cut with" in cmd_low:
        return _v18_smart_cut(ctx, cmd_low)
    if cmd_low.startswith("boolean ") or re.search(r"\bboolean\s+(subtract|difference|union|intersect)\b", cmd_low):
        op = "UNION" if "union" in cmd_low else ("INTERSECT" if "intersect" in cmd_low else "DIFFERENCE")
        if obj is None:
            return False, "Select target mesh"
        cutter = None
        m_bn = re.search(r"boolean\s+(?:subtract|difference|union|intersect)\s+([a-zA-Z0-9_.-]+)", cmd_low)
        if m_bn:
            cn = m_bn.group(1).lower()
            for o in bpy.data.objects:
                if o.name.lower() == cn and o != obj:
                    cutter = o
                    break
        if cutter is None:
            for o in ctx.selected_objects:
                if o != obj and o.type == "MESH":
                    cutter = o
                    break
        return _v18_apply_boolean_clean(ctx, obj, cutter, operation=op)

    # 6. Parameterized Primitives ("Add cylinder radius 2 height 3 at 0 0 1", "Add cube size 3 at 0 0 2")
    m_pp = re.match(
        r"^(?:add|create|spawn|make)\s+(?:a\s+|an\s+)?(uv\s*sphere|ico\s*sphere|icosphere|cube|sphere|cylinder|cone|torus|plane|grid)\s+(.+)$",
        cmd_low,
    )
    if m_pp and any(k in m_pp.group(2) for k in ("at ", "size", "radius", "height", "depth", "segments", "rings", "thickness", "subdivisions")):
        _v18_ensure_object_mode(ctx)
        kind = m_pp.group(1).replace(" ", "")
        if kind == "uvsphere": kind = "sphere"
        bm = bmesh.new()
        smooth = False
        if kind == "cube":
            bmesh.ops.create_cube(bm, size=_v18_parse_float(cmd_low, "size", 2.0))
        elif kind == "sphere":
            bmesh.ops.create_uvsphere(
                bm,
                u_segments=max(6, min(64, _v18_parse_int(cmd_low, "segments", 24))),
                v_segments=max(4, min(48, _v18_parse_int(cmd_low, "rings", 16))),
                radius=_v18_parse_float(cmd_low, "radius", 1.0),
            )
            smooth = True
        elif kind == "icosphere":
            bmesh.ops.create_icosphere(
                bm,
                subdivisions=max(1, min(5, _v18_parse_int(cmd_low, "subdivisions", 2))),
                radius=_v18_parse_float(cmd_low, "radius", 1.0),
            )
            smooth = True
        elif kind == "cylinder":
            rad = _v18_parse_float(cmd_low, "radius", 1.0)
            dep = _v18_parse_float(cmd_low, "depth", _v18_parse_float(cmd_low, "height", 2.0))
            bmesh.ops.create_cone(
                bm, cap_ends=True, cap_tris=False,
                segments=max(6, min(64, _v18_parse_int(cmd_low, "segments", 24))),
                radius1=rad, radius2=rad, depth=dep,
            )
            smooth = True
        elif kind == "cone":
            rad = _v18_parse_float(cmd_low, "radius", 1.0)
            dep = _v18_parse_float(cmd_low, "depth", _v18_parse_float(cmd_low, "height", 2.0))
            bmesh.ops.create_cone(
                bm, cap_ends=True, cap_tris=False,
                segments=max(6, min(64, _v18_parse_int(cmd_low, "segments", 24))),
                radius1=rad, radius2=0.0, depth=dep,
            )
            smooth = True
        elif kind in ("plane", "grid"):
            segs = 1 if kind == "plane" else max(2, min(64, _v18_parse_int(cmd_low, "segments", 10)))
            bmesh.ops.create_grid(bm, x_segments=segs, y_segments=segs, size=_v18_parse_float(cmd_low, "size", 4.0) * 0.5)
        elif kind == "torus":
            maj_r = _v18_parse_float(cmd_low, "radius", 1.0)
            min_r = _v18_parse_float(cmd_low, "thickness", 0.28)
            maj_s = max(8, min(64, _v18_parse_int(cmd_low, "segments", 28)))
            min_s = 14
            rings = []
            for i in range(maj_s):
                th = 2.0 * math.pi * i / maj_s
                ct, st = math.cos(th), math.sin(th)
                rings.append([
                    bm.verts.new(((maj_r + min_r * math.cos(2.0 * math.pi * j / min_s)) * ct,
                                  (maj_r + min_r * math.cos(2.0 * math.pi * j / min_s)) * st,
                                  min_r * math.sin(2.0 * math.pi * j / min_s)))
                    for j in range(min_s)
                ])
            for i in range(maj_s):
                r0, r1 = rings[i], rings[(i + 1) % maj_s]
                for j in range(min_s):
                    jn = (j + 1) % min_s
                    bm.faces.new((r0[j], r1[j], r1[jn], r0[jn]))
            smooth = True
        loc = _v18_parse_vec3_after(cmd_low, "at") or (0.0, 0.0, 0.0)
        new_obj = _v18_link_bm(ctx, kind.capitalize(), bm, loc=loc, smooth=smooth)
        _push_undo("Add " + new_obj.name)
        return True, "Added " + new_obj.name

    # 7. Glow Emission Materials ("Glow orange", "Glow cyan 10", etc.)
    m_gl = re.search(r"\b(?:glow|emission|emissive)\s+([a-z]+)(?:\s+(\d+(?:\.\d+)?))?", cmd_low)
    if m_gl and obj is not None and m_gl.group(1) in _V18_GLOW_COLORS:
        g_str = float(m_gl.group(2)) if m_gl.group(2) else 8.0
        return _v18_apply_glow(obj, m_gl.group(1), g_str)

    # 8. Procedural PBR Materials (stone, wood, water, brick, marble, grass)
    for pbr_kind in ("stone", "wood", "water", "brick", "marble", "grass"):
        if obj is not None and (
            cmd_low == pbr_kind
            or re.search(r"\b(?:material|mat|pbr|texture|color|colour|make it|paint|set|apply)\s+(?:it\s+)?" + pbr_kind + r"\b", cmd_low)
            or cmd_low == pbr_kind + " material"
        ):
            return _v18_apply_procedural_pbr(obj, pbr_kind)

    # 9. Batch-friendly Transforms ("Move x 2", "Rotate x 55", "Scale z 2", "Width 3", "Height 2")
    if obj is not None and ctx.mode == "OBJECT":
        m_tr = re.match(r"^(move|grab|rotate|scale)\s+([xyz])?\s*(-?\d+(?:\.\d+)?)$", cmd_low)
        if m_tr:
            op_map = {"move": "G", "grab": "G", "rotate": "R", "scale": "S"}
            return _exec_transform(ctx, {
                "op": op_map[m_tr.group(1)],
                "axis": (m_tr.group(2) or "").upper(),
                "value": float(m_tr.group(3)),
            })
        if re.match(r"^(?:width|height|length|depth)\s+\d", cmd_low):
            ctx.view_layer.update()
            w = _v18_parse_float(cmd_low, "width", -1.0)
            l = _v18_parse_float(cmd_low, "length", _v18_parse_float(cmd_low, "depth", -1.0))
            h = _v18_parse_float(cmd_low, "height", -1.0)
            changed = False
            if w > 0: obj.dimensions.x = w; changed = True
            if l > 0: obj.dimensions.y = l; changed = True
            if h > 0: obj.dimensions.z = h; changed = True
            if changed:
                _push_undo("Dimensions")
                return True, "Updated Dimensions"

    return False, ""




# ==============================================================================
# V22 REAL FULL-BLENDER DOMAIN ENGINE:
#   Rigging/Armature/Pose • Animation/Timeline/Keyframes • UV Editing • Sculpting
#   Shading/Nodes • Rendering/Cycles/EEVEE/Camera • Smart Edit/Object Geometry
# ==============================================================================
_SCULPT_BRUSH_ALIASES = {
    "draw": "Draw", "clay": "Clay Strips", "clay strips": "Clay Strips",
    "grab": "Grab", "smooth": "Smooth", "inflate": "Inflate",
    "crease": "Crease", "pinch": "Pinch", "flatten": "Flatten",
    "scrape": "Scrape", "snake hook": "Snake Hook", "mask": "Mask",
    "elastic": "Elastic Deform", "blob": "Blob", "thumb": "Thumb",
}


def _v22_exec_full_blender_domains(ctx, area, q_clean):
    obj = getattr(ctx, "active_object", None)
    scene = getattr(ctx, "scene", None)

    # --- A. ALL BLENDER MODES (Object, Edit, Sculpt, Pose, Weight Paint, Vertex Paint, Texture Paint) ---
    mode_map = {
        "sculpt mode": "SCULPT", "sculpting mode": "SCULPT",
        "pose mode": "POSE", "posing mode": "POSE",
        "weight paint": "WEIGHT_PAINT", "weight paint mode": "WEIGHT_PAINT",
        "vertex paint": "VERTEX_PAINT", "vertex paint mode": "VERTEX_PAINT",
        "texture paint": "TEXTURE_PAINT", "texture paint mode": "TEXTURE_PAINT",
    }
    if q_clean in mode_map:
        target_m = mode_map[q_clean]
        if target_m == "POSE" and (obj is None or obj.type != "ARMATURE"):
            arm = next((o for o in bpy.data.objects if o.type == "ARMATURE"), None)
            if arm is not None:
                _v18_set_active(ctx, arm, exclusive=True)
                obj = arm
        if obj is not None:
            try:
                _push_nav("mode", obj.mode)
                bpy.ops.object.mode_set(mode=target_m)
                return True, f"{target_m.replace('_', ' ').title()} Mode"
            except Exception:
                return False, f"Cannot enter {target_m} on {obj.type}"

    # --- B. RIGGING & ARMATURE (Add Armature, Bones, Extrude Bone, Automatic Weights, IK, Rest Pose, In Front) ---
    if q_clean in ("add armature", "add rig", "add skeleton", "add bone", "create armature", "create bone"):
        if obj is not None and obj.type == "ARMATURE" and ctx.mode == "EDIT_ARMATURE":
            ok, lbl = _invoke_operator("armature.bone_primitive_add", {}, prefer_exec=True)
            if ok:
                _push_undo("Add Bone")
                return True, "Added Bone"
        _v18_ensure_object_mode(ctx)
        ok, lbl = _invoke_operator("object.armature_add", {}, prefer_exec=True)
        if ok:
            _track_active_object(ctx)
            if ctx.active_object and ctx.active_object.type == "ARMATURE":
                try:
                    ctx.active_object.show_in_front = True
                except Exception:
                    pass
            _push_undo("Add Armature")
            return True, "Added Armature"

    if q_clean in ("extrude bone", "add child bone", "extend bone"):
        if obj is not None and obj.type == "ARMATURE":
            try:
                if ctx.mode != "EDIT_ARMATURE":
                    bpy.ops.object.mode_set(mode="EDIT")
                ok, lbl = _invoke_operator("armature.extrude_move", {"TRANSFORM_OT_translate": {"value": (0.0, 0.0, 1.0)}}, prefer_exec=True)
                if ok:
                    _push_undo("Extrude Bone")
                    return True, "Extruded Bone"
            except Exception:
                pass

    if q_clean.startswith("subdivide bone"):
        if obj is not None and obj.type == "ARMATURE":
            try:
                if ctx.mode != "EDIT_ARMATURE":
                    bpy.ops.object.mode_set(mode="EDIT")
                cuts = _v18_parse_int(q_clean, "bone", 2)
                m_c = re.search(r"(\d+)", q_clean)
                if m_c:
                    cuts = max(1, min(20, int(m_c.group(1))))
                ok, _ = _invoke_operator("armature.subdivide", {"number_cuts": cuts}, prefer_exec=True)
                if ok:
                    _push_undo(f"Subdivide Bone x{cuts}")
                    return True, f"Subdivided Bone ({cuts})"
            except Exception:
                pass

    if any(p in q_clean for p in ("automatic weights", "auto weights", "parent with weights", "bind rig", "skin mesh")):
        _v18_ensure_object_mode(ctx)
        ok, _ = _invoke_operator("object.parent_set", {"type": "ARMATURE_AUTO"}, prefer_exec=True)
        if ok:
            _push_undo("Parent Auto Weights")
            return True, "Parented (Auto Weights)"
        return False, "Select Mesh then Armature"

    if q_clean in ("parent empty groups", "parent with empty groups"):
        _v18_ensure_object_mode(ctx)
        ok, _ = _invoke_operator("object.parent_set", {"type": "ARMATURE_NAME"}, prefer_exec=True)
        if ok:
            _push_undo("Parent Empty Groups")
            return True, "Parented (Empty Groups)"

    if q_clean in ("clear parent", "unparent", "remove parent"):
        _v18_ensure_object_mode(ctx)
        ok, _ = _invoke_operator("object.parent_clear", {"type": "CLEAR_KEEP_TRANSFORM"}, prefer_exec=True)
        if ok:
            _push_undo("Clear Parent")
            return True, "Cleared Parent"

    if q_clean in ("bones in front", "show bones in front", "armature x ray", "xray bones"):
        arm = obj if (obj and obj.type == "ARMATURE") else next((o for o in bpy.data.objects if o.type == "ARMATURE"), None)
        if arm is not None:
            arm.show_in_front = not getattr(arm, "show_in_front", False)
            return True, f"Bones In Front: {'On' if arm.show_in_front else 'Off'}"

    if q_clean in ("reset pose", "clear pose", "reset bones"):
        if obj and obj.type == "ARMATURE":
            try:
                if ctx.mode != "POSE":
                    bpy.ops.object.mode_set(mode="POSE")
                bpy.ops.pose.select_all(action="SELECT")
                bpy.ops.pose.transforms_clear()
                _push_undo("Reset Pose")
                return True, "Pose Reset"
            except Exception:
                pass

    if q_clean in ("apply rest pose", "apply pose as rest pose", "set rest pose"):
        if obj and obj.type == "ARMATURE":
            try:
                if ctx.mode != "POSE":
                    bpy.ops.object.mode_set(mode="POSE")
                ok, _ = _invoke_operator("pose.armature_apply", {"selected": False}, prefer_exec=True)
                if ok:
                    _push_undo("Apply Rest Pose")
                    return True, "Applied Rest Pose"
            except Exception:
                pass

    if q_clean in ("add ik", "add ik constraint", "inverse kinematics"):
        if obj and obj.type == "ARMATURE":
            try:
                if ctx.mode != "POSE":
                    bpy.ops.object.mode_set(mode="POSE")
                ok, _ = _invoke_operator("pose.constraint_add", {"type": "IK"}, prefer_exec=True)
                if ok:
                    _push_undo("Add IK Constraint")
                    return True, "Added IK Constraint"
            except Exception:
                pass

    # --- C. ANIMATION & TIMELINE (Keyframes, Frame Navigation, FPS, Start/End, Auto-Key, Bake) ---
    if any(p in q_clean for p in ("insert keyframe", "add keyframe", "set keyframe", "keyframe all", "keyframe location", "keyframe rotation", "keyframe scale")):
        _ensure_selection(ctx)
        if "location" in q_clean:
            ktype = "Location"
        elif "rotation" in q_clean:
            ktype = "Rotation"
        elif "scale" in q_clean:
            ktype = "Scaling"
        else:
            ktype = "LocRotScale"
        ok, _ = _invoke_operator("anim.keyframe_insert_by_name", {"type": ktype}, prefer_exec=True)
        if not ok and obj is not None and scene is not None:
            try:
                f_cur = scene.frame_current
                if "location" in q_clean or ktype == "LocRotScale":
                    obj.keyframe_insert(data_path="location", frame=f_cur)
                if "rotation" in q_clean or ktype == "LocRotScale":
                    obj.keyframe_insert(data_path="rotation_euler", frame=f_cur)
                if "scale" in q_clean or ktype == "LocRotScale":
                    obj.keyframe_insert(data_path="scale", frame=f_cur)
                ok = True
            except Exception:
                pass
        if ok:
            _push_undo(f"Keyframe {ktype}")
            return True, f"Keyframe {ktype} @ F{scene.frame_current if scene else 1}"

    if q_clean in ("delete keyframe", "remove keyframe", "clear keyframes", "clear animation"):
        if "clear" in q_clean and obj is not None:
            try:
                obj.animation_data_clear()
                _push_undo("Clear Keyframes")
                return True, f"Cleared Animation ({obj.name})"
            except Exception:
                pass
        ok, _ = _invoke_operator("anim.keyframe_delete_v3d", {}, prefer_exec=True)
        if ok:
            _push_undo("Delete Keyframe")
            return True, "Deleted Keyframe"

    if scene is not None:
        m_fr = re.match(r"^(?:go to |jump to |set )?frame\s+(-?\d+)$", q_clean)
        if m_fr:
            fnum = int(m_fr.group(1))
            scene.frame_set(fnum)
            return True, f"Frame {fnum}"
        m_ef = re.match(r"^(?:set )?end frame\s+(\d+)$", q_clean)
        if m_ef:
            scene.frame_end = max(1, int(m_ef.group(1)))
            return True, f"End Frame: {scene.frame_end}"
        m_sf = re.match(r"^(?:set )?start frame\s+(\d+)$", q_clean)
        if m_sf:
            scene.frame_start = int(m_sf.group(1))
            return True, f"Start Frame: {scene.frame_start}"
        m_fps = re.match(r"^(?:set )?(?:fps|frame rate)\s+(\d+)$", q_clean)
        if m_fps:
            scene.render.fps = max(1, min(240, int(m_fps.group(1))))
            return True, f"FPS: {scene.render.fps}"
        if q_clean in ("next frame", "step forward"):
            scene.frame_set(scene.frame_current + 1)
            return True, f"Frame {scene.frame_current}"
        if q_clean in ("previous frame", "prev frame", "step back"):
            scene.frame_set(scene.frame_current - 1)
            return True, f"Frame {scene.frame_current}"
        if q_clean in ("first frame", "start frame", "jump to start"):
            scene.frame_set(scene.frame_start)
            return True, f"Frame {scene.frame_start}"
        if q_clean in ("last frame", "jump to end"):
            scene.frame_set(scene.frame_end)
            return True, f"Frame {scene.frame_end}"
        if q_clean in ("auto key", "auto keying", "auto key on", "auto key off", "toggle auto key"):
            ts = ctx.tool_settings
            ts.use_keyframe_insert_auto = (False if "off" in q_clean else (True if "on" in q_clean else not ts.use_keyframe_insert_auto))
            return True, f"Auto Key: {'On' if ts.use_keyframe_insert_auto else 'Off'}"

    # --- D. UV EDITING (Auto Edit-Mode + Auto Select-All + Real UV Ops!) ---
    if q_clean in ("unwrap", "uv unwrap", "smart uv", "smart uv project", "cube project", "cylinder project", "sphere project", "pack islands", "pack uv", "reset uv", "mark seam", "clear seam"):
        if obj is not None and obj.type == "MESH":
            _ensure_edit_mode(ctx)
            if q_clean not in ("mark seam", "clear seam"):
                _ensure_edit_has_selection(ctx)
            uv_map = {
                "unwrap": ("uv.unwrap", {"method": "ANGLE_BASED", "margin": 0.02}),
                "uv unwrap": ("uv.unwrap", {"method": "ANGLE_BASED", "margin": 0.02}),
                "smart uv": ("uv.smart_project", {"angle_limit": 1.1519, "island_margin": 0.02}),
                "smart uv project": ("uv.smart_project", {"angle_limit": 1.1519, "island_margin": 0.02}),
                "cube project": ("uv.cube_project", {}),
                "cylinder project": ("uv.cylinder_project", {}),
                "sphere project": ("uv.sphere_project", {}),
                "pack islands": ("uv.pack_islands", {"margin": 0.02}),
                "pack uv": ("uv.pack_islands", {"margin": 0.02}),
                "reset uv": ("uv.reset", {}),
                "mark seam": ("mesh.mark_seam", {"clear": False}),
                "clear seam": ("mesh.mark_seam", {"clear": True}),
            }
            idn, kws = uv_map[q_clean]
            ok, lbl = _invoke_operator(idn, kws, prefer_exec=True)
            if ok:
                _push_undo(lbl)
                return True, lbl

    # --- E. SCULPTING (Brushes, Voxel Remesh, Dyntopo, Symmetry) ---
    if q_clean in ("voxel remesh", "remesh sculpt", "remesh mesh"):
        if obj and obj.type == "MESH":
            ok, lbl = _invoke_operator("object.voxel_remesh", {}, prefer_exec=True)
            if ok:
                _push_undo("Voxel Remesh")
                return True, "Voxel Remesh"
    if q_clean in ("dyntopo", "dynamic topology", "toggle dyntopo"):
        if obj and obj.type == "MESH":
            try:
                if ctx.mode != "SCULPT":
                    bpy.ops.object.mode_set(mode="SCULPT")
                ok, _ = _invoke_operator("sculpt.dynamic_topology_toggle", {}, prefer_exec=True)
                if ok:
                    return True, "Toggled Dyntopo"
            except Exception:
                pass
    m_br = re.match(r"^(?:sculpt\s+|select\s+|use\s+)?([a-z ]+?)\s+brush$", q_clean)
    if m_br:
        bkey = m_br.group(1).strip()
        if bkey in _SCULPT_BRUSH_ALIASES and obj and obj.type == "MESH":
            try:
                if ctx.mode != "SCULPT":
                    bpy.ops.object.mode_set(mode="SCULPT")
                bname = _SCULPT_BRUSH_ALIASES[bkey]
                brush = bpy.data.brushes.get(bname)
                if brush and hasattr(ctx.tool_settings, "sculpt"):
                    ctx.tool_settings.sculpt.brush = brush
                    return True, f"Sculpt Brush: {bname}"
            except Exception:
                pass

    # --- F. RENDERING, ENGINE, SAMPLES, CAMERA, RESOLUTION & COMPOSITOR ---
    if scene is not None:
        if any(p in q_clean for p in ("cycles", "switch to cycles", "use cycles", "cycles render")):
            try:
                scene.render.engine = "CYCLES"
                return True, "Engine: Cycles"
            except Exception:
                pass
        if any(p in q_clean for p in ("eevee", "switch to eevee", "use eevee", "eevee render")):
            for eng in ("BLENDER_EEVEE_NEXT", "BLENDER_EEVEE"):
                try:
                    scene.render.engine = eng
                    return True, "Engine: EEVEE"
                except Exception:
                    pass
        if "workbench" in q_clean:
            try:
                scene.render.engine = "BLENDER_WORKBENCH"
                return True, "Engine: Workbench"
            except Exception:
                pass
        m_smp = re.search(r"\b(?:render\s+)?samples\s+(\d+)", q_clean)
        if m_smp:
            n_s = max(1, min(4096, int(m_smp.group(1))))
            try:
                if scene.render.engine == "CYCLES" and hasattr(scene, "cycles"):
                    scene.cycles.samples = n_s
                elif hasattr(scene, "eevee"):
                    scene.eevee.taa_render_samples = n_s
                return True, f"Render Samples: {n_s}"
            except Exception:
                pass
        if "transparent background" in q_clean or "film transparent" in q_clean:
            scene.render.film_transparent = (False if "off" in q_clean else (True if "on" in q_clean else not scene.render.film_transparent))
            return True, f"Transparent Film: {'On' if scene.render.film_transparent else 'Off'}"
        if "denoise" in q_clean and hasattr(scene, "cycles"):
            scene.cycles.use_denoising = (False if "off" in q_clean else (True if "on" in q_clean else not scene.cycles.use_denoising))
            return True, f"Denoise: {'On' if scene.cycles.use_denoising else 'Off'}"
        if q_clean in ("render animation", "render video"):
            ok, lbl = _invoke_operator("render.render", {"animation": True})
            if ok:
                return True, "Rendering Animation..."
        if q_clean in ("align camera", "camera to view", "align camera to view", "snap camera to view"):
            ok, _ = _invoke_operator("view3d.camera_to_view", {}, prefer_exec=True)
            if ok:
                return True, "Camera Aligned to View"
        if q_clean in ("lock camera", "lock camera to view", "unlock camera"):
            if area and area.type == "VIEW_3D" and area.spaces.active:
                sp = area.spaces.active
                sp.lock_camera = (False if "unlock" in q_clean else not getattr(sp, "lock_camera", False))
                return True, f"Lock Camera: {'On' if sp.lock_camera else 'Off'}"
        if q_clean in ("use compositor", "enable compositor", "compositor nodes"):
            scene.use_nodes = True
            return True, "Compositor Nodes Enabled"

    # --- G. SMART VISIBLE BEVEL / INSET / SUBDIVIDE / EXTRUDE (Never 0.0!) ---
    if re.match(r"^bevel(?:\s+.*)?$", q_clean) and obj is not None and obj.type == "MESH":
        amt = _v18_parse_float(q_clean, "bevel", _v18_parse_float(q_clean, "width", _v18_parse_float(q_clean, "offset", 0.1)))
        segs = _v18_parse_int(q_clean, "segments", 2)
        if ctx.mode == "EDIT_MESH":
            _ensure_edit_has_selection(ctx)
            ok, _ = _invoke_operator("mesh.bevel", {"offset": max(0.01, abs(amt)), "segments": max(1, min(12, segs)), "affect": "EDGES"}, prefer_exec=True)
            if ok:
                _push_undo(f"Bevel {amt:g}")
                return True, f"Beveled ({amt:g}, segs {segs})"
        else:
            mod = obj.modifiers.new(name="Bevel", type="BEVEL")
            mod.width = max(0.01, abs(amt))
            mod.segments = max(1, min(12, segs))
            _STATE["active_mod_name"] = mod.name
            _push_undo(f"Bevel Modifier {amt:g}")
            return True, f"Bevel ({amt:g}, segs {segs})"

    if re.match(r"^subdivide(?:\s+\d+)?$", q_clean) and obj is not None and obj.type == "MESH":
        m_c = re.search(r"(\d+)", q_clean)
        cuts = max(1, min(10, int(m_c.group(1)))) if m_c else 2
        if ctx.mode == "EDIT_MESH":
            _ensure_edit_has_selection(ctx)
            ok, _ = _invoke_operator("mesh.subdivide", {"number_cuts": cuts}, prefer_exec=True)
            if ok:
                _push_undo(f"Subdivide {cuts}")
                return True, f"Subdivided ({cuts})"
        else:
            mod = obj.modifiers.new(name="Subdivision", type="SUBSURF")
            mod.levels = min(4, cuts)
            mod.render_levels = min(4, cuts)
            _STATE["active_mod_name"] = mod.name
            _push_undo(f"Subsurf {mod.levels}")
            return True, f"Subdivision Lvl {mod.levels}"

    if re.match(r"^inset(?:\s+\d+(?:\.\d+)?)?$", q_clean) and obj is not None and obj.type == "MESH":
        _ensure_edit_mode(ctx)
        _ensure_edit_has_selection(ctx)
        m_t = re.search(r"(\d+(?:\.\d+)?)", q_clean)
        thick = max(0.01, float(m_t.group(1))) if m_t else 0.1
        ok, _ = _invoke_operator("mesh.inset", {"thickness": thick, "depth": 0.0}, prefer_exec=True)
        if ok:
            _push_undo(f"Inset {thick:g}")
            return True, f"Inset ({thick:g})"

    return False, ""




# ==============================================================================
# V26 ADAPTIVE TOPOLOGY INTELLIGENCE, COLLISION-AWARE SPATIAL AUTO-REFLOW,
# UNIFIED EXPLODE/PARTS/TRANSFORM INSPECTOR, LOCKED VCAM DOLLY & ZERO-AI IMAGE-3D:
#   - ZERO hardcoded heights or object names: analyzes live scene geometry!
#   - Contact-Graph Assembly Clustering -> Collision-Free Explode (never hits
#     neighboring machines & never sinks below ground Z!)
#   - Live Viewport Selection Sync -> Floating Part HUD + Resize/Move/Rotate + Haptics
#   - Adaptive Floor Plan Z-Histogram Cavity Cut + Adaptive Clear-Glass X-Ray
#   - Adaptive Smart Stress Test (selected or top load-bearing slab + adaptive load
#     presets + 3D Pointer Arrow + visible elastic deflection + native Color Attrs)
#   - Adaptive Mechanical Hinges (Door Z-Swing / Window Flap X / Table Leg Y)
#   - Locked Gyro VCam + Live Local Dolly + Play Shot
#   - Separate Pause & Replay Build Step Player + Throttled HUD
#   - 5 Adaptive Zero-AI Image-to-3D Modes (Ref Plane, Otsu/Sobel Auto-Trace GP+3D,
#     Heightmap Relief/Emboss, 360° Lathe Spin, 2-View Visual-Hull Boolean Carve)
# ==============================================================================
_V23_EXPLODE_ORIG = {}
_V23_SECTION_STATE = {"axis": "", "flip": False}
_V24_ISOLATE_HIDDEN = []
_V26_XRAY_LEVEL = 0          # 0=Off, 1=50% X-Ray, 2=Adaptive Clear Glass
_V26_LAST_ACTIVE_SIG = ""
_V23_BUILD_PLAYER = {
    "active": False,
    "paused": False,
    "done": False,
    "names": [],
    "index": 0,
    "speed": 1.0,
    "frames_per_part": 16,
    "orig_frame": 1,
    "cur_frame": 1.0,
    "t0": 0.0,
    "last_hud_sig": "",
}
_V25_HINGE_STATE = {
    "folded": False,
    "animating": False,
    "pivots": [],
    "target_folded": False,
    "scope": "all",
    "kind": "auto",
}
_V25_STRESS_STATE = {
    "active": False,
    "obj_name": None,
    "orig_mesh_name": None,
    "orig_mats": None,
    "orig_color_type": None,
    "load_kg": 100.0,
    "spot": "center",
}
_V25_VCAM_STATE = {
    "active": False,
    "cam_name": None,
    "base_euler": (1.1, 0.0, 0.7),
    "recording": False,
    "rec_frame": 1,
    "rec_start_frame": 1,
    "prev_persp": "PERSP",
    "prev_lock_camera": False,
}


def _v23_scene_meshes():
    return [
        o for o in bpy.data.objects
        if o.type == "MESH" and not o.name.startswith("__BF_")
    ]


def _v24_is_ground_plane(obj):
    if obj is None or obj.type != "MESH":
        return False
    low = obj.name.lower()
    try:
        dz = abs(float(obj.dimensions.z))
        dx = abs(float(obj.dimensions.x))
        dy = abs(float(obj.dimensions.y))
    except Exception:
        return False
    if dz < 0.015 and max(dx, dy) >= 2.0:
        return True
    if any(k in low for k in ("floor", "ground", "terrain", "courtyard")) and dz < 0.08 and max(dx, dy) >= 4.0:
        return True
    return False


def _v26_ground_z():
    grounds = [o for o in _v23_scene_meshes() if _v24_is_ground_plane(o)]
    if not grounds:
        return 0.0
    zs = []
    for g in grounds:
        try:
            _, bmax = _world_bbox(g)
            zs.append(float(bmax.z))
        except Exception:
            zs.append(float(g.location.z))
    return min(zs) if zs else 0.0


def _v24_hero_meshes(ctx=None, include_trees=True):
    all_m = _v23_scene_meshes()
    non_ground = [o for o in all_m if not _v24_is_ground_plane(o)]
    if not non_ground:
        return all_m
    if not include_trees:
        no_trees = [o for o in non_ground if not o.name.startswith("Tree_")]
        if no_trees:
            return no_trees
    return non_ground


def _v23_scene_bounds(objs=None):
    target_objs = objs if objs is not None else _v24_hero_meshes()
    if not target_objs:
        return Vector((-1.0, -1.0, 0.0)), Vector((1.0, 1.0, 2.0)), Vector((0.0, 0.0, 1.0))
    mins = [1e9, 1e9, 1e9]
    maxs = [-1e9, -1e9, -1e9]
    for o in target_objs:
        try:
            bmin, bmax = _world_bbox(o)
            for i in range(3):
                if bmin[i] < mins[i]: mins[i] = bmin[i]
                if bmax[i] > maxs[i]: maxs[i] = bmax[i]
        except Exception:
            pass
    if mins[0] > 1e8:
        return Vector((-1.0, -1.0, 0.0)), Vector((1.0, 1.0, 2.0)), Vector((0.0, 0.0, 1.0))
    vmin = Vector(mins)
    vmax = Vector(maxs)
    return vmin, vmax, (vmin + vmax) * 0.5


def _v26_aabb_gap(min_a, max_a, min_b, max_b):
    """3D Euclidean separation distance between two AABBs (0.0 if touching/overlapping)."""
    dx = max(0.0, max(min_a.x - max_b.x, min_b.x - max_a.x))
    dy = max(0.0, max(min_a.y - max_b.y, min_b.y - max_a.y))
    dz = max(0.0, max(min_a.z - max_b.z, min_b.z - max_a.z))
    return math.sqrt(dx * dx + dy * dy + dz * dz)


def _v26_aabb_overlap(min_a, max_a, min_b, max_b, pad=0.0):
    return (
        (min_a.x - pad) < (max_b.x + pad) and (max_a.x + pad) > (min_b.x - pad)
        and (min_a.y - pad) < (max_b.y + pad) and (max_a.y + pad) > (min_b.y - pad)
        and (min_a.z - pad) < (max_b.z + pad) and (max_a.z + pad) > (min_b.z - pad)
    )


def _v26_cluster_assemblies(objs):
    """Adaptive Contact-Graph Clustering: groups touching/parented meshes into independent machines/buildings!"""
    if not objs:
        return []
    boxes = {}
    sizes = []
    for o in objs:
        try:
            bmin, bmax = _world_bbox(o)
        except Exception:
            bmin = o.location.copy() - Vector((0.2, 0.2, 0.2))
            bmax = o.location.copy() + Vector((0.2, 0.2, 0.2))
        boxes[o.name] = (bmin, bmax)
        sp = bmax - bmin
        sizes.append(max(sp.x, sp.y, sp.z, 0.05))
    # Adaptive contact tolerance scaled to scene object size
    med_sz = sorted(sizes)[len(sizes) // 2] if sizes else 0.5
    tol = max(0.04, min(0.28, med_sz * 0.14))

    adj = {o.name: set() for o in objs}
    name_map = {o.name: o for o in objs}
    for o in objs:
        par = getattr(o, "parent", None)
        if par is not None and par.name in adj:
            adj[o.name].add(par.name)
            adj[par.name].add(o.name)
    n = len(objs)
    for i in range(n):
        oi = objs[i]
        bi_min, bi_max = boxes[oi.name]
        for j in range(i + 1, n):
            oj = objs[j]
            bj_min, bj_max = boxes[oj.name]
            if _v26_aabb_gap(bi_min, bi_max, bj_min, bj_max) <= tol:
                adj[oi.name].add(oj.name)
                adj[oj.name].add(oi.name)

    visited = set()
    clusters = []
    for o in objs:
        if o.name in visited:
            continue
        comp = []
        stack = [o.name]
        visited.add(o.name)
        while stack:
            cur = stack.pop()
            comp.append(name_map[cur])
            for nb in adj[cur]:
                if nb not in visited:
                    visited.add(nb)
                    stack.append(nb)
        clusters.append(comp)
    # Largest assembly cluster first
    clusters.sort(key=lambda c: len(c), reverse=True)
    return clusters


def _v26_primary_target_cluster(ctx):
    """Returns the assembly cluster owning the active/selected object, else the largest hero assembly!"""
    hero = _v24_hero_meshes(ctx, include_trees=True)
    if not hero:
        return []
    clusters = _v26_cluster_assemblies(hero)
    sel = [o for o in getattr(ctx, "selected_objects", ()) if o.type == "MESH" and not _v24_is_ground_plane(o) and not o.name.startswith("__BF_")]
    if not sel and ctx.active_object and ctx.active_object.type == "MESH" and not _v24_is_ground_plane(ctx.active_object):
        sel = [ctx.active_object]
    if sel:
        sel_names = {o.name for o in sel}
        picked = []
        for cl in clusters:
            if any(o.name in sel_names for o in cl):
                picked.extend(cl)
        if picked:
            return picked
    return clusters[0] if clusters else hero


# ==============================================================================
# 1. COLLISION-AWARE SPATIAL AUTO-REFLOW EXPLODE (NEVER HITS OTHER MACHINES!)
# ==============================================================================
def _v23_explode(ctx, factor=1.35, force_all=False, scope=None):
    _v18_ensure_object_mode(ctx)
    all_hero = _v24_hero_meshes(ctx, include_trees=True)
    if len(all_hero) < 2:
        return False, "Need 2+ parts to explode"

    # Reset existing explode first so repeated calls always compute clean non-drifting positions!
    if _V23_EXPLODE_ORIG:
        _v23_reset_explode(ctx)

    clusters = _v26_cluster_assemblies(all_hero)
    sel_objs = [o for o in getattr(ctx, "selected_objects", ()) if o.type == "MESH" and not _v24_is_ground_plane(o) and not o.name.startswith("__BF_")]
    if not sel_objs and ctx.active_object and ctx.active_object.type == "MESH" and not _v24_is_ground_plane(ctx.active_object):
        sel_objs = [ctx.active_object]

    use_all = bool(force_all) or (str(scope or "").lower() == "all")
    target_clusters = []
    obstacle_clusters = []

    if not use_all and sel_objs:
        sel_names = {o.name for o in sel_objs}
        for cl in clusters:
            if any(o.name in sel_names for o in cl):
                target_clusters.append(cl)
            else:
                obstacle_clusters.append(cl)
        # If selected cluster only has 1 isolated object (no parts), fall back to ALL!
        if sum(len(c) for c in target_clusters) < 2:
            target_clusters = list(clusters)
            obstacle_clusters = []
            use_all = True
    else:
        target_clusters = list(clusters)
        obstacle_clusters = []
        use_all = True

    ground_z = _v26_ground_z()
    f = max(0.15, min(5.0, float(factor)))

    # Record original local locations & bounding boxes BEFORE moving anything
    orig_boxes = {}
    for o in all_hero:
        try:
            orig_boxes[o.name] = _world_bbox(o)
        except Exception:
            orig_boxes[o.name] = (o.location.copy(), o.location.copy())

    obstacle_aabbs = []
    for ocl in obstacle_clusters:
        omin, omax, _ = _v23_scene_bounds(ocl)
        obstacle_aabbs.append((omin, omax))

    # If exploding 2+ clusters simultaneously, compute inter-cluster separation shift first!
    cluster_shifts = {}
    if len(target_clusters) >= 2:
        g_min, g_max, g_center = _v23_scene_bounds([o for cl in target_clusters for o in cl])
        for ci, cl in enumerate(target_clusters):
            cmin, cmax, ccent = _v23_scene_bounds(cl)
            cspan = cmax - cmin
            dvec = Vector((ccent.x - g_center.x, ccent.y - g_center.y, 0.0))
            dlen = math.hypot(dvec.x, dvec.y)
            if dlen < 1e-3:
                ang = (2.0 * math.pi * ci) / float(len(target_clusters))
                dvec = Vector((math.cos(ang), math.sin(ang), 0.0))
            else:
                dvec = Vector((dvec.x / dlen, dvec.y / dlen, 0.0))
            shift_dist = max(cspan.x, cspan.y) * 0.45 * min(1.5, f)
            cluster_shifts[ci] = Vector((dvec.x * shift_dist, dvec.y * shift_dist, 0.0))
    else:
        cluster_shifts[0] = Vector((0.0, 0.0, 0.0))

    placed_boxes = list(obstacle_aabbs)
    moved_count = 0

    for ci, cl in enumerate(target_clusters):
        cmin, cmax, ccent = _v23_scene_bounds(cl)
        cspan = cmax - cmin
        c_shift = cluster_shifts.get(ci, Vector((0.0, 0.0, 0.0)))
        pad = max(0.03, min(0.22, max(cspan.x, cspan.y, cspan.z) * 0.025))

        for idx, o in enumerate(cl):
            _V23_EXPLODE_ORIG[o.name] = (float(o.location.x), float(o.location.y), float(o.location.z))
            bmin, bmax = orig_boxes[o.name]
            pcent = (bmin + bmax) * 0.5
            pspan = bmax - bmin
            ox, oy, oz = _V23_EXPLODE_ORIG[o.name]

            par = getattr(o, "parent", None)
            if par is not None and par.type == "MESH" and par in cl:
                # Child mesh (e.g. Tree_Canopy under Tree_Trunk): lift cleanly upward in local Z!
                lift = max(0.35, float(getattr(par.dimensions, "z", 1.0)) * 0.42) * f
                o.location = Vector((ox, oy, oz + lift))
                moved_count += 1
                continue

            dx = (pcent.x - ccent.x) * (0.55 * f) + c_shift.x
            dy = (pcent.y - ccent.y) * (0.55 * f) + c_shift.y
            # Explode upward & outward only (NEVER negative Z below ground!)
            dz = max(0.0, (pcent.z - cmin.z) * (0.42 * f)) + (0.06 * (idx % 4) if abs(dx) < 0.05 and abs(dy) < 0.05 else 0.0)

            # Spatial Auto-Reflow Collision Avoidance against EVERY obstacle machine & already-placed part!
            cand = Vector((dx, dy, dz))
            for _step in range(8):
                test_min = Vector((bmin.x + cand.x, bmin.y + cand.y, bmin.z + cand.z))
                test_max = Vector((bmax.x + cand.x, bmax.y + cand.y, bmax.z + cand.z))
                # Never sink below ground plane!
                if test_min.z < ground_z:
                    lift_g = (ground_z - test_min.z) + 0.01
                    cand.z += lift_g
                    test_min.z += lift_g
                    test_max.z += lift_g

                hit_obs = None
                for obs_min, obs_max in obstacle_aabbs:
                    if _v26_aabb_overlap(test_min, test_max, obs_min, obs_max, pad=pad):
                        hit_obs = (obs_min, obs_max)
                        break
                if hit_obs is not None:
                    # Stop short before hitting neighboring machine, or deflect away & upward!
                    obs_c = (hit_obs[0] + hit_obs[1]) * 0.5
                    away_x = pcent.x - obs_c.x
                    away_y = pcent.y - obs_c.y
                    al = max(1e-4, math.hypot(away_x, away_y))
                    cand.x = cand.x * 0.45 + (away_x / al) * (pad * 2.5)
                    cand.y = cand.y * 0.45 + (away_y / al) * (pad * 2.5)
                    cand.z += max(0.15, pspan.z * 0.35)
                    continue

                # Also avoid overlapping previously placed exploded parts from OTHER clusters
                hit_other = False
                for pmin, pmax in placed_boxes[len(obstacle_aabbs):]:
                    if _v26_aabb_overlap(test_min, test_max, pmin, pmax, pad=pad * 0.5):
                        cand.z += max(0.08, pspan.z * 0.25)
                        hit_other = True
                        break
                if not hit_other:
                    break

            # Final ground floor clamp
            if (bmin.z + cand.z) < ground_z:
                cand.z += (ground_z - (bmin.z + cand.z))

            o.location = Vector((ox + cand.x, oy + cand.y, oz + cand.z))
            placed_boxes.append((
                Vector((bmin.x + cand.x, bmin.y + cand.y, bmin.z + cand.z)),
                Vector((bmax.x + cand.x, bmax.y + cand.y, bmax.z + cand.z)),
            ))
            moved_count += 1

    ctx.view_layer.update()
    _push_undo("Adaptive Explode")
    _v23_export_parts_report(ctx)
    _v26_emit_active_part(ctx, haptic="click", force=True)
    scope_lbl = "All" if use_all else f"Selected ({len(target_clusters)} group)"
    return True, f"Exploded {scope_lbl} ({moved_count} parts, safe clearance)"


def _v23_reset_explode(ctx):
    if not _V23_EXPLODE_ORIG:
        return True, "Parts Already Assembled"
    _v18_ensure_object_mode(ctx)
    restored = 0
    for name, loc in list(_V23_EXPLODE_ORIG.items()):
        o = bpy.data.objects.get(name)
        if o is not None:
            o.location = Vector(loc)
            restored += 1
    _V23_EXPLODE_ORIG.clear()
    ctx.view_layer.update()
    _push_undo("Assemble Parts")
    _v26_emit_active_part(ctx, haptic="click", force=True)
    return True, f"Assembled ({restored} parts)"


# ==============================================================================
# 2. UNIFIED ACTIVE PART INSPECTOR + LIVE MOVE / ROTATE / RESIZE + HAPTIC COLLISION
# ==============================================================================
def _v26_emit_active_part(ctx, haptic="none", force=False):
    global _V26_LAST_ACTIVE_SIG
    obj = getattr(ctx, "active_object", None)
    if obj is None or obj.type != "MESH" or obj.name.startswith("__BF_"):
        if force or _V26_LAST_ACTIVE_SIG != "":
            _V26_LAST_ACTIVE_SIG = ""
            try:
                with open(_tmp_file("bf_active_part.json"), "w", encoding="utf-8") as f:
                    json.dump({"has_part": False, "exploded": bool(_V23_EXPLODE_ORIG), "haptic": haptic}, f)
            except Exception:
                pass
        return
    try:
        w_mm = round(abs(float(obj.dimensions.x)) * 1000.0, 1)
        d_mm = round(abs(float(obj.dimensions.y)) * 1000.0, 1)
        h_mm = round(abs(float(obj.dimensions.z)) * 1000.0, 1)
        lx = round(float(obj.location.x), 3)
        ly = round(float(obj.location.y), 3)
        lz = round(float(obj.location.z), 3)
        rx = round(math.degrees(float(obj.rotation_euler[0])), 1)
        ry = round(math.degrees(float(obj.rotation_euler[1])), 1)
        rz = round(math.degrees(float(obj.rotation_euler[2])), 1)
    except Exception:
        w_mm = d_mm = h_mm = lx = ly = lz = rx = ry = rz = 0.0
    mat_name = "None"
    try:
        if hasattr(obj.data, "materials") and len(obj.data.materials) > 0 and obj.data.materials[0] is not None:
            mat_name = obj.data.materials[0].name.replace("BF_PBR_", "").replace("BF_", "")
    except Exception:
        pass
    sig = f"{obj.name}|{w_mm}|{d_mm}|{h_mm}|{lx}|{ly}|{lz}|{rx}|{ry}|{rz}|{bool(_V23_EXPLODE_ORIG)}|{bool(_V24_ISOLATE_HIDDEN)}|{_HIGHLIGHT_STATE.get('obj_name') == obj.name}"
    if not force and haptic == "none" and sig == _V26_LAST_ACTIVE_SIG:
        return
    _V26_LAST_ACTIVE_SIG = sig
    payload = {
        "has_part": True,
        "name": obj.name,
        "w_mm": w_mm, "d_mm": d_mm, "h_mm": h_mm,
        "x_m": lx, "y_m": ly, "z_m": lz,
        "rx_deg": rx, "ry_deg": ry, "rz_deg": rz,
        "material": mat_name,
        "exploded": bool(_V23_EXPLODE_ORIG),
        "isolated": bool(_V24_ISOLATE_HIDDEN),
        "highlighted": (_HIGHLIGHT_STATE.get("obj_name") == obj.name),
        "haptic": haptic,
    }
    try:
        with open(_tmp_file("bf_active_part.json"), "w", encoding="utf-8") as f:
            json.dump(payload, f, ensure_ascii=False)
    except Exception:
        pass


def _v26_check_part_collision_haptic(target):
    """Returns 'bump' if overlapping a sibling mesh, 'click' if kissing cleanly, else 'none'."""
    try:
        tmin, tmax = _world_bbox(target)
    except Exception:
        return "none"
    haptic = "none"
    for o in _v24_hero_meshes(include_trees=True):
        if o == target or getattr(o, "hide_viewport", False):
            continue
        try:
            omin, omax = _world_bbox(o)
        except Exception:
            continue
        if _v26_aabb_overlap(tmin, tmax, omin, omax, pad=-0.005):
            return "bump"
        if _v26_aabb_gap(tmin, tmax, omin, omax) <= 0.025:
            haptic = "click"
    return haptic


def _v26_move_part(ctx, obj_name, dx, dy, dz):
    _v18_ensure_object_mode(ctx)
    target = bpy.data.objects.get(obj_name) or ctx.active_object
    if target is None or target.type != "MESH":
        return False, "No part to move"
    target.location = Vector((
        float(target.location.x) + float(dx),
        float(target.location.y) + float(dy),
        float(target.location.z) + float(dz),
    ))
    ctx.view_layer.update()
    hap = _v26_check_part_collision_haptic(target)
    if _HIGHLIGHT_STATE.get("obj_name") == target.name:
        _v25_spawn_pointer_arrow(ctx, target)
    _push_undo(f"Move {target.name}")
    _v26_emit_active_part(ctx, haptic=hap, force=True)
    col_note = " (Touch!)" if hap == "click" else (" (Clip!)" if hap == "bump" else "")
    return True, f"Moved {target.name}{col_note}"


def _v26_rotate_part(ctx, obj_name, rx_deg, ry_deg, rz_deg):
    _v18_ensure_object_mode(ctx)
    target = bpy.data.objects.get(obj_name) or ctx.active_object
    if target is None or target.type != "MESH":
        return False, "No part to rotate"
    target.rotation_euler = Euler((
        float(target.rotation_euler[0]) + math.radians(float(rx_deg)),
        float(target.rotation_euler[1]) + math.radians(float(ry_deg)),
        float(target.rotation_euler[2]) + math.radians(float(rz_deg)),
    ), "XYZ")
    ctx.view_layer.update()
    hap = _v26_check_part_collision_haptic(target)
    if _HIGHLIGHT_STATE.get("obj_name") == target.name:
        _v25_spawn_pointer_arrow(ctx, target)
    _push_undo(f"Rotate {target.name}")
    _v26_emit_active_part(ctx, haptic=hap, force=True)
    return True, f"Rotated {target.name}"


# ==============================================================================
# 3. ADAPTIVE FLOOR PLAN (Z-HISTOGRAM CAVITY DETECTOR) + SECTION CUT + CLEAR GLASS
# ==============================================================================
def _v23_reset_section(ctx):
    _v18_ensure_object_mode(ctx)
    removed = 0
    for o in _v23_scene_meshes():
        for m in list(o.modifiers):
            if m.name == "BF_SectionCut":
                o.modifiers.remove(m)
                removed += 1
    cutter = bpy.data.objects.get("__BF_Section_Box__")
    if cutter is not None:
        cm = cutter.data
        bpy.data.objects.remove(cutter, do_unlink=True)
        if cm and getattr(cm, "users", 1) == 0 and isinstance(cm, bpy.types.Mesh):
            try:
                bpy.data.meshes.remove(cm)
            except Exception:
                pass
    _V23_SECTION_STATE["axis"] = ""
    _V23_SECTION_STATE["flip"] = False
    ctx.view_layer.update()
    return True, f"Section Cleared ({removed})"


def _v26_adaptive_floor_cut_z(meshes):
    """ZERO-HARDCODE Z-Histogram Cavity Analyzer: finds true window/interior cut level for ANY building or object!"""
    vmin, vmax, _ = _v23_scene_bounds(meshes)
    span_z = max(0.05, float(vmax.z - vmin.z))

    # Detect horizontal slabs (wide & flat) vs vertical walls/columns
    slabs = []
    walls = []
    for o in meshes:
        try:
            bmin, bmax = _world_bbox(o)
            dx, dy, dz = float(bmax.x - bmin.x), float(bmax.y - bmin.y), float(bmax.z - bmin.z)
            area_xy = dx * dy
            if dz > 0.01 and max(dx, dy) > dz * 3.5 and area_xy > 0.5:
                slabs.append((float(bmin.z), float(bmax.z), area_xy))
            elif dz > 0.5 and dz > min(dx, dy) * 2.2:
                walls.append((float(bmin.z), float(bmax.z)))
        except Exception:
            pass

    if walls:
        total_xy = max(0.5, float(vmax.x - vmin.x) * float(vmax.y - vmin.y))
        base_z = sorted(w[0] for w in walls)[len(walls) // 4]
        wall_heights = sorted(max(0.2, w[1] - w[0]) for w in walls)
        med_wall_h = wall_heights[len(wall_heights) // 2]
        # True roof/ceiling slabs span >=28% of building footprint AND sit above 55% of wall height (ignores indoor tabletops!)
        roof_slabs = [
            s for s in slabs
            if s[2] >= total_xy * 0.28 and s[0] >= base_z + med_wall_h * 0.55
        ]
        if roof_slabs:
            roof_slabs.sort(key=lambda s: s[0])
            ceiling_z = roof_slabs[0][0]
            return base_z + 0.46 * (ceiling_z - base_z)
        return base_z + 0.48 * med_wall_h

    # Non-building object (e.g. machine, furniture): slice cleanly at 50% of its vertical span
    return float(vmin.z) + span_z * 0.50


def _v23_apply_section(ctx, axis="X", flip=False, adaptive_floor=False):
    _v18_ensure_object_mode(ctx)
    meshes = _v26_primary_target_cluster(ctx)
    if not meshes:
        meshes = _v24_hero_meshes(ctx, include_trees=False)
    if not meshes:
        return False, "No 3D meshes to section"
    ax = str(axis or "X").upper()
    if ax not in ("X", "Y", "Z"):
        ax = "X"
    _v23_reset_section(ctx)
    vmin, vmax, center = _v23_scene_bounds(meshes)
    span = vmax - vmin
    big = max(span.x, span.y, span.z, 1.0) * 3.0
    sign = -1.0 if flip else 1.0
    box_loc = Vector((center.x, center.y, center.z))
    cut_z_info = ""
    if ax == "X":
        box_loc.x = center.x + sign * (big * 0.5)
    elif ax == "Y":
        box_loc.y = center.y + sign * (big * 0.5)
    else:
        cut_z = _v26_adaptive_floor_cut_z(meshes) if adaptive_floor else (float(vmin.z) + float(span.z) * 0.50)
        box_loc.z = cut_z + sign * (big * 0.5)
        cut_z_info = f" @ Z={cut_z:.2f}m"

    bm = bmesh.new()
    bmesh.ops.create_cube(bm, size=big)
    mesh = bpy.data.meshes.new("__BF_Section_Box___Mesh")
    bm.normal_update()
    bm.to_mesh(mesh)
    bm.free()
    cutter = bpy.data.objects.new("__BF_Section_Box__", mesh)
    cutter.location = box_loc
    try:
        cutter.display_type = "WIRE"
        cutter.hide_viewport = True
        cutter.hide_render = True
    except Exception:
        pass
    ctx.collection.objects.link(cutter)

    applied = 0
    for o in meshes:
        try:
            mod = o.modifiers.new(name="BF_SectionCut", type="BOOLEAN")
            mod.operation = "DIFFERENCE"
            mod.object = cutter
            try:
                mod.solver = "FAST"
            except Exception:
                pass
            applied += 1
        except Exception:
            pass
    _V23_SECTION_STATE["axis"] = ax
    _V23_SECTION_STATE["flip"] = bool(flip)
    ctx.view_layer.update()
    side_lbl = "Flipped" if flip else "Half"
    return True, f"Section {ax}{cut_z_info} ({side_lbl}, {applied} parts)"


def _v26_cycle_transparent(ctx, area):
    """Adaptive 3-state Transparent Glass X-Ray: OFF -> 50% X-Ray -> Adaptive Crystal Glass (density-tuned alpha)!"""
    global _V26_XRAY_LEVEL
    if not (area and getattr(area, "spaces", None) and area.spaces.active):
        return False, "No 3D View"
    sh = area.spaces.active.shading
    _V26_XRAY_LEVEL = (_V26_XRAY_LEVEL + 1) % 3
    if _V26_XRAY_LEVEL == 0:
        sh.show_xray = False
        try: sh.xray_alpha = 0.5
        except Exception: pass
        try: sh.show_backface_culling = False
        except Exception: pass
        return True, "Transparent: OFF"
    if _V26_XRAY_LEVEL == 1:
        sh.show_xray = True
        try: sh.xray_alpha = 0.45
        except Exception: pass
        try: sh.show_backface_culling = False
        except Exception: pass
        return True, "X-Ray: Soft (45%)"
    # Level 2: Adaptive Clear Glass — lowers alpha automatically for denser multi-wall scenes!
    n_meshes = len(_v24_hero_meshes(ctx, include_trees=False))
    glass_alpha = max(0.12, min(0.24, 0.25 - n_meshes * 0.003))
    sh.show_xray = True
    try: sh.xray_alpha = glass_alpha
    except Exception: pass
    try: sh.show_backface_culling = True
    except Exception: pass
    return True, f"Clear Glass X-Ray ({int(round(glass_alpha * 100))}%)"


def _v23_export_parts_report(ctx):
    meshes = _v23_scene_meshes()
    hero = _v24_hero_meshes(ctx, include_trees=False)
    vmin, vmax, _ = _v23_scene_bounds(hero)
    span = vmax - vmin if hero else Vector((0.0, 0.0, 0.0))
    parts = []
    for o in meshes:
        try:
            dx = abs(float(o.dimensions.x))
            dy = abs(float(o.dimensions.y))
            dz = abs(float(o.dimensions.z))
        except Exception:
            dx, dy, dz = 0.0, 0.0, 0.0
        mat_name = "None"
        try:
            if hasattr(o.data, "materials") and len(o.data.materials) > 0 and o.data.materials[0] is not None:
                mat_name = o.data.materials[0].name.replace("BF_PBR_", "").replace("BF_", "")
        except Exception:
            pass
        n_faces = len(getattr(o.data, "polygons", ()))
        parts.append({
            "name": o.name,
            "w_mm": round(dx * 1000.0, 1),
            "d_mm": round(dy * 1000.0, 1),
            "h_mm": round(dz * 1000.0, 1),
            "faces": int(n_faces),
            "material": mat_name,
        })
    report = {
        "total_parts": len(parts),
        "scene_w_m": round(float(span.x), 2),
        "scene_d_m": round(float(span.y), 2),
        "scene_h_m": round(float(span.z), 2),
        "exploded": bool(_V23_EXPLODE_ORIG),
        "parts": parts,
    }
    try:
        with open(_tmp_file("bf_parts_report.json"), "w", encoding="utf-8") as f:
            json.dump(report, f, ensure_ascii=False)
    except Exception:
        return False, "Parts report write failed"
    return True, f"Parts List ({len(parts)} parts)"


def _v24_unisolate_all(ctx, area=None):
    restored = 0
    for name in list(_V24_ISOLATE_HIDDEN):
        o = bpy.data.objects.get(name)
        if o is not None:
            try:
                o.hide_viewport = False
                restored += 1
            except Exception:
                pass
    _V24_ISOLATE_HIDDEN.clear()
    if area and getattr(area, "spaces", None) and area.spaces.active:
        if getattr(area.spaces.active, "local_view", None) is not None:
            _invoke_operator("view3d.localview", {}, prefer_exec=True)
    ctx.view_layer.update()
    _v26_emit_active_part(ctx, force=True)
    return True, f"All Parts Shown ({restored})"


def _v24_isolate_object(ctx, area, obj_name):
    if not obj_name:
        return False, "No object name"
    _v18_clear_highlight(area)
    _v24_unisolate_all(ctx, area)
    _v18_ensure_object_mode(ctx)
    target = bpy.data.objects.get(obj_name)
    if target is None:
        for o in bpy.data.objects:
            if o.name.lower() == str(obj_name).lower():
                target = o
                break
    if target is None:
        return False, "Not found: " + str(obj_name)
    for o in _v23_scene_meshes():
        if o != target and not getattr(o, "hide_viewport", False):
            try:
                o.hide_viewport = True
                _V24_ISOLATE_HIDDEN.append(o.name)
            except Exception:
                pass
    try:
        target.hide_viewport = False
    except Exception:
        pass
    _v18_set_active(ctx, target, exclusive=True)
    ctx.view_layer.update()
    _invoke_operator("view3d.view_selected", {}, prefer_exec=True)
    _v26_emit_active_part(ctx, haptic="click", force=True)
    return True, "Isolated: " + target.name


def _v24_resize_part(ctx, obj_name, w_mm, d_mm, h_mm):
    _v18_ensure_object_mode(ctx)
    target = bpy.data.objects.get(obj_name)
    if target is None:
        for o in bpy.data.objects:
            if o.name.lower() == str(obj_name).lower():
                target = o
                break
    if target is None:
        return False, "Part not found"
    try:
        nw = max(0.002, float(w_mm) / 1000.0)
        nd = max(0.002, float(d_mm) / 1000.0)
        nh = max(0.002, float(h_mm) / 1000.0)
        target.dimensions = (nw, nd, nh)
        ctx.view_layer.update()
        if _HIGHLIGHT_STATE.get("obj_name") == target.name:
            _v25_spawn_pointer_arrow(ctx, target)
        _push_undo(f"Resize {target.name}")
        _v23_export_parts_report(ctx)
        _v26_emit_active_part(ctx, haptic="click", force=True)
        return True, f"{target.name}: {round(w_mm)}x{round(d_mm)}x{round(h_mm)}mm"
    except Exception as exc:
        return False, f"Resize err: {exc}"


# ==============================================================================
# 4. PERSISTENT NATIVE BUILD STEP PLAYER (SEPARATE PAUSE & REPLAY + THROTTLED HUD)
# ==============================================================================
def _v24_emit_build_hud(active, step_idx, total, obj, speed, paused, done, elapsed_sec, force=False):
    bp = _V23_BUILD_PLAYER
    sec_i = max(0, int(elapsed_sec))
    name = obj.name if obj is not None else ""
    sig = f"{active}|{step_idx}|{total}|{name}|{speed}|{paused}|{done}|{sec_i}"
    if not force and sig == bp.get("last_hud_sig", ""):
        return
    bp["last_hud_sig"] = sig
    w_mm = d_mm = h_mm = 0.0
    mat_name = "None"
    if obj is not None:
        try:
            w_mm = round(abs(float(obj.dimensions.x)) * 1000.0, 1)
            d_mm = round(abs(float(obj.dimensions.y)) * 1000.0, 1)
            h_mm = round(abs(float(obj.dimensions.z)) * 1000.0, 1)
        except Exception:
            pass
        try:
            if hasattr(obj.data, "materials") and len(obj.data.materials) > 0 and obj.data.materials[0] is not None:
                mat_name = obj.data.materials[0].name.replace("BF_PBR_", "").replace("BF_", "")
        except Exception:
            pass
    payload = {
        "active": bool(active),
        "step": int(step_idx),
        "total": int(total),
        "name": name,
        "w_mm": w_mm, "d_mm": d_mm, "h_mm": h_mm,
        "material": mat_name,
        "speed": float(speed),
        "paused": bool(paused),
        "done": bool(done),
        "elapsed": f"{sec_i // 60:02d}:{sec_i % 60:02d}",
    }
    try:
        with open(_tmp_file("bf_build_hud.json"), "w", encoding="utf-8") as f:
            json.dump(payload, f, ensure_ascii=False)
    except Exception:
        pass


def _v23_build_player_tick():
    bp = _V23_BUILD_PLAYER
    if not bp["active"]:
        return None
    names = bp["names"]
    total = len(names)
    if total == 0:
        bp["active"] = False
        return None
    if bp["paused"] or bp["done"]:
        return 0.16

    fpp = bp["frames_per_part"]
    max_frame = float(total * fpp + 2)
    step_advance = max(0.5, 2.0 * float(bp["speed"]))
    bp["cur_frame"] = min(max_frame, float(bp["cur_frame"]) + step_advance)
    f_int = int(round(bp["cur_frame"]))
    try:
        bpy.context.scene.frame_set(f_int)
    except Exception:
        pass

    cur_idx = min(total, max(1, (f_int - 1) // fpp + 1))
    bp["index"] = cur_idx
    cur_obj = bpy.data.objects.get(names[cur_idx - 1])
    elapsed = max(0.0, time.monotonic() - bp["t0"])

    if bp["cur_frame"] >= max_frame:
        bp["paused"] = True
        bp["done"] = True
        _v24_emit_build_hud(True, total, total, cur_obj, bp["speed"], True, True, elapsed, force=True)
        _write_status(f"OK|Build Done ({total} parts) — Tap REPLAY or EXIT")
        return 0.20

    _v24_emit_build_hud(True, cur_idx, total, cur_obj, bp["speed"], False, False, elapsed, force=False)
    return 0.08


def _v23_start_build_player(ctx):
    _v18_ensure_object_mode(ctx)
    _v23_stop_build_player(ctx)
    meshes = _v23_scene_meshes()
    if not meshes:
        return False, "No parts to replay"
    names = [o.name for o in meshes]
    fpp = 16 if len(names) <= 40 else (8 if len(names) <= 150 else 3)

    for idx, o in enumerate(meshes):
        try:
            o.hide_viewport = False
            mod = o.modifiers.new(name="BF_BuildAnim", type="BUILD")
            mod.frame_start = float(idx * fpp + 1)
            mod.frame_duration = float(fpp)
        except Exception:
            pass

    orig_f = getattr(ctx.scene, "frame_current", 1)
    try:
        ctx.scene.frame_set(1)
    except Exception:
        pass

    bp = _V23_BUILD_PLAYER
    bp["names"] = names
    bp["index"] = 1
    bp["frames_per_part"] = fpp
    bp["orig_frame"] = orig_f
    bp["cur_frame"] = 1.0
    bp["paused"] = False
    bp["done"] = False
    bp["t0"] = time.monotonic()
    bp["active"] = True
    bp["last_hud_sig"] = ""

    _v24_emit_build_hud(True, 1, len(names), meshes[0], bp["speed"], False, False, 0.0, force=True)
    try:
        if bpy.app.timers.is_registered(_v23_build_player_tick):
            bpy.app.timers.unregister(_v23_build_player_tick)
        bpy.app.timers.register(_v23_build_player_tick, first_interval=0.10, persistent=False)
    except Exception:
        _v23_stop_build_player(ctx)
        return True, f"Build Ready ({len(names)} parts)"
    return True, f"Build Player ({len(names)} parts)"


def _v23_stop_build_player(ctx):
    bp = _V23_BUILD_PLAYER
    was_active = bp["active"]
    bp["active"] = False
    bp["paused"] = False
    bp["done"] = False
    try:
        if bpy.app.timers.is_registered(_v23_build_player_tick):
            bpy.app.timers.unregister(_v23_build_player_tick)
    except Exception:
        pass
    cleaned = 0
    for o in _v23_scene_meshes():
        for m in list(o.modifiers):
            if m.name == "BF_BuildAnim":
                o.modifiers.remove(m)
                cleaned += 1
        try:
            o.hide_viewport = False
        except Exception:
            pass
    if was_active:
        try:
            ctx.scene.frame_set(bp.get("orig_frame", 1))
        except Exception:
            pass
        _v24_emit_build_hud(False, len(bp["names"]), len(bp["names"]), None, bp["speed"], False, False, 0.0, force=True)
    return True, f"Build Player Exited ({cleaned})"


def _v24_build_player_control(ctx, action, speed=None):
    bp = _V23_BUILD_PLAYER
    act = str(action or "").lower().strip()
    if act == "start":
        if speed is not None:
            bp["speed"] = max(0.25, min(4.0, float(speed)))
        return _v23_start_build_player(ctx)
    if act == "stop":
        return _v23_stop_build_player(ctx)
    if not bp["active"]:
        return _v23_start_build_player(ctx)
    if act == "replay":
        bp["cur_frame"] = 1.0
        bp["index"] = 1
        bp["paused"] = False
        bp["done"] = False
        bp["t0"] = time.monotonic()
        try:
            ctx.scene.frame_set(1)
        except Exception:
            pass
    elif act == "pause_toggle":
        # STRICT FIX: Pause NEVER restarts! If at end, stays paused until user taps REPLAY!
        if not bp["done"]:
            bp["paused"] = not bp["paused"]
        else:
            bp["paused"] = True
    elif act == "speed" and speed is not None:
        bp["speed"] = max(0.25, min(4.0, float(speed)))
    elif act in ("prev", "next"):
        fpp = bp["frames_per_part"]
        total = len(bp["names"])
        delta = -1 if act == "prev" else 1
        new_idx = max(1, min(total, bp["index"] + delta))
        bp["index"] = new_idx
        bp["cur_frame"] = float(new_idx * fpp)
        bp["paused"] = True
        bp["done"] = (new_idx >= total)
        try:
            ctx.scene.frame_set(int(bp["cur_frame"]))
        except Exception:
            pass
    names = bp["names"]
    cur_obj = bpy.data.objects.get(names[bp["index"] - 1]) if (names and 1 <= bp["index"] <= len(names)) else None
    elapsed = max(0.0, time.monotonic() - bp["t0"])
    _v24_emit_build_hud(True, bp["index"], len(names), cur_obj, bp["speed"], bp["paused"], bp["done"], elapsed, force=True)
    return True, f"Build {act.title()} ({bp['speed']:g}x)"


# ==============================================================================
# 5. ADAPTIVE MECHANICAL HINGES (Z-SWING DOORS / X-FLAPS / Y-LEGS + SCOPE!)
# ==============================================================================
def _v26_classify_hinge_kind(o, override_kind="auto"):
    ov = str(override_kind or "auto").lower().strip()
    if ov in ("door", "flap", "leg"):
        return ov
    low = o.name.lower()
    if any(k in low for k in ("door", "gate")):
        return "door"
    if any(k in low for k in ("window", "flap", "lid", "screen", "hood", "hatch")):
        return "flap"
    if any(k in low for k in ("leg", "foot", "stand")):
        return "leg"
    # Pure geometry classification (when part has generic name like Cube.004!)
    try:
        dx, dy, dz = abs(float(o.dimensions.x)), abs(float(o.dimensions.y)), abs(float(o.dimensions.z))
        thin = min(dx, dy)
        wide = max(dx, dy)
        if thin < wide * 0.25 and dz > wide * 0.85:
            return "door" if dz > wide * 1.35 else "flap"
        if dz > wide * 1.65:
            return "leg"
    except Exception:
        pass
    return "flap"


def _v25_setup_auto_hinges(ctx, scope="all", kind_override="auto", force_rebuild=False):
    _v18_ensure_object_mode(ctx)
    hs = _V25_HINGE_STATE
    if not force_rebuild and hs["scope"] == scope and hs["kind"] == kind_override:
        valid_existing = [p for p in hs["pivots"] if bpy.data.objects.get(p["pivot_name"]) and bpy.data.objects.get(p["part_name"])]
        if valid_existing:
            hs["pivots"] = valid_existing
            return valid_existing

    # Cleanly unparent old pivots before rebuilding with new scope/kind
    _v25_reset_hinges(ctx, unlink_pivots=True)

    hero = _v24_hero_meshes(ctx, include_trees=False)
    if not hero:
        return []
    _, _, center = _v23_scene_bounds(hero)

    candidates = []
    if str(scope).lower() == "selected":
        sel = [o for o in getattr(ctx, "selected_objects", ()) if o.type == "MESH" and not _v24_is_ground_plane(o) and not o.name.startswith("__BF_")]
        if not sel and ctx.active_object and ctx.active_object.type == "MESH" and not _v24_is_ground_plane(ctx.active_object):
            sel = [ctx.active_object]
        candidates = sel
    else:
        for o in hero:
            low = o.name.lower()
            if any(k in low for k in ("door", "gate", "flap", "window", "lid", "screen", "leg", "foot", "stand")):
                candidates.append(o)
        if not candidates:
            for o in hero:
                try:
                    if o.dimensions.z > max(o.dimensions.x, o.dimensions.y) * 1.7:
                        candidates.append(o)
                except Exception:
                    pass

    pivots = []
    for o in candidates:
        hkind = _v26_classify_hinge_kind(o, kind_override)
        bmin, bmax = _world_bbox(o)
        ocx = (bmin.x + bmax.x) * 0.5
        ocy = (bmin.y + bmax.y) * 0.5
        ocz = (bmin.z + bmax.z) * 0.5
        is_left = ("left" in o.name.lower()) or (ocx < center.x)

        if hkind == "door":
            # REAL DOOR: Vertical Z-axis hinge on the outer side edge!
            edge_x = bmin.x if is_left else bmax.x
            piv_loc = Vector((edge_x, ocy, ocz))
            axis_idx = 2  # Z-axis vertical door swing!
            fold_deg = -95.0 if is_left else 95.0
        elif hkind == "flap":
            # WINDOW FLAP / LID / LAPTOP SCREEN: X-axis tilt around top/bottom horizontal edge!
            is_screen = ("screen" in o.name.lower() or "lid" in o.name.lower())
            piv_loc = Vector((ocx, ocy, bmin.z if is_screen else bmax.z))
            axis_idx = 0
            fold_deg = -75.0 if is_screen else 75.0
        else:
            # TABLE LEG: Y-axis fold inward underneath tabletop!
            piv_loc = Vector((ocx, ocy, bmax.z))
            axis_idx = 1
            fold_deg = -88.0 if is_left else 88.0

        piv_name = f"__BF_Hinge_{o.name}"
        piv = bpy.data.objects.get(piv_name)
        if piv is None:
            piv = bpy.data.objects.new(piv_name, None)
            try:
                piv.empty_display_type = "ARROWS"
                piv.empty_display_size = 0.08
            except Exception:
                pass
            ctx.collection.objects.link(piv)
        piv.location = piv_loc
        piv.rotation_euler = Euler((0.0, 0.0, 0.0), "XYZ")

        try:
            if o.parent != piv:
                orig_loc = o.location.copy()
                o.parent = piv
                o.location = Vector((orig_loc.x - piv_loc.x, orig_loc.y - piv_loc.y, orig_loc.z - piv_loc.z))
        except Exception:
            pass

        try:
            c_lim = next((c for c in getattr(piv, "constraints", ()) if c.name == "BF_HingeLimit"), None)
            if c_lim is None and hasattr(piv, "constraints"):
                c_lim = piv.constraints.new(type="LIMIT_ROTATION")
                c_lim.name = "BF_HingeLimit"
            if c_lim is not None:
                c_lim.owner_space = "LOCAL"
                c_lim.use_limit_x = True
                c_lim.use_limit_y = True
                c_lim.use_limit_z = True
                lo = min(0.0, math.radians(fold_deg))
                hi = max(0.0, math.radians(fold_deg))
                c_lim.min_x = lo if axis_idx == 0 else 0.0
                c_lim.max_x = hi if axis_idx == 0 else 0.0
                c_lim.min_y = lo if axis_idx == 1 else 0.0
                c_lim.max_y = hi if axis_idx == 1 else 0.0
                c_lim.min_z = lo if axis_idx == 2 else 0.0
                c_lim.max_z = hi if axis_idx == 2 else 0.0
        except Exception:
            pass

        pivots.append({
            "pivot_name": piv_name,
            "part_name": o.name,
            "kind": hkind,
            "axis_idx": axis_idx,
            "fold_rad": math.radians(fold_deg),
            "cur_rad": 0.0,
            "target_rad": 0.0,
        })

    hs["pivots"] = pivots
    hs["scope"] = scope
    hs["kind"] = kind_override
    ctx.view_layer.update()
    return pivots


def _v25_fold_anim_tick():
    hs = _V25_HINGE_STATE
    if not hs["animating"]:
        return None
    still_moving = False
    for p in hs["pivots"]:
        piv = bpy.data.objects.get(p["pivot_name"])
        if piv is None:
            continue
        cur = float(p["cur_rad"])
        tgt = float(p["target_rad"])
        diff = tgt - cur
        if abs(diff) <= 0.04:
            cur = tgt
        else:
            cur += diff * 0.28
            still_moving = True
        p["cur_rad"] = cur
        rot = [0.0, 0.0, 0.0]
        rot[p["axis_idx"]] = cur
        piv.rotation_euler = Euler(tuple(rot), "XYZ")
    try:
        bpy.context.view_layer.update()
    except Exception:
        pass
    if not still_moving:
        hs["animating"] = False
        hs["folded"] = hs["target_folded"]
        _write_status("OK|" + ("Hinges Opened/Folded ✓" if hs["folded"] else "Hinges Closed/Reset ✓"))
        return None
    return 0.04


def _v25_set_fold(ctx, fold_on=True, fraction=1.0, scope="all", kind="auto"):
    force_rb = (scope != _V25_HINGE_STATE["scope"] or kind != _V25_HINGE_STATE["kind"])
    pivots = _v25_setup_auto_hinges(ctx, scope=scope, kind_override=kind, force_rebuild=force_rb)
    if not pivots:
        return False, "No hinged parts found"
    frac = max(0.0, min(1.0, float(fraction))) if fold_on else 0.0
    for p in pivots:
        p["target_rad"] = p["fold_rad"] * frac
    _V25_HINGE_STATE["target_folded"] = bool(fold_on and frac > 0.05)
    _V25_HINGE_STATE["animating"] = True
    try:
        if bpy.app.timers.is_registered(_v25_fold_anim_tick):
            bpy.app.timers.unregister(_v25_fold_anim_tick)
        bpy.app.timers.register(_v25_fold_anim_tick, first_interval=0.02, persistent=False)
    except Exception:
        for p in pivots:
            piv = bpy.data.objects.get(p["pivot_name"])
            if piv is not None:
                rot = [0.0, 0.0, 0.0]
                rot[p["axis_idx"]] = p["target_rad"]
                piv.rotation_euler = Euler(tuple(rot), "XYZ")
                p["cur_rad"] = p["target_rad"]
        _V25_HINGE_STATE["animating"] = False
        _V25_HINGE_STATE["folded"] = _V25_HINGE_STATE["target_folded"]
    ctx.view_layer.update()
    return True, f"Hinges ({len(pivots)} {kind}): {'Open/Fold' if _V25_HINGE_STATE['target_folded'] else 'Close'}"


def _v25_reset_hinges(ctx, unlink_pivots=False):
    _V25_HINGE_STATE["animating"] = False
    try:
        if bpy.app.timers.is_registered(_v25_fold_anim_tick):
            bpy.app.timers.unregister(_v25_fold_anim_tick)
    except Exception:
        pass
    for p in list(_V25_HINGE_STATE["pivots"]):
        piv = bpy.data.objects.get(p["pivot_name"])
        part = bpy.data.objects.get(p["part_name"])
        if piv is not None:
            piv.rotation_euler = Euler((0.0, 0.0, 0.0), "XYZ")
            p["cur_rad"] = 0.0
            p["target_rad"] = 0.0
            if unlink_pivots:
                if part is not None and part.parent == piv:
                    wloc = Vector((piv.location.x + part.location.x, piv.location.y + part.location.y, piv.location.z + part.location.z))
                    part.parent = None
                    part.location = wloc
                try:
                    bpy.data.objects.remove(piv, do_unlink=True)
                except Exception:
                    pass
    if unlink_pivots:
        _V25_HINGE_STATE["pivots"] = []
    _V25_HINGE_STATE["folded"] = False
    _V25_HINGE_STATE["target_folded"] = False
    ctx.view_layer.update()
    return True, "Hinges Reset"


def _v26_hinge_control(ctx, action, scope, kind):
    act = str(action or "toggle").lower().strip()
    sc = str(scope or "all").lower().strip()
    kd = str(kind or "auto").lower().strip()
    if act == "reset":
        return _v25_reset_hinges(ctx, unlink_pivots=True)
    if act == "fold":
        return _v25_set_fold(ctx, fold_on=True, scope=sc, kind=kd)
    if act == "unfold":
        return _v25_set_fold(ctx, fold_on=False, scope=sc, kind=kd)
    return _v25_set_fold(ctx, fold_on=not _V25_HINGE_STATE["folded"], scope=sc, kind=kd)


# ==============================================================================
# 6. ADAPTIVE STRUCTURAL STRESS TEST HEATMAP (AUTO-TARGET + ADAPTIVE LOADS + ARROW!)
# ==============================================================================
def _v25_remove_load_weight():
    for nm in ("__BF_LoadWeight__", "__BF_Stress_Arrow__"):
        obj = bpy.data.objects.get(nm)
        if obj is not None:
            od = obj.data
            try:
                bpy.data.objects.remove(obj, do_unlink=True)
            except Exception:
                pass
            if od and getattr(od, "users", 1) == 0 and isinstance(od, bpy.types.Mesh):
                try:
                    bpy.data.meshes.remove(od)
                except Exception:
                    pass


def _v25_emit_stress_hud(active, obj_name, load_kg, spot, peak_mpa, yield_mpa, sf, status_lbl, presets=None):
    payload = {
        "active": bool(active),
        "obj": str(obj_name or ""),
        "load_kg": round(float(load_kg), 1),
        "spot": str(spot or "center"),
        "peak_mpa": round(float(peak_mpa), 1),
        "yield_mpa": round(float(yield_mpa), 1),
        "safety_factor": round(float(sf), 2),
        "verdict": str(status_lbl or "SAFE"),
        "presets": presets if presets is not None else [20, 50, 100, 250, 500],
    }
    try:
        with open(_tmp_file("bf_stress_hud.json"), "w", encoding="utf-8") as f:
            json.dump(payload, f, ensure_ascii=False)
    except Exception:
        pass


def _v25_clear_stress_test(ctx, area=None):
    _v25_remove_load_weight()
    ss = _V25_STRESS_STATE
    if ss["obj_name"]:
        obj = bpy.data.objects.get(ss["obj_name"])
        orig_mesh = bpy.data.meshes.get(ss["orig_mesh_name"]) if ss["orig_mesh_name"] else None
        if obj is not None and orig_mesh is not None:
            cur_m = obj.data
            obj.data = orig_mesh
            if cur_m and cur_m != orig_mesh and getattr(cur_m, "users", 1) == 0:
                try:
                    bpy.data.meshes.remove(cur_m)
                except Exception:
                    pass
        if obj is not None and ss["orig_mats"] is not None and hasattr(obj.data, "materials"):
            try:
                obj.data.materials.clear()
                for mn in ss["orig_mats"]:
                    obj.data.materials.append(bpy.data.materials.get(mn) if mn else None)
            except Exception:
                pass
    if ss["orig_color_type"] and area and getattr(area, "spaces", None) and area.spaces.active:
        try:
            area.spaces.active.shading.color_type = ss["orig_color_type"]
        except Exception:
            pass
    ss["active"] = False
    ss["obj_name"] = None
    ss["orig_mesh_name"] = None
    ss["orig_mats"] = None
    ss["orig_color_type"] = None
    _v25_emit_stress_hud(False, "", 0.0, "center", 0.0, 35.0, 9.9, "OFF")
    ctx.view_layer.update()
    return True, "Stress Test Cleared"


def _v25_stress_color_ramp(ratio):
    r = max(0.0, min(1.25, float(ratio)))
    if r < 0.25:
        t = r / 0.25
        return (0.04, 0.25 + 0.65 * t, 0.95, 1.0)
    if r < 0.55:
        t = (r - 0.25) / 0.30
        return (0.05 + 0.85 * t, 0.90, 0.95 * (1.0 - t), 1.0)
    if r < 0.90:
        t = (r - 0.55) / 0.35
        return (0.95, 0.90 * (1.0 - t * 0.72), 0.04, 1.0)
    return (1.0, 0.06, 0.04, 1.0)


def _v26_pick_stress_target(ctx):
    """Adaptive target picker: 1) User's selected non-ground mesh, 2) Largest elevated exterior slab (NEVER hidden inside walls!)."""
    ao = getattr(ctx, "active_object", None)
    if ao is not None and ao.type == "MESH" and not _v24_is_ground_plane(ao) and not ao.name.startswith("__BF_") and not ao.name.startswith("Tree_"):
        if getattr(ctx, "selected_objects", ()) and ao in ctx.selected_objects:
            return ao
    hero = _v24_hero_meshes(ctx, include_trees=False)
    if not hero:
        return None
    # Score horizontal load-bearing slabs by (area_xy * elevation) so Roof_Deck_Slab beats hidden indoor tables!
    best_obj = None
    best_score = -1.0
    for o in hero:
        try:
            bmin, bmax = _world_bbox(o)
            dx, dy, dz = float(bmax.x - bmin.x), float(bmax.y - bmin.y), float(bmax.z - bmin.z)
            if dz < max(dx, dy) * 0.45:
                score = (dx * dy) * (0.5 + max(0.0, float(bmax.z)))
                if score > best_score:
                    best_score = score
                    best_obj = o
        except Exception:
            pass
    return best_obj or hero[0]


def _v25_run_stress_test(ctx, area, load_kg=0.0, spot="center"):
    _v18_ensure_object_mode(ctx)
    ss = _V25_STRESS_STATE

    target = bpy.data.objects.get(ss["obj_name"]) if ss["active"] and ss["obj_name"] else _v26_pick_stress_target(ctx)
    if target is None or target.type != "MESH":
        return False, "No load-bearing mesh found"

    if not ss["active"] or ss["obj_name"] != target.name:
        if ss["active"]:
            _v25_clear_stress_test(ctx, area)
        ss["obj_name"] = target.name
        ss["orig_mesh_name"] = target.data.name
        ss["orig_mats"] = [m.name if m else None for m in getattr(target.data, "materials", ())]
        if area and getattr(area, "spaces", None) and area.spaces.active:
            try:
                ss["orig_color_type"] = area.spaces.active.shading.color_type
            except Exception:
                pass

    orig_mesh = bpy.data.meshes.get(ss["orig_mesh_name"]) or target.data
    bmin, bmax = _world_bbox(target)
    span_x = max(0.05, float(bmax.x - bmin.x))
    span_y = max(0.05, float(bmax.y - bmin.y))
    thick_z = max(0.008, float(bmax.z - bmin.z))
    cx = (bmin.x + bmax.x) * 0.5
    cy = (bmin.y + bmax.y) * 0.5

    supports = []
    for o in _v24_hero_meshes(ctx, include_trees=False):
        if o == target:
            continue
        try:
            smin, smax = _world_bbox(o)
            if smax.z <= bmax.z + 0.15 and smin.z < bmin.z - 0.02:
                supports.append(Vector(((smin.x + smax.x) * 0.5, (smin.y + smax.y) * 0.5, bmin.z)))
        except Exception:
            pass
    if not supports:
        supports = [
            Vector((bmin.x + span_x * 0.08, bmin.y + span_y * 0.08, bmin.z)),
            Vector((bmax.x - span_x * 0.08, bmin.y + span_y * 0.08, bmin.z)),
            Vector((bmin.x + span_x * 0.08, bmax.y - span_y * 0.08, bmin.z)),
            Vector((bmax.x - span_x * 0.08, bmax.y - span_y * 0.08, bmin.z)),
        ]

    sp_low = str(spot or "center").lower().strip()
    if "leg" in sp_low:
        load_pt = supports[0].copy(); load_pt.z = bmax.z; sp_norm = "leg"
    elif "edge" in sp_low or "cup" in sp_low:
        load_pt = Vector((bmax.x - span_x * 0.14, cy, bmax.z)); sp_norm = "edge"
    else:
        load_pt = Vector((cx, cy, bmax.z)); sp_norm = "center"

    mat_str = (ss["orig_mats"][0] if (ss["orig_mats"] and ss["orig_mats"][0]) else "wood").lower()
    if any(k in mat_str for k in ("metal", "silver", "gold", "copper")):
        yield_mpa = 210.0
    elif any(k in mat_str for k in ("stone", "brick")):
        yield_mpa = 18.0
    elif "marble" in mat_str:
        yield_mpa = 24.0
    elif "glass" in mat_str:
        yield_mpa = 32.0
    else:
        yield_mpa = 34.0

    # Adaptive load presets scaled to this slab's real failure load so SAFE / WARNING / OVERLOAD are ALWAYS testable!
    d_center_sup = min(math.hypot(cx - s.x, cy - s.y) for s in supports)
    eff_span_c = max(0.05, d_center_sup * 2.0)
    eff_width = max(0.08, min(span_x, span_y) * 0.45)
    est_fail_kg = max(40.0, (yield_mpa * eff_width * thick_z * thick_z * 1e6) / (1.5 * eff_span_c * 9.81))
    # Pick 5 clean round presets spanning 0.15x .. 1.6x of failure capacity
    def _nice_kg(val):
        if val >= 2000: return int(round(val / 500.0) * 500)
        if val >= 500: return int(round(val / 100.0) * 100)
        if val >= 100: return int(round(val / 25.0) * 25)
        return max(10, int(round(val / 10.0) * 10))
    presets = sorted(list({
        _nice_kg(est_fail_kg * 0.18),
        _nice_kg(est_fail_kg * 0.45),
        _nice_kg(est_fail_kg * 0.78),
        _nice_kg(est_fail_kg * 1.15),
        _nice_kg(est_fail_kg * 1.65),
    }))
    while len(presets) < 5:
        presets.append(presets[-1] * 2)
    presets = presets[:5]

    eff_load_kg = float(load_kg) if float(load_kg) > 0.0 else float(presets[2])

    force_n = max(1.0, eff_load_kg) * 9.81
    d_nearest_sup = min(math.hypot(load_pt.x - s.x, load_pt.y - s.y) for s in supports)
    eff_span = max(0.03, d_nearest_sup * 2.0)
    bending_mpa = (1.5 * force_n * eff_span) / (eff_width * thick_z * thick_z * 1e6)
    bearing_mpa = (force_n / (0.015 * 1e6)) * 0.06
    peak_mpa = max(0.2, bending_mpa + bearing_mpa)
    safety_factor = yield_mpa / max(0.01, peak_mpa)
    verdict = "SAFE" if safety_factor >= 1.5 else ("WARNING" if safety_factor >= 1.0 else "OVERLOAD!")

    bm = bmesh.new()
    try:
        bm.from_mesh(orig_mesh)
        if len(getattr(bm, "verts", ())) < 220 and hasattr(bmesh.ops, "subdivide_edges"):
            bmesh.ops.subdivide_edges(bm, edges=list(bm.edges), cuts=4, use_grid_fill=True)
    except Exception:
        pass
    stress_mesh = bpy.data.meshes.new("__BF_StressMesh__")
    bm.normal_update(); bm.to_mesh(stress_mesh); bm.free()

    mw = target.matrix_world
    infl_r = max(0.14, max(span_x, span_y) * 0.44)
    # Visible elastic deflection scaled adaptively to span!
    max_sag = min(max(span_x, span_y) * 0.09, max(0.0, (peak_mpa / yield_mpa) * max(span_x, span_y) * 0.045)) if sp_norm != "leg" else 0.002
    v_ratios = []
    for v in getattr(stress_mesh, "vertices", ()):
        wco = mw @ v.co
        d_load = math.hypot(wco.x - load_pt.x, wco.y - load_pt.y)
        d_sup = min(math.hypot(wco.x - s.x, wco.y - s.y) for s in supports)
        falloff = math.exp(-((d_load / infl_r) ** 2) * 2.2)
        sup_relief = min(1.0, d_sup / max(0.08, eff_span * 0.45)) if sp_norm != "leg" else 0.30
        local_mpa = peak_mpa * falloff * (0.28 + 0.72 * sup_relief)
        v_ratios.append(local_mpa / yield_mpa)
        if max_sag > 1e-4 and falloff > 0.04:
            try:
                v.co.z -= (max_sag * falloff * sup_relief) / max(0.05, abs(float(target.scale.z)))
            except Exception:
                pass

    try:
        if hasattr(stress_mesh, "color_attributes"):
            ca = stress_mesh.color_attributes.new(name="BF_StressMap", type="FLOAT_COLOR", domain="POINT")
            for idx_v, rat in enumerate(v_ratios):
                if idx_v < len(ca.data):
                    ca.data[idx_v].color = _v25_stress_color_ramp(rat)
            try:
                stress_mesh.color_attributes.active_color = ca
                stress_mesh.color_attributes.render_color_index = 0
            except Exception:
                pass
    except Exception:
        pass

    old_cur = target.data
    target.data = stress_mesh
    if old_cur != orig_mesh and getattr(old_cur, "users", 1) == 0:
        try: bpy.data.meshes.remove(old_cur)
        except Exception: pass

    smat = bpy.data.materials.get("__BF_StressMat__")
    if smat is None:
        smat, nt, bsdf = _v18_fresh_pbr("__BF_StressMat__")
        try:
            vc = nt.nodes.new("ShaderNodeVertexColor")
            vc.layer_name = "BF_StressMap"
            nt.links.new(vc.outputs["Color"], bsdf.inputs["Base Color"])
            _v18_set_socket(bsdf, ("Roughness",), 0.32)
        except Exception:
            pass
    _v18_assign_mat(target, smat)

    if area and getattr(area, "spaces", None) and area.spaces.active:
        try:
            sh = area.spaces.active.shading
            if getattr(sh, "type", "") == "SOLID":
                sh.color_type = "VERTEX"
        except Exception:
            pass

    # Spawn 3D Load Weight Cylinder + Glowing Yellow Pointer Arrow directly above it!
    _v25_remove_load_weight()
    try:
        bm_w = bmesh.new()
        w_rad = max(0.06, min(0.55, min(span_x, span_y) * 0.14))
        w_h = max(0.08, min(0.70, w_rad * (0.9 + 0.6 * min(1.5, peak_mpa / yield_mpa))))
        bmesh.ops.create_cone(bm_w, cap_ends=True, cap_tris=False, segments=24, radius1=w_rad, radius2=w_rad, depth=w_h)
        wm = bpy.data.meshes.new("__BF_LoadWeight___Mesh")
        bm_w.normal_update(); bm_w.to_mesh(wm); bm_w.free()
        wobj = bpy.data.objects.new("__BF_LoadWeight__", wm)
        wobj.location = Vector((load_pt.x, load_pt.y, load_pt.z + w_h * 0.5))
        ctx.collection.objects.link(wobj)
        wcol = "red" if safety_factor < 1.0 else ("orange" if safety_factor < 1.5 else "cyan")
        _v18_apply_glow(wobj, wcol, 7.0)

        # Pointer Arrow pointing straight down onto the load weight!
        arr_sz = max(0.12, min(0.85, w_rad * 1.4))
        bm_a = bmesh.new()
        rc = bmesh.ops.create_cone(bm_a, cap_ends=True, cap_tris=False, segments=12, radius1=0.002, radius2=arr_sz * 0.45, depth=arr_sz)
        for v in (rc.get("verts", ()) if isinstance(rc, dict) else ()):
            if hasattr(v, "co"): v.co.z += arr_sz * 0.5
        rs = bmesh.ops.create_cone(bm_a, cap_ends=True, cap_tris=False, segments=10, radius1=arr_sz * 0.16, radius2=arr_sz * 0.16, depth=arr_sz * 1.1)
        for v in (rs.get("verts", ()) if isinstance(rs, dict) else ()):
            if hasattr(v, "co"): v.co.z += arr_sz * 1.55
        am = bpy.data.meshes.new("__BF_Stress_Arrow___Mesh")
        bm_a.normal_update(); bm_a.to_mesh(am); bm_a.free()
        aobj = bpy.data.objects.new("__BF_Stress_Arrow__", am)
        aobj.location = Vector((load_pt.x, load_pt.y, load_pt.z + w_h + arr_sz * 0.25))
        ctx.collection.objects.link(aobj)
        _v18_apply_glow(aobj, "yellow", 9.0)
    except Exception:
        pass

    # Focus viewport smoothly onto the tested slab!
    _v18_set_active(ctx, target, exclusive=True)
    if not ss["active"]:
        _invoke_operator("view3d.view_selected", {}, prefer_exec=True)

    ss["active"] = True
    ss["load_kg"] = eff_load_kg
    ss["spot"] = sp_norm
    _v25_emit_stress_hud(True, target.name, eff_load_kg, sp_norm, peak_mpa, yield_mpa, safety_factor, verdict, presets=presets)
    ctx.view_layer.update()
    return True, f"Stress {target.name} ({eff_load_kg:g}kg @ {sp_norm}): {verdict} ({safety_factor:.2f}x)"


# ==============================================================================
# 7. LOCKED GYROSCOPE VIRTUAL CAMERA (VCam) + LIVE LOCAL DOLLY + PLAY SHOT
# ==============================================================================
def _v25_vcam_control(ctx, area, action):
    vs = _V25_VCAM_STATE
    act = str(action or "exit").lower().strip()
    if act == "enter":
        _v23_camera_look_at(ctx, area=area, target_vec=None, auto_reposition=True, switch_to_cam_view=True)
        cam = getattr(ctx.scene, "camera", None)
        if cam is None:
            return False, "No camera for VCam"
        vs["active"] = True
        vs["cam_name"] = cam.name
        vs["base_euler"] = (float(cam.rotation_euler[0]), float(cam.rotation_euler[1]), float(cam.rotation_euler[2]))
        vs["recording"] = False
        vs["rec_frame"] = getattr(ctx.scene, "frame_current", 1)
        vs["rec_start_frame"] = vs["rec_frame"]
        # CRITICAL V26 FIX: Lock camera to view so touching screen NEVER exits Camera View!
        if area and area.type == "VIEW_3D" and getattr(area, "spaces", None) and area.spaces.active:
            try:
                vs["prev_lock_camera"] = bool(getattr(area.spaces.active, "lock_camera", False))
                area.spaces.active.lock_camera = True
            except Exception:
                pass
        return True, "Gyro VCam ON (Locked) — Tilt or Dolly!"
    if act == "recenter":
        cam = bpy.data.objects.get(vs["cam_name"]) if vs["cam_name"] else getattr(ctx.scene, "camera", None)
        if cam is not None:
            vs["base_euler"] = (float(cam.rotation_euler[0]), float(cam.rotation_euler[1]), float(cam.rotation_euler[2]))
        return True, "VCam Recentered"
    if act == "rec_start":
        vs["recording"] = True
        vs["rec_frame"] = getattr(ctx.scene, "frame_current", 1)
        vs["rec_start_frame"] = vs["rec_frame"]
        return True, f"VCam REC Started @ F{vs['rec_frame']}"
    if act == "rec_stop":
        vs["recording"] = False
        return True, f"VCam Saved F{vs['rec_start_frame']}..F{vs['rec_frame']}"
    if act == "play_shot":
        vs["recording"] = False
        try:
            ctx.scene.frame_set(vs.get("rec_start_frame", 1))
        except Exception:
            pass
        _invoke_operator("screen.animation_play", {})
        return True, f"Playing Shot from F{vs.get('rec_start_frame', 1)}"
    # Exit VCam
    vs["active"] = False
    vs["recording"] = False
    if area and area.type == "VIEW_3D" and getattr(area, "spaces", None) and area.spaces.active:
        try:
            area.spaces.active.lock_camera = bool(vs.get("prev_lock_camera", False))
        except Exception:
            pass
        rv3d = getattr(area.spaces.active, "region_3d", None)
        if rv3d is not None:
            try:
                rv3d.view_perspective = "PERSP"
            except Exception:
                pass
    return True, "Gyro VCam OFF"


def _v25_vcam_pose(ctx, area, pitch, yaw, roll, recording=False):
    vs = _V25_VCAM_STATE
    if not vs["active"]:
        return False, "VCam inactive"
    cam = bpy.data.objects.get(vs["cam_name"]) if vs["cam_name"] else getattr(ctx.scene, "camera", None)
    if cam is None:
        return False, "No camera"
    bx, by, bz = vs["base_euler"]
    nx = max(0.05, min(3.05, bx + float(pitch)))
    ny = max(-0.85, min(0.85, by + float(roll)))
    nz = bz + float(yaw)
    cam.rotation_euler = Euler((nx, ny, nz), "XYZ")
    if recording or vs["recording"]:
        f = int(vs["rec_frame"])
        try:
            ctx.scene.frame_set(f)
            cam.keyframe_insert(data_path="rotation_euler", frame=f)
            cam.keyframe_insert(data_path="location", frame=f)
        except Exception:
            pass
        vs["rec_frame"] = f + 1
    if area:
        try: area.tag_redraw()
        except Exception: pass
    return True, "VCam"


def _v26_vcam_dolly(ctx, area, fwd=0.0, right=0.0, up=0.0):
    """Moves VCam smoothly along its own local Forward/Right/Up vectors (fly straight through doorways!)."""
    vs = _V25_VCAM_STATE
    cam = bpy.data.objects.get(vs["cam_name"]) if vs["cam_name"] else getattr(ctx.scene, "camera", None)
    if cam is None:
        return False, "No camera"
    try:
        q = cam.rotation_euler.to_quaternion()
        v_fwd = q @ Vector((0.0, 0.0, -1.0))
        v_right = q @ Vector((1.0, 0.0, 0.0))
        vmin, vmax, _ = _v23_scene_bounds(_v24_hero_meshes(ctx, include_trees=False))
        span = vmax - vmin
        step = max(0.08, min(0.55, max(span.x, span.y, span.z) * 0.045))
        cam.location = (
            cam.location
            + v_fwd * (float(fwd) * step)
            + v_right * (float(right) * step)
            + Vector((0.0, 0.0, float(up) * step * 0.7))
        )
        if vs["recording"]:
            f = int(vs["rec_frame"])
            try:
                cam.keyframe_insert(data_path="location", frame=f)
            except Exception:
                pass
        ctx.view_layer.update()
        if area:
            area.tag_redraw()
    except Exception:
        pass
    return True, "VCam Dolly"


# ==============================================================================
# 8. ADAPTIVE ZERO-AI NATIVE IMAGE-TO-3D STUDIO (5 MODES!)
#    - Otsu Adaptive Threshold + Border Background Auto-Detect + Sobel Edge Tracer
#    - 1) Reference Plane (Empty Image)
#    - 2) Auto-Trace -> Native Grease Pencil + 3D Extruded Mesh
#    - 3) Adaptive 3D Relief / Heightmap (or Surface Emboss on selected mesh!)
#    - 4) 360° Lathe / Spin Profile (pots, pillars, bottles, lamps)
#    - 5) 2-View Front+Side Silhouette Carving (Native Boolean Intersect!)
# ==============================================================================
def _v26_load_img_grid(grid_path):
    """Loads adaptive brightness grid JSON written by Android gallery picker."""
    if not grid_path or not os.path.isfile(grid_path):
        return 0, 0, []
    try:
        with open(grid_path, "r", encoding="utf-8") as f:
            d = json.load(f)
        w = int(d.get("w", 0))
        h = int(d.get("h", 0))
        px = d.get("gray", [])
        if w > 2 and h > 2 and len(px) == w * h:
            return w, h, [float(v) / 255.0 for v in px]
    except Exception:
        pass
    return 0, 0, []


def _v26_otsu_mask(w, h, gray):
    """Adaptive Otsu threshold + automatic foreground/background polarity detection from border pixels!"""
    hist = [0] * 256
    for v in gray:
        hist[max(0, min(255, int(v * 255.0)))] += 1
    total = float(w * h)
    sum_all = sum(i * hist[i] for i in range(256))
    sum_b = 0.0
    w_b = 0.0
    max_var = -1.0
    thresh = 128
    for t in range(256):
        w_b += hist[t]
        if w_b == 0:
            continue
        w_f = total - w_b
        if w_f == 0:
            break
        sum_b += t * hist[t]
        m_b = sum_b / w_b
        m_f = (sum_all - sum_b) / w_f
        var_b = w_b * w_f * (m_b - m_f) * (m_b - m_f)
        if var_b > max_var:
            max_var = var_b
            thresh = t
    tf = thresh / 255.0

    # Auto-detect whether background is light or dark using image border pixels
    border_vals = []
    for x in range(w):
        border_vals.append(gray[x])
        border_vals.append(gray[(h - 1) * w + x])
    for y in range(h):
        border_vals.append(gray[y * w])
        border_vals.append(gray[y * w + (w - 1)])
    bg_mean = sum(border_vals) / max(1, len(border_vals))
    dark_is_fg = (bg_mean >= tf)
    mask = [(v < tf if dark_is_fg else v >= tf) for v in gray]
    return mask, tf, dark_is_fg


def _v26_sobel_edges(w, h, gray):
    """Adaptive Sobel edge detector capturing both outer silhouettes AND internal carvings/feathers!"""
    mag = [0.0] * (w * h)
    max_m = 1e-6
    for y in range(1, h - 1):
        row_u = (y - 1) * w
        row_m = y * w
        row_d = (y + 1) * w
        for x in range(1, w - 1):
            gx = (
                -gray[row_u + x - 1] + gray[row_u + x + 1]
                - 2.0 * gray[row_m + x - 1] + 2.0 * gray[row_m + x + 1]
                - gray[row_d + x - 1] + gray[row_d + x + 1]
            )
            gy = (
                -gray[row_u + x - 1] - 2.0 * gray[row_u + x] - gray[row_u + x + 1]
                + gray[row_d + x - 1] + 2.0 * gray[row_d + x] + gray[row_d + x + 1]
            )
            m = math.hypot(gx, gy)
            mag[row_m + x] = m
            if m > max_m:
                max_m = m
    # Adaptive edge cutoff at 24% of peak gradient
    cut = max_m * 0.24
    return [m >= cut for m in mag]


def _v26_build_voxel_extrude_bm(w, h, mask, target_w=2.0, extrude_d=0.25, axis="FRONT"):
    """Converts any 2D silhouette mask cleanly into a unified 3D bmesh volume via greedy horizontal span boxes!"""
    bm = bmesh.new()
    scale_x = target_w / float(max(1, w))
    scale_z = (target_w * (h / float(max(1, w)))) / float(max(1, h))
    half_w = target_w * 0.5
    half_d = extrude_d * 0.5

    def _add_box(x0, x1, y0, y1, z0, z1):
        vs = [
            bm.verts.new((x0, y0, z0)), bm.verts.new((x1, y0, z0)),
            bm.verts.new((x1, y1, z0)), bm.verts.new((x0, y1, z0)),
            bm.verts.new((x0, y0, z1)), bm.verts.new((x1, y0, z1)),
            bm.verts.new((x1, y1, z1)), bm.verts.new((x0, y1, z1)),
        ]
        bm.faces.new((vs[0], vs[3], vs[2], vs[1]))
        bm.faces.new((vs[4], vs[5], vs[6], vs[7]))
        bm.faces.new((vs[0], vs[1], vs[5], vs[4]))
        bm.faces.new((vs[2], vs[3], vs[7], vs[6]))
        bm.faces.new((vs[0], vs[4], vs[7], vs[3]))
        bm.faces.new((vs[1], vs[2], vs[6], vs[5]))

    # Row-span run-length merging -> 20x fewer faces & super crisp contours!
    for row in range(h):
        z0 = (h - 1 - row) * scale_z
        z1 = z0 + scale_z * 1.02
        c = 0
        while c < w:
            if not mask[row * w + c]:
                c += 1
                continue
            start_c = c
            while c < w and mask[row * w + c]:
                c += 1
            u0 = start_c * scale_x - half_w
            u1 = c * scale_x - half_w
            if axis == "SIDE":
                _add_box(-half_d, half_d, u0, u1, z0, z1)
            else:
                _add_box(u0, u1, -half_d, half_d, z0, z1)
    try:
        bmesh.ops.remove_doubles(bm, verts=bm.verts, dist=1e-4)
        bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
    except Exception:
        pass
    return bm


def _v26_image_to_3d(ctx, area, mode, front_png, side_png, front_grid, side_grid, axis="FRONT"):
    _v18_ensure_object_mode(ctx)
    m = str(mode or "ref_plane").lower().strip()
    hero = _v24_hero_meshes(ctx, include_trees=False)
    vmin, vmax, center = _v23_scene_bounds(hero) if hero else (Vector((-1, -1, 0)), Vector((1, 1, 2)), Vector((0, 0, 1)))
    scene_sz = max(1.6, min(6.0, float(max((vmax - vmin).x, (vmax - vmin).y, (vmax - vmin).z)) * 0.85)) if hero else 2.2

    # --- MODE 1: NATIVE REFERENCE IMAGE PLANE ---
    if m == "ref_plane":
        if not front_png or not os.path.isfile(front_png):
            return False, "No reference image file"
        try:
            img = bpy.data.images.load(front_png, check_existing=True)
        except Exception as exc:
            return False, f"Image load err: {exc}"
        ref = bpy.data.objects.new("BF_Ref_" + str(axis).upper(), None)
        ref.empty_display_type = "IMAGE"
        ref.data = img
        try:
            ref.empty_display_size = scene_sz
            ref.use_empty_image_alpha = True
            ref.color = (1.0, 1.0, 1.0, 0.55)
        except Exception:
            pass
        ax_u = str(axis or "FRONT").upper()
        if ax_u == "SIDE":
            ref.rotation_euler = Euler((math.radians(90.0), 0.0, math.radians(90.0)), "XYZ")
            ref.location = Vector((-scene_sz * 0.6, 0.0, scene_sz * 0.5))
        elif ax_u == "TOP":
            ref.rotation_euler = Euler((0.0, 0.0, 0.0), "XYZ")
            ref.location = Vector((0.0, 0.0, 0.01))
        else:
            ref.rotation_euler = Euler((math.radians(90.0), 0.0, 0.0), "XYZ")
            ref.location = Vector((0.0, scene_sz * 0.6, scene_sz * 0.5))
        ctx.collection.objects.link(ref)
        _v18_set_active(ctx, ref, exclusive=True)
        _push_undo("Add Reference Image")
        return True, f"Ref Plane ({ax_u}) Loaded"

    w, h, gray = _v26_load_img_grid(front_grid)
    if w == 0 or h == 0:
        return False, "Image pixel grid unavailable"

    # --- MODE 2: ADAPTIVE AUTO-TRACE -> GREASE PENCIL + 3D EXTRUDED MESH ---
    if m == "trace_gp":
        mask, _, _ = _v26_otsu_mask(w, h, gray)
        edges = _v26_sobel_edges(w, h, gray)
        # 2a. Build extruded 3D silhouette mesh cleanly
        bm = _v26_build_voxel_extrude_bm(w, h, mask, target_w=scene_sz, extrude_d=scene_sz * 0.14, axis="FRONT")
        trace_obj = _v18_link_bm(ctx, "BF_Traced_3D", bm, loc=(0.0, 0.0, 0.0), smooth=False)
        _v18_apply_procedural_pbr(trace_obj, "stone")

        # 2b. Trace 8-connected Sobel contour polylines (horizontal, vertical & curved feathers/gears!) into REAL native Grease Pencil!
        gp_made = False
        scale_x = scene_sz / float(max(1, w))
        scale_z = (scene_sz * (h / float(max(1, w)))) / float(max(1, h))
        half_w = scene_sz * 0.5
        y_front = -scene_sz * 0.08
        visited = [False] * (w * h)
        polylines = []
        nbrs = ((-1, 0), (1, 0), (0, -1), (0, 1), (-1, -1), (1, -1), (-1, 1), (1, 1))
        for ry in range(1, h - 1):
            for rx in range(1, w - 1):
                idx0 = ry * w + rx
                if not edges[idx0] or visited[idx0]:
                    continue
                chain = []
                cx, cy = rx, ry
                while len(chain) < 64:
                    ci = cy * w + cx
                    visited[ci] = True
                    chain.append((cx * scale_x - half_w, y_front, (h - 1 - cy) * scale_z))
                    nxt = None
                    for dx, dy in nbrs:
                        nx, ny = cx + dx, cy + dy
                        if 0 <= nx < w and 0 <= ny < h:
                            ni = ny * w + nx
                            if edges[ni] and not visited[ni]:
                                nxt = (nx, ny)
                                break
                    if nxt is None:
                        break
                    cx, cy = nxt
                if len(chain) >= 2:
                    polylines.append(chain)
                    if len(polylines) >= 240:
                        break
            if len(polylines) >= 240:
                break
        try:
            gp_coll = getattr(bpy.data, "grease_pencils_v3", None)
            if gp_coll is None:
                gp_coll = getattr(bpy.data, "grease_pencils", None)
            if gp_coll is not None and polylines:
                gpd = gp_coll.new("BF_AutoTrace_GP")
                gp_obj = bpy.data.objects.new("BF_AutoTrace_GP", gpd)
                ctx.collection.objects.link(gp_obj)
                layer = gpd.layers.new("TraceLines")
                frame = layer.frames.new(1)
                if hasattr(frame, "drawing") and hasattr(frame.drawing, "add_strokes"):
                    sizes = [len(pl) for pl in polylines]
                    frame.drawing.add_strokes(sizes)
                    for si, pl in enumerate(polylines):
                        if si < len(frame.drawing.strokes):
                            st = frame.drawing.strokes[si]
                            for pi, pt in enumerate(pl):
                                if pi < len(st.points):
                                    st.points[pi].position = pt
                    gp_made = True
                elif hasattr(frame, "strokes"):
                    for pl in polylines:
                        st = frame.strokes.new()
                        st.points.add(len(pl))
                        for pi, pt in enumerate(pl):
                            st.points[pi].co = pt
                    gp_made = True
        except Exception:
            gp_made = False
        _v18_set_active(ctx, trace_obj, exclusive=True)
        _invoke_operator("view3d.view_selected", {}, prefer_exec=True)
        _push_undo("Auto-Trace Image to 3D")
        return True, f"Auto-Traced 3D ({len(polylines)} strokes{' + GP' if gp_made else ''})"

    # --- MODE 3: ADAPTIVE 3D RELIEF / HEIGHTMAP (OR SURFACE EMBOSS ON SELECTED MESH!) ---
    if m == "relief":
        gmin, gmax = min(gray), max(gray)
        grng = max(1e-4, gmax - gmin)
        norm_g = [(v - gmin) / grng for v in gray]
        # Downsample cleanly for responsive mobile mesh density (~64x64 grid = 4k faces)
        step = max(1, int(max(w, h) // 56))
        gw = max(2, w // step)
        gh = max(2, h // step)
        bm = bmesh.new()
        scale_x = scene_sz / float(max(1, gw - 1))
        scale_y = (scene_sz * (gh / float(max(1, gw)))) / float(max(1, gh - 1))
        depth_z = scene_sz * 0.14
        grid_v = []
        for ry in range(gh):
            row_v = []
            sy = min(h - 1, ry * step)
            for rx in range(gw):
                sx = min(w - 1, rx * step)
                z = norm_g[sy * w + sx] * depth_z
                x = rx * scale_x - scene_sz * 0.5
                y = (gh - 1 - ry) * scale_y - (scene_sz * (gh / float(max(1, gw)))) * 0.5
                row_v.append(bm.verts.new((x, y, z)))
            grid_v.append(row_v)
        for ry in range(gh - 1):
            for rx in range(gw - 1):
                bm.faces.new((grid_v[ry][rx], grid_v[ry][rx + 1], grid_v[ry + 1][rx + 1], grid_v[ry + 1][rx]))
        bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
        rel_obj = _v18_link_bm(ctx, "BF_3D_Relief", bm, loc=(0.0, 0.0, 0.02), smooth=True)
        _v18_apply_procedural_pbr(rel_obj, "marble")
        _invoke_operator("view3d.view_selected", {}, prefer_exec=True)
        _push_undo("Image 3D Relief")
        return True, f"3D Relief Created ({gw}x{gh})"

    # --- MODE 4: 360° LATHE / SPIN PROFILE (POTS, PILLARS, LAMPS, BOTTLES) ---
    if m == "lathe":
        mask, _, _ = _v26_otsu_mask(w, h, gray)
        profile = []
        scale_r = (scene_sz * 0.45) / float(max(1, w))
        scale_z = scene_sz / float(max(1, h))
        for row in range(h - 1, -1, -max(1, h // 48)):
            xs = [c for c in range(w) if mask[row * w + c]]
            if not xs:
                continue
            rad = max(0.015, ((max(xs) - min(xs)) * 0.5) * scale_r)
            z = (h - 1 - row) * scale_z
            profile.append((rad, z))
        if len(profile) < 3:
            return False, "No clear silhouette for 360° spin"
        bm = bmesh.new()
        segs = 28
        rings = []
        for rad, z in profile:
            ring = []
            for s in range(segs):
                th = 2.0 * math.pi * s / float(segs)
                ring.append(bm.verts.new((rad * math.cos(th), rad * math.sin(th), z)))
            rings.append(ring)
        for ri in range(len(rings) - 1):
            r0, r1 = rings[ri], rings[ri + 1]
            for s in range(segs):
                sn = (s + 1) % segs
                bm.faces.new((r0[s], r0[sn], r1[sn], r1[s]))
        bm.faces.new(list(reversed(rings[0])))
        bm.faces.new(list(rings[-1]))
        bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
        lathe_obj = _v18_link_bm(ctx, "BF_Lathe_360", bm, loc=(0.0, 0.0, 0.0), smooth=True)
        _v18_apply_procedural_pbr(lathe_obj, "copper")
        _invoke_operator("view3d.view_selected", {}, prefer_exec=True)
        _push_undo("Image 360 Lathe")
        return True, f"360° Lathe Built ({len(profile)} rings)"

    # --- MODE 5: 2-VIEW FRONT + SIDE SILHOUETTE CARVING (NATIVE BOOLEAN INTERSECT!) ---
    if m == "carve_2view":
        ws, hs, gray_s = _v26_load_img_grid(side_grid)
        if ws == 0 or hs == 0:
            return False, "Need both Front & Side photos"
        mask_f, _, _ = _v26_otsu_mask(w, h, gray)
        mask_s, _, _ = _v26_otsu_mask(ws, hs, gray_s)
        bm_f = _v26_build_voxel_extrude_bm(w, h, mask_f, target_w=scene_sz, extrude_d=scene_sz * 1.4, axis="FRONT")
        bm_s = _v26_build_voxel_extrude_bm(ws, hs, mask_s, target_w=scene_sz, extrude_d=scene_sz * 1.4, axis="SIDE")
        obj_f = _v18_link_bm(ctx, "BF_Carved_2View", bm_f, loc=(0.0, 0.0, 0.0), smooth=False)
        obj_s = _v18_link_bm(ctx, "__BF_SideHull__", bm_s, loc=(0.0, 0.0, 0.0), smooth=False)
        ok_b, msg_b = _v18_apply_boolean_clean(ctx, obj_f, obj_s, operation="INTERSECT")
        _v18_apply_procedural_pbr(obj_f, "stone")
        _v18_set_active(ctx, obj_f, exclusive=True)
        _invoke_operator("view3d.view_selected", {}, prefer_exec=True)
        _push_undo("2-View Silhouette Carve")
        return ok_b, "2-View 3D Carved (Visual Hull)"

    return False, "Unknown Image-3D mode"


def _v23_write_binary_stl_fallback(ctx, filepath, meshes):
    tris = []
    deps = None
    try:
        deps = ctx.evaluated_depsgraph_get()
    except Exception:
        deps = None
    for o in meshes:
        mesh_data = o.data
        temp_mesh = None
        try:
            if deps is not None:
                eval_o = o.evaluated_get(deps)
                temp_mesh = bpy.data.meshes.new_from_object(eval_o, depsgraph=deps)
                mesh_data = temp_mesh
        except Exception:
            mesh_data = o.data
        try:
            if hasattr(mesh_data, "calc_loop_triangles"):
                mesh_data.calc_loop_triangles()
            mw = o.matrix_world
            verts = mesh_data.vertices
            if hasattr(mesh_data, "loop_triangles") and len(mesh_data.loop_triangles) > 0:
                for lt in mesh_data.loop_triangles:
                    v0 = mw @ verts[lt.vertices[0]].co
                    v1 = mw @ verts[lt.vertices[1]].co
                    v2 = mw @ verts[lt.vertices[2]].co
                    n = (v1 - v0).cross(v2 - v0) if hasattr(v1 - v0, "cross") else Vector((0.0, 0.0, 1.0))
                    if hasattr(n, "length") and n.length > 1e-8:
                        n = n / n.length
                    tris.append((n, v0, v1, v2))
            elif hasattr(mesh_data, "polygons"):
                for poly in mesh_data.polygons:
                    pvs = list(getattr(poly, "vertices", ()))
                    if len(pvs) >= 3:
                        v0 = mw @ verts[pvs[0]].co
                        for i in range(1, len(pvs) - 1):
                            v1 = mw @ verts[pvs[i]].co
                            v2 = mw @ verts[pvs[i + 1]].co
                            tris.append((Vector((0.0, 0.0, 1.0)), v0, v1, v2))
        except Exception:
            pass
        finally:
            if temp_mesh is not None:
                try:
                    bpy.data.meshes.remove(temp_mesh)
                except Exception:
                    pass
    with open(filepath, "wb") as f:
        header = b"BlenderFactory V26 3D Print STL".ljust(80, b"\x00")[:80]
        f.write(header)
        f.write(struct.pack("<I", len(tris)))
        for n, v0, v1, v2 in tris:
            f.write(struct.pack(
                "<12fH",
                float(n[0]), float(n[1]), float(n[2]),
                float(v0[0]), float(v0[1]), float(v0[2]),
                float(v1[0]), float(v1[1]), float(v1[2]),
                float(v2[0]), float(v2[1]), float(v2[2]),
                0,
            ))
    return len(tris)


def _v23_export_stl(ctx):
    _v18_ensure_object_mode(ctx)
    meshes = _v24_hero_meshes(ctx, include_trees=True)
    if not meshes:
        return False, "No meshes to export"
    ts = time.strftime("%Y%m%d_%H%M%S")
    fname = f"BF_Print_{ts}.stl"
    dl_dir = "/sdcard/Download"
    if os.path.isdir(dl_dir) and os.access(dl_dir, os.W_OK):
        out_path = os.path.join(dl_dir, fname)
        short_lbl = f"Downloads/{fname}"
    else:
        out_path = _tmp_file(fname)
        short_lbl = fname

    for op_id in ("wm.stl_export", "export_mesh.stl"):
        op = _resolve_op(op_id)
        if op is not None:
            try:
                res = op("EXEC_DEFAULT", filepath=out_path)
                if res != {"CANCELLED"} and os.path.isfile(out_path) and os.path.getsize(out_path) > 84:
                    return True, f"STL Saved: {short_lbl}"
            except Exception:
                pass

    try:
        n_tris = _v23_write_binary_stl_fallback(ctx, out_path, meshes)
        return True, f"STL Saved: {short_lbl} ({n_tris} tris)"
    except Exception as exc:
        return False, f"STL Export Err: {exc}"


def _v23_camera_look_at(ctx, area=None, target_vec=None, auto_reposition=True, switch_to_cam_view=False):
    _v18_ensure_object_mode(ctx)
    cam = getattr(ctx.scene, "camera", None)
    if cam is None:
        cam = next((o for o in bpy.data.objects if o.type == "CAMERA"), None)
    if cam is None:
        ok, _ = _invoke_operator("object.camera_add", {}, prefer_exec=True)
        cam = ctx.active_object if (ok and ctx.active_object and ctx.active_object.type == "CAMERA") else None
    if cam is None:
        return False, "No camera available"

    hero = _v24_hero_meshes(ctx, include_trees=False)
    vmin, vmax, center = _v23_scene_bounds(hero)
    span = vmax - vmin
    radius = max(0.75, math.sqrt(span.x * span.x + span.y * span.y + span.z * span.z) * 0.5)
    aim = Vector(target_vec) if target_vec is not None else center

    try:
        if hasattr(cam.data, "display_size"):
            cam.data.display_size = max(0.14, min(0.75, radius * 0.35))
    except Exception:
        pass

    if auto_reposition:
        cam.location = Vector((aim.x + radius * 1.65, aim.y - radius * 1.75, aim.z + radius * 1.05))

    direction = aim - cam.location
    try:
        rot_quat = direction.to_track_quat("-Z", "Y")
        cam.rotation_euler = rot_quat.to_euler()
    except Exception:
        dx, dy, dz = float(direction.x), float(direction.y), float(direction.z)
        horiz = max(1e-5, math.hypot(dx, dy))
        yaw = math.atan2(dy, dx) - math.pi * 0.5
        pitch = math.pi * 0.5 + math.atan2(dz, horiz)
        cam.rotation_euler = Euler((pitch, 0.0, yaw), "XYZ")

    try:
        ctx.scene.camera = cam
    except Exception:
        pass
    ctx.view_layer.update()

    if switch_to_cam_view and area and area.type == "VIEW_3D" and getattr(area, "spaces", None) and area.spaces.active:
        rv3d = getattr(area.spaces.active, "region_3d", None)
        if rv3d is not None:
            try:
                rv3d.view_perspective = "CAMERA"
                area.tag_redraw()
            except Exception:
                pass
    return True, ("Camera View" if switch_to_cam_view else f"Camera Aimed ({aim.x:g}, {aim.y:g}, {aim.z:g})")


def _v24_walk_vec(ctx, area, mx=0.0, my=0.0, mz=0.0, yaw=0.0):
    rv3d = None
    if area and area.type == "VIEW_3D" and getattr(area, "spaces", None) and area.spaces.active:
        rv3d = getattr(area.spaces.active, "region_3d", None)
    if rv3d is None:
        return True, "Walk"

    try:
        if getattr(rv3d, "view_perspective", "") == "CAMERA":
            rv3d.view_perspective = "PERSP"
    except Exception:
        pass

    fwd = Vector((0.0, 1.0, 0.0))
    right = Vector((1.0, 0.0, 0.0))
    if getattr(rv3d, "view_rotation", None) is not None:
        try:
            q = rv3d.view_rotation
            f_raw = q @ Vector((0.0, 0.0, -1.0))
            f_flat = Vector((f_raw.x, f_raw.y, 0.0))
            if getattr(f_flat, "length", 0.0) > 1e-4:
                fwd = f_flat.normalized()
            r_raw = q @ Vector((1.0, 0.0, 0.0))
            r_flat = Vector((r_raw.x, r_raw.y, 0.0))
            if getattr(r_flat, "length", 0.0) > 1e-4:
                right = r_flat.normalized()
        except Exception:
            pass

    try:
        # Adaptive gentle base step scaled cleanly so both 0.7m tables and 15m villas walk smoothly!
        vmin, vmax, _ = _v23_scene_bounds(_v24_hero_meshes(ctx, include_trees=False))
        span = vmax - vmin
        base_speed = max(0.03, min(0.16, max(span.x, span.y, span.z) * 0.016))
        loc = rv3d.view_location.copy()
        if abs(mx) > 1e-4 or abs(my) > 1e-4 or abs(mz) > 1e-4:
            rv3d.view_location = (
                loc
                + right * (float(mx) * base_speed)
                + fwd * (float(my) * base_speed)
                + Vector((0.0, 0.0, float(mz) * base_speed * 0.70))
            )
        if abs(yaw) > 1e-4:
            rot_z = Euler((0.0, 0.0, math.radians(float(yaw) * 3.0)), "XYZ").to_quaternion()
            rv3d.view_rotation = rot_z @ rv3d.view_rotation
        area.tag_redraw()
    except Exception:
        pass
    return True, "Walk"


def _v23_walk_step(ctx, area, action):
    rv3d = None
    if area and area.type == "VIEW_3D" and getattr(area, "spaces", None) and area.spaces.active:
        rv3d = getattr(area.spaces.active, "region_3d", None)

    if action == "enter":
        if rv3d is not None:
            try:
                rv3d.view_perspective = "PERSP"
                hero = _v24_hero_meshes(ctx, include_trees=False)
                vmin, vmax, center = _v23_scene_bounds(hero)
                span = vmax - vmin
                rv3d.view_distance = max(0.7, min(2.4, max(span.x, span.y, span.z) * 0.35))
                rv3d.view_location = Vector((center.x, vmin.y - 1.2, vmin.z + min(1.65, max(0.35, span.z * 0.35))))
            except Exception:
                pass
        return True, "Walk Mode ON"

    if action == "exit":
        _invoke_operator("view3d.view_all", {}, prefer_exec=True)
        return True, "Walk Mode OFF"

    if action == "focus":
        _invoke_operator("view3d.view_selected", {}, prefer_exec=True)
        return True, "Focused"

    vec_map = {
        "forward": (0.0, 1.5, 0.0, 0.0), "back": (0.0, -1.5, 0.0, 0.0),
        "right": (1.5, 0.0, 0.0, 0.0), "left": (-1.5, 0.0, 0.0, 0.0),
        "up": (0.0, 0.0, 1.2, 0.0), "down": (0.0, 0.0, -1.2, 0.0),
        "turn_left": (0.0, 0.0, 0.0, 2.5), "turn_right": (0.0, 0.0, 0.0, -2.5),
    }
    if action in vec_map:
        mx, my, mz, yaw = vec_map[action]
        _v24_walk_vec(ctx, area, mx, my, mz, yaw)
    return True, f"Walk: {action.replace('_', ' ').title()}"


def _v23_create_realistic_tree(ctx, cmd_low):
    _v18_ensure_object_mode(ctx)
    height = max(1.8, min(18.0, _v18_parse_float(cmd_low, "height", _v18_parse_float(cmd_low, "size", 4.6))))
    loc = _v18_parse_vec3_after(cmd_low, "at") or (0.0, 0.0, 0.0)
    is_pine = "pine" in cmd_low or "cypress" in cmd_low

    bm_wood = bmesh.new()
    trunk_h = height * (0.34 if is_pine else 0.50)
    r_base = height * 0.055
    r_top = r_base * 0.48

    def _add_tapered_limb(bm, p0, p1, r0, r1, segs=8):
        dv = p1 - p0
        ln = math.sqrt(dv.x * dv.x + dv.y * dv.y + dv.z * dv.z)
        if ln < 1e-4:
            return
        uz = Vector((dv.x / ln, dv.y / ln, dv.z / ln))
        ref = Vector((1.0, 0.0, 0.0)) if abs(uz.z) > 0.9 else Vector((0.0, 0.0, 1.0))
        ux = Vector((uz.y * ref.z - uz.z * ref.y, uz.z * ref.x - uz.x * ref.z, uz.x * ref.y - uz.y * ref.x))
        ux_l = max(1e-6, math.sqrt(ux.x * ux.x + ux.y * ux.y + ux.z * ux.z))
        ux = Vector((ux.x / ux_l, ux.y / ux_l, ux.z / ux_l))
        uy = Vector((uz.y * ux.z - uz.z * ux.y, uz.z * ux.x - uz.x * ux.z, uz.x * ux.y - uz.y * ux.x))
        ring0, ring1 = [], []
        for s in range(segs):
            th = 2.0 * math.pi * s / float(segs)
            ct, st = math.cos(th), math.sin(th)
            off = Vector((ux.x * ct + uy.x * st, ux.y * ct + uy.y * st, ux.z * ct + uy.z * st))
            ring0.append(bm.verts.new((p0.x + off.x * r0, p0.y + off.y * r0, p0.z + off.z * r0)))
            ring1.append(bm.verts.new((p1.x + off.x * r1, p1.y + off.y * r1, p1.z + off.z * r1)))
        for s in range(segs):
            sn = (s + 1) % segs
            bm.faces.new((ring0[s], ring0[sn], ring1[sn], ring1[s]))
        bm.faces.new(list(reversed(ring0)))
        bm.faces.new(list(ring1))

    _add_tapered_limb(bm_wood, Vector((0.0, 0.0, 0.0)), Vector((0.0, 0.0, trunk_h)), r_base, r_top, segs=10)

    canopy_centers = []
    if is_pine:
        for tier in range(5):
            tz = trunk_h * 0.72 + tier * (height * 0.15)
            rad = height * (0.28 - tier * 0.045)
            canopy_centers.append((0.0, 0.0, tz, max(0.28, rad)))
    else:
        n_branches = 6
        for b in range(n_branches):
            ang = math.radians(b * (360.0 / n_branches) + 14.0)
            b_start_z = trunk_h * (0.62 + 0.07 * (b % 3))
            b_len = height * (0.26 + 0.04 * (b % 2))
            bx = math.cos(ang) * b_len
            by = math.sin(ang) * b_len
            bz = b_start_z + b_len * 0.72
            _add_tapered_limb(
                bm_wood,
                Vector((0.0, 0.0, b_start_z)),
                Vector((bx, by, bz)),
                r_top * 0.74,
                r_top * 0.25,
                segs=7,
            )
            canopy_centers.append((bx * 0.85, by * 0.85, bz + height * 0.03, height * 0.18))
            canopy_centers.append((bx * 1.12, by * 1.12, bz + height * 0.08, height * 0.14))
        canopy_centers.append((0.0, 0.0, trunk_h + height * 0.24, height * 0.23))
        canopy_centers.append((0.0, 0.0, trunk_h + height * 0.36, height * 0.17))

    bmesh.ops.recalc_face_normals(bm_wood, faces=bm_wood.faces)
    trunk_obj = _v18_link_bm(ctx, "Tree_Trunk", bm_wood, loc=loc, smooth=True)
    _v18_apply_procedural_pbr(trunk_obj, "wood")

    bm_leaf = bmesh.new()
    for cidx, (cx, cy, cz, cr) in enumerate(canopy_centers):
        ret = bmesh.ops.create_icosphere(bm_leaf, subdivisions=2, radius=cr)
        for v in (ret.get("verts", ()) if isinstance(ret, dict) else ()):
            bump = 1.0 + 0.22 * math.sin(v.co.x * 9.0 + cidx) * math.cos(v.co.y * 9.0 - cidx)
            v.co.x = v.co.x * bump + cx
            v.co.y = v.co.y * bump + cy
            v.co.z = v.co.z * (bump * 0.78) + cz
    bmesh.ops.recalc_face_normals(bm_leaf, faces=bm_leaf.faces)
    leaf_obj = _v18_link_bm(ctx, "Tree_Canopy", bm_leaf, loc=(0.0, 0.0, 0.0), smooth=True)
    _v18_apply_procedural_pbr(leaf_obj, "grass")
    try:
        leaf_obj.parent = trunk_obj
        leaf_obj.location = Vector((0.0, 0.0, 0.0))
    except Exception:
        leaf_obj.location = Vector(loc)
    _v18_set_active(ctx, trunk_obj, exclusive=True)
    _push_undo("Add Tree")
    return True, f"Added {trunk_obj.name} ({height:g}m)"


def _v23_exec_engineering_modes(ctx, area, q_clean):
    global _V26_XRAY_LEVEL
    # 1. Adaptive Collision-Aware Exploded View
    if q_clean in ("reset explode", "unexplode", "assemble", "collapse parts", "reset exploded"):
        return _v23_reset_explode(ctx)
    if q_clean in ("explode all", "exploded all"):
        return _v23_explode(ctx, 1.35, force_all=True, scope="all")
    if q_clean in ("explode selected", "explode group"):
        return _v23_explode(ctx, 1.35, force_all=False, scope="selected")
    if re.match(r"^(?:explode|exploded view)(?:\s+\d+(?:\.\d+)?)?$", q_clean):
        m_f = re.search(r"(\d+(?:\.\d+)?)", q_clean)
        fac = float(m_f.group(1)) if m_f else 1.35
        return _v23_explode(ctx, fac, force_all=False, scope="selected")

    # 2. Adaptive Section Cut (X / Y / Z / Flip / Reset)
    if q_clean in ("reset section", "clear section", "remove section", "section off"):
        return _v23_reset_section(ctx)
    if q_clean in ("flip section", "invert section", "reverse section"):
        ax = _V23_SECTION_STATE.get("axis") or "X"
        return _v23_apply_section(ctx, ax, flip=not _V23_SECTION_STATE.get("flip", False))
    m_sec = re.match(r"^(?:section|section cut|cut section)(?:\s+([xyz]))?$", q_clean)
    if m_sec:
        ax = (m_sec.group(1) or "X").upper()
        return _v23_apply_section(ctx, ax, flip=False)

    # 3. Adaptive Clear-Glass X-Ray Cycle
    if q_clean in ("transparent view", "transparent mode", "toggle transparent", "glass xray", "clear glass"):
        return _v26_cycle_transparent(ctx, area)

    # 4. Parts & Measurements Inspector
    if q_clean in ("parts list", "parts report", "show parts", "measurements", "part sizes"):
        return _v23_export_parts_report(ctx)

    # 5. Native BUILD Modifier Step Player
    if q_clean in ("play build", "build player", "step player", "replay build", "build it"):
        return _v23_start_build_player(ctx)
    if q_clean in ("stop build", "show all parts", "unhide all", "reset build player"):
        _v24_unisolate_all(ctx, area)
        return _v23_stop_build_player(ctx)
    if q_clean in ("pause build", "resume build"):
        return _v24_build_player_control(ctx, "pause_toggle")
    if q_clean in ("next build step", "build next"):
        return _v24_build_player_control(ctx, "next")
    if q_clean in ("prev build step", "previous build step", "build prev"):
        return _v24_build_player_control(ctx, "prev")
    m_bsp = re.match(r"^build speed\s+(\d+(?:\.\d+)?)$", q_clean)
    if m_bsp:
        return _v24_build_player_control(ctx, "speed", float(m_bsp.group(1)))

    # 6. Adaptive Mechanical Hinges
    if q_clean in ("toggle fold", "fold toggle", "fold unfold"):
        return _v25_set_fold(ctx, fold_on=not _V25_HINGE_STATE["folded"])
    if q_clean in ("fold", "fold legs", "fold table", "fold flat", "open doors"):
        return _v25_set_fold(ctx, fold_on=True, fraction=1.0)
    if q_clean in ("unfold", "unfold legs", "unfold table", "open legs", "close doors"):
        return _v25_set_fold(ctx, fold_on=False)
    if q_clean in ("reset hinges", "clear hinges"):
        return _v25_reset_hinges(ctx, unlink_pivots=True)
    m_fdeg = re.match(r"^fold\s+(\d+(?:\.\d+)?)$", q_clean)
    if m_fdeg:
        deg = max(0.0, min(90.0, float(m_fdeg.group(1))))
        return _v25_set_fold(ctx, fold_on=(deg > 1.0), fraction=deg / 90.0)

    # 7. Adaptive Structural Stress Test Heatmap
    if q_clean in ("clear stress", "reset stress", "stress off", "stop stress"):
        return _v25_clear_stress_test(ctx, area)
    if q_clean.startswith("stress test") or q_clean.startswith("kneeling test"):
        m_kg = re.search(r"(\d+(?:\.\d+)?)", q_clean)
        kg = float(m_kg.group(1)) if m_kg else 0.0
        spot = "leg" if "leg" in q_clean else ("edge" if ("edge" in q_clean or "cup" in q_clean) else "center")
        return _v25_run_stress_test(ctx, area, load_kg=kg, spot=spot)

    # 8. Locked Gyroscope VCam
    if q_clean in ("vcam", "gyro camera", "virtual camera", "vcam on", "start vcam"):
        return _v25_vcam_control(ctx, area, "enter")
    if q_clean in ("vcam off", "exit vcam", "stop vcam"):
        return _v25_vcam_control(ctx, area, "exit")
    if q_clean in ("vcam rec", "record camera"):
        return _v25_vcam_control(ctx, area, "rec_start")

    # 9. Adaptive Floor Plan View (Z-Histogram Cavity Cut + Top View + Frame Target)
    if q_clean in ("floor plan", "floor plan view", "plan view"):
        ok_s, lbl_s = _v23_apply_section(ctx, "Z", flip=False, adaptive_floor=True)
        _invoke_operator("view3d.view_axis", {"type": "TOP"}, prefer_exec=True)
        hero = _v26_primary_target_cluster(ctx) or _v24_hero_meshes(ctx, include_trees=False)
        if hero:
            for o in list(ctx.view_layer.objects):
                try: o.select_set(o in hero)
                except Exception: pass
            _invoke_operator("view3d.view_selected", {}, prefer_exec=True)
        else:
            _invoke_operator("view3d.view_all", {}, prefer_exec=True)
        return True, f"Adaptive Floor Plan ({lbl_s})"

    # 10. Walk Navigation Mode
    walk_map = {
        "walk mode": "enter", "walk enter": "enter", "start walk": "enter",
        "walk exit": "exit", "exit walk": "exit", "stop walk": "exit",
        "walk focus": "focus",
        "walk forward": "forward", "walk back": "back", "walk backward": "back",
        "walk left": "left", "walk right": "right",
        "walk up": "up", "walk down": "down",
        "turn left": "turn_left", "turn right": "turn_right",
    }
    if q_clean in walk_map:
        return _v23_walk_step(ctx, area, walk_map[q_clean])

    # 11. 3D Print .STL Export
    if q_clean in ("export stl", "3d print", "export 3d print", "save stl"):
        return _v23_export_stl(ctx)

    # 12. Smart Camera Aim vs Auto Camera View Switch
    if q_clean in ("view camera center", "open camera view"):
        return _v23_camera_look_at(ctx, area=area, target_vec=None, auto_reposition=True, switch_to_cam_view=True)
    if q_clean in ("camera look at center", "frame camera", "aim camera", "point camera at center", "camera frame all"):
        return _v23_camera_look_at(ctx, area=area, target_vec=None, auto_reposition=True, switch_to_cam_view=False)
    m_cam_pt = re.match(r"^(?:point camera at|camera look at)\s+(-?\d+(?:\.\d+)?)\s+(-?\d+(?:\.\d+)?)\s+(-?\d+(?:\.\d+)?)$", q_clean)
    if m_cam_pt:
        pt = (float(m_cam_pt.group(1)), float(m_cam_pt.group(2)), float(m_cam_pt.group(3)))
        return _v23_camera_look_at(ctx, area=area, target_vec=pt, auto_reposition=False, switch_to_cam_view=False)

    # 13. Realistic Procedural Multi-Branch Tree
    if re.match(r"^(?:add|create|plant|make)\s+(?:a\s+)?(?:pine\s+|oak\s+|cypress\s+)?tree\b", q_clean):
        return _v23_create_realistic_tree(ctx, q_clean)

    # 14. Full Reset All Modes
    if q_clean in ("reset views", "reset modes", "reset inspect", "reset all views"):
        _V26_XRAY_LEVEL = 0
        _v23_stop_build_player(ctx)
        _v25_clear_stress_test(ctx, area)
        _v25_reset_hinges(ctx, unlink_pivots=True)
        _v25_vcam_control(ctx, area, "exit")
        _v24_unisolate_all(ctx, area)
        _v23_reset_explode(ctx)
        _v23_reset_section(ctx)
        _v18_clear_highlight(area)
        if area and area.spaces.active:
            try:
                area.spaces.active.shading.show_xray = False
                area.spaces.active.shading.xray_alpha = 0.5
                area.spaces.active.shading.show_backface_culling = False
                rv3d = getattr(area.spaces.active, "region_3d", None)
                if rv3d is not None:
                    rv3d.view_perspective = "PERSP"
                    rv3d.view_rotation = Euler((math.radians(62.0), 0.0, math.radians(38.0)), "XYZ").to_quaternion()
            except Exception:
                pass
        _invoke_operator("view3d.view_all", {}, prefer_exec=True)
        return True, "All Modes Reset"

    return False, ""

def _exec_natural_operator(ctx, area, raw_query):
    raw_fixed = _v18_normalize_query(raw_query)
    if not raw_fixed:
        return False, ""
    ok_v18, lbl_v18 = _v18_exec_extensions(ctx, area, raw_fixed)
    if ok_v18:
        return True, lbl_v18

    q = re.sub(r"[^a-z0-9.+-]+", " ", str(raw_fixed or "").lower()).strip()
    if not q:
        return False, ""

    # Apply custom user JSON aliases if present
    custom = _load_custom_aliases()
    if q in custom:
        q = custom[q].lower().strip()

    q_clean = re.sub(r"\b(a|an|the|please|me|blender|this|these|those)\b", " ", q)
    q_clean = re.sub(r"\s+", " ", q_clean).strip()

    # Zoom with custom step ("zoom in 5", "zoom out 6")
    m_zm = re.match(r"^zoom\s+(in|out)(?:\s+(\d+))?$", q_clean)
    if m_zm:
        steps = int(m_zm.group(2)) if m_zm.group(2) else 4
        delta = steps if m_zm.group(1) == "in" else -steps
        ok, _ = _invoke_operator("view3d.zoom", {"delta": delta})
        if ok:
            return True, f"Zoom {m_zm.group(1).title()} {steps}"

    # -1. V23 Stage 1 Engineering & Inspection Modes (Explode, Section, Parts, Build Player, Walk, STL, Tree, Camera Aim)
    ok, lbl = _v23_exec_engineering_modes(ctx, area, q_clean)
    if ok:
        return True, lbl

    # 0. V22 Full-Blender Domains (Rigging, Animation, UV, Sculpt, Render, Smart Bevel/Subdivide/Inset)
    ok, lbl = _v22_exec_full_blender_domains(ctx, area, q_clean)
    if ok:
        return True, lbl

    # 1. Layer 4: Workspaces, Properties Tabs, Go Back, Collections, Scene Objects, Reset All
    ok, lbl = _exec_navigation_or_scene(ctx, area, q_clean)
    if ok:
        return True, lbl

    # 2. Layer 3: Live RNA Modifiers & Parameter Control
    ok, lbl = _exec_modifier_command(ctx, q_clean)
    if ok:
        return True, lbl

    # 3. Layer 5a: Relative Modeling & Bounding-Box Alignment
    ok, lbl = _exec_relative_and_alignment(ctx, q_clean)
    if ok:
        return True, lbl

    # 4. Layer 5b: Plain-English Shape Intents & Quick Materials
    ok, lbl = _exec_plain_english_shape_and_color(ctx, q_clean)
    if ok:
        return True, lbl

    # 5. Layer 5c: Camera-Aware bmesh Smart Selections (holes, diagonal, bottom/top/last N)
    ok, lbl = _exec_bmesh_smart_select(ctx, area, q_clean)
    if ok:
        return True, lbl

    # Normalize create/make -> add for primitive/operator aliases
    q_alias = q_clean
    if q_alias.startswith("create ") or q_alias.startswith("make ") or q_alias.startswith("build "):
        q_alias = "add " + q_alias.split(" ", 1)[1]

    # Quick mode & shading checks
    if q_alias in ("edit mode", "object mode", "toggle mode"):
        obj = ctx.active_object
        if obj and obj.type == "MESH":
            target = "EDIT" if q_alias == "edit mode" else ("OBJECT" if q_alias == "object mode" else ("OBJECT" if ctx.mode == "EDIT_MESH" else "EDIT"))
            _push_nav("mode", "EDIT" if ctx.mode == "EDIT_MESH" else "OBJECT")
            bpy.ops.object.mode_set(mode=target)
            return True, f"{target.title()} Mode"
    if q_alias in ("wireframe", "solid", "material", "material preview", "rendered"):
        if area and area.spaces.active:
            m = "MATERIAL" if "material" in q_alias else q_alias.upper()
            area.spaces.active.shading.type = m
            return True, f"{m.title()} View"
    if q_alias in ("x ray", "xray", "toggle x ray"):
        if area and area.spaces.active:
            sh = area.spaces.active.shading
            sh.show_xray = not sh.show_xray
            return True, "X-Ray"
    if q_alias in ("sidebar", "side bar", "properties panel"):
        if area and area.spaces.active:
            area.spaces.active.show_region_ui = not area.spaces.active.show_region_ui
            return True, "Sidebar"
    if q_alias in ("toolbar", "tool bar"):
        if area and area.spaces.active:
            area.spaces.active.show_region_toolbar = not area.spaces.active.show_region_toolbar
            return True, "Toolbar"
    if q_alias in ("vertex", "vertex mode", "vertices"):
        if _ensure_edit_mode(ctx):
            ctx.tool_settings.mesh_select_mode = (True, False, False)
            return True, "Vertex Mode"
    if q_alias in ("edge", "edge mode", "edges"):
        if _ensure_edit_mode(ctx):
            ctx.tool_settings.mesh_select_mode = (False, True, False)
            return True, "Edge Mode"
    if q_alias in ("face", "face mode", "faces"):
        if _ensure_edit_mode(ctx):
            ctx.tool_settings.mesh_select_mode = (False, False, True)
            return True, "Face Mode"

    # 6. Exact alias hit
    if q_alias in _VOICE_ALIASES:
        idname, props = _VOICE_ALIASES[q_alias]
        if idname == "object.delete" and ctx.mode == "EDIT_MESH":
            idname, props = "wm.call_menu", {"name": "VIEW3D_MT_edit_mesh_delete"}
        elif idname == "wm.call_menu" and props.get("name") == "VIEW3D_MT_add" and ctx.mode == "EDIT_MESH":
            props = {"name": "VIEW3D_MT_mesh_add"}
        elif idname == "mesh.spin":
            _ensure_edit_mode(ctx)
            if _set_tool("builtin.spin"):
                return True, "Spin Tool"
        elif idname == "mesh.subdivide":
            _ensure_edit_mode(ctx)
        ok, lbl = _invoke_operator(idname, props)
        if ok:
            _track_active_object(ctx)
            return True, lbl

    # 7. Dynamic search across ALL ~2,500+ REAL registered Blender 5.3 operators across ALL tabs & areas!
    # Strip trailing numeric argument for name matching, then bind it dynamically to live RNA params!
    q_op_search = re.sub(r"\s+-?\d+(?:\.\d+)?$", "", q_alias).strip() or q_alias
    q_words = set(q_op_search.split())
    # Ignore long casual non-command chatter (6+ words with no exact match)
    if len(q_words) > 6:
        return False, ""

    index = _build_operator_index()
    mode_pref_mod = (
        "mesh" if ctx.mode == "EDIT_MESH"
        else ("sculpt" if ctx.mode == "SCULPT"
        else ("pose" if ctx.mode == "POSE"
        else ("armature" if ctx.mode == "EDIT_ARMATURE"
        else "object")))
    )

    candidates = []
    for norm_label, norm_op, combo, desc, idname, label, mod_name in index:
        score = 0.0
        if q_op_search == norm_label or q_op_search == norm_op or q_op_search == combo:
            score = 1.05
        elif q_op_search == idname.replace(".", " "):
            score = 1.05
        elif len(q_op_search) >= 4 and (norm_label.startswith(q_op_search + " ") or combo.startswith(q_op_search + " ")):
            score = 0.90
        elif q_words and q_words.issubset(set(combo.split())):
            score = 0.87
        elif q_words and len(q_words) >= 2 and q_words.issubset(set(norm_label.split())):
            score = 0.85
        elif len(q_op_search) >= 5:
            ratio = difflib.SequenceMatcher(None, q_op_search, norm_label).ratio()
            if ratio >= 0.82:
                score = ratio * 0.90

        if score < 0.80:
            continue

        if mod_name == mode_pref_mod:
            score += 0.08
        elif mod_name in ("view3d", "transform", "wm", "ed", "uv", "anim", "render", "node"):
            score += 0.03
        candidates.append((score, idname, label, mod_name))

    candidates.sort(key=lambda item: item[0], reverse=True)
    for score, idname, label, mod_name in candidates[:12]:
        op = _resolve_op(idname)
        if op is None:
            continue
        dyn_kwargs = _extract_dynamic_op_kwargs(op, q_clean)
        if mod_name in ("mesh", "uv") and ctx.mode == "EDIT_MESH":
            _ensure_edit_has_selection(ctx)
        ok, invoked_lbl = _invoke_operator(idname, dyn_kwargs, prefer_exec=bool(dyn_kwargs))
        if ok:
            _track_active_object(ctx)
            _push_undo(invoked_lbl or label)
            return True, invoked_lbl or label

    return False, ""


def _dispatch_command(cmd):
    ov = _get_target_override()
    if not ov:
        return False
    area = ov["area"]
    kind = str(cmd.get("type", "")).lower()

    if kind == "_batch_start":
        _BATCH_STATE["active"] = True
        _BATCH_STATE["batch_id"] = str(cmd.get("batch_id", ""))
        _BATCH_STATE["total"] = int(cmd.get("total", 0))
        _BATCH_STATE["done"] = 0
        _BATCH_STATE["errors"] = 0
        _BATCH_STATE["t0"] = time.monotonic()
        _write_status(f"PROG|Building 0/{_BATCH_STATE['total']}...")
        return False

    if kind == "_batch_end":
        elapsed = max(0.01, time.monotonic() - _BATCH_STATE["t0"])
        done = _BATCH_STATE["done"]
        total = _BATCH_STATE["total"]
        errs = _BATCH_STATE["errors"]
        _BATCH_STATE["active"] = False
        _v18_prune_orphans()
        with bpy.context.temp_override(**ov):
            try:
                bpy.context.view_layer.update()
            except Exception:
                pass
            try:
                bpy.ops.ed.undo_push(message=f"BF Batch ({done} steps)")
            except Exception:
                pass
        err_s = f" ({errs} err)" if errs else ""
        _write_status(f"OK|Batch {done}/{total}{err_s} in {elapsed:.1f}s")
        try:
            area.tag_redraw()
        except Exception:
            pass
        return True

    ok = False
    label = ""
    heavy = False
    obj_name = ""

    with bpy.context.temp_override(**ov):
        ctx = bpy.context
        _track_active_object(ctx)
        if kind == "parts_report":
            ok, label = _v23_export_parts_report(ctx)
        elif kind == "isolate_obj":
            ok, label = _v24_isolate_object(ctx, area, cmd.get("obj_name", ""))
        elif kind == "unisolate_all":
            ok, label = _v24_unisolate_all(ctx, area)
        elif kind == "resize_part":
            ok, label = _v24_resize_part(ctx, cmd.get("obj_name", ""), cmd.get("w_mm", 100), cmd.get("d_mm", 100), cmd.get("h_mm", 100))
        elif kind == "walk_vec":
            ok, label = _v24_walk_vec(ctx, area, cmd.get("mx", 0.0), cmd.get("my", 0.0), cmd.get("mz", 0.0), cmd.get("yaw", 0.0))
            return False
        elif kind == "build_ctrl":
            ok, label = _v24_build_player_control(ctx, cmd.get("action", "stop"), cmd.get("speed", None))
        elif kind == "stress_test":
            ok, label = _v25_run_stress_test(ctx, area, cmd.get("load_kg", 100.0), cmd.get("spot", "center"))
            heavy = True
        elif kind == "clear_stress":
            ok, label = _v25_clear_stress_test(ctx, area)
        elif kind == "vcam_ctrl":
            ok, label = _v25_vcam_control(ctx, area, cmd.get("action", "exit"))
        elif kind == "vcam_pose":
            ok, label = _v25_vcam_pose(ctx, area, cmd.get("pitch", 0.0), cmd.get("yaw", 0.0), cmd.get("roll", 0.0), bool(cmd.get("rec", False)))
            return False
        elif kind == "vcam_dolly":
            ok, label = _v26_vcam_dolly(ctx, area, cmd.get("fwd", 0.0), cmd.get("right", 0.0), cmd.get("up", 0.0))
            return False
        elif kind == "explode_ctrl":
            sc = str(cmd.get("scope", "selected")).lower()
            if sc == "reset":
                ok, label = _v23_reset_explode(ctx)
            else:
                ok, label = _v23_explode(ctx, cmd.get("factor", 1.35), force_all=(sc == "all"), scope=sc)
        elif kind == "move_part":
            ok, label = _v26_move_part(ctx, cmd.get("obj_name", ""), cmd.get("dx", 0.0), cmd.get("dy", 0.0), cmd.get("dz", 0.0))
        elif kind == "rotate_part":
            ok, label = _v26_rotate_part(ctx, cmd.get("obj_name", ""), cmd.get("rx", 0.0), cmd.get("ry", 0.0), cmd.get("rz", 0.0))
        elif kind == "hinge_ctrl":
            ok, label = _v26_hinge_control(ctx, cmd.get("action", "toggle"), cmd.get("scope", "all"), cmd.get("kind", "auto"))
        elif kind == "image_3d":
            ok, label = _v26_image_to_3d(
                ctx, area, cmd.get("mode", "ref_plane"),
                cmd.get("front_png", ""), cmd.get("side_png", ""),
                cmd.get("front_grid", ""), cmd.get("side_grid", ""),
                cmd.get("axis", "FRONT"),
            )
            heavy = True
        elif kind == "highlight_obj":
            _v24_unisolate_all(ctx, area)
            ok, label = _v18_highlight_object(ctx, area, cmd.get("obj_name", ""))
            heavy = True
        elif kind == "clear_highlight":
            _v18_clear_highlight(area)
            ok, label = True, "Highlight cleared"
        elif kind == "rebuild_obj":
            ok, label = _v18_rebuild_single_object(
                ctx, area, cmd.get("obj_name", ""), cmd.get("recipe", []), cmd.get("edited_step_id", -1)
            )
            heavy = True
        elif kind == "transform":
            ok, label = _exec_transform(ctx, cmd)
        elif kind == "shortcut":
            ok, label = _exec_real_keymap(
                ctx, area, cmd.get("key", ""),
                bool(cmd.get("ctrl", False)), bool(cmd.get("shift", False)), bool(cmd.get("alt", False)),
            )
        elif kind == "numpad":
            code = str(cmd.get("code", "")).upper()
            ok, label = _exec_real_keymap(
                ctx, area, f"NUM{code}",
                bool(cmd.get("ctrl", False)), bool(cmd.get("shift", False)), bool(cmd.get("alt", False)),
            )
        elif kind == "natural":
            q_str = str(cmd.get("query", ""))
            heavy = _v18_is_heavy_cmd(q_str.lower())
            ok, label = _exec_natural_operator(ctx, area, q_str)
            if ok and ctx.active_object is not None:
                _v18_record_recipe(ctx.active_object, q_str, cmd.get("step_id", -1))
        elif kind == "undo":
            ok, label = _invoke_operator("ed.undo", {})
        elif kind == "redo":
            ok, label = _invoke_operator("ed.redo", {})
        _track_active_object(ctx)
        if ctx.active_object is not None:
            obj_name = ctx.active_object.name

    step_id = cmd.get("step_id", -1)
    if step_id and int(step_id) > 0:
        _v18_emit_step_ack(step_id, cmd.get("batch_id", ""), obj_name, cmd.get("query", ""), ok, label)

    if _BATCH_STATE["active"]:
        _BATCH_STATE["done"] += 1
        if not ok:
            _BATCH_STATE["errors"] += 1
        if _BATCH_STATE["done"] % 50 == 0:
            _v18_prune_orphans()
        if _BATCH_STATE["done"] % 20 == 0:
            _write_status(f"PROG|Building {_BATCH_STATE['done']}/{_BATCH_STATE['total']}: {obj_name}")
    else:
        if ok and label:
            _write_status(f"OK|{label}")
        elif not ok:
            err_msg = label if label else str(cmd.get("query") or cmd.get("key") or "Not matched")
            _write_status(f"ERR|{err_msg}")
        try:
            area.tag_redraw()
        except Exception:
            pass
    return heavy


def _update_editor_mode_hint():
    global _LAST_EDITOR_HINT
    try:
        wm = getattr(bpy.context, "window_manager", None)
        if not wm:
            return
        hint = "VIEW_3D"
        for win in wm.windows:
            scr = getattr(win, "screen", None)
            if not scr:
                continue
            areas = list(getattr(scr, "areas", ()))
            if len(areas) == 1 and areas[0].type in ("PREFERENCES", "FILE_BROWSER"):
                hint = "TEXT_UI"
                break
            for a in areas:
                if a.type == "PREFERENCES" and a.width > 0 and a.height > 0:
                    has_v3d = any(x.type == "VIEW_3D" and x.width > 100 for x in areas)
                    if not has_v3d:
                        hint = "TEXT_UI"
                        break
        if hint != _LAST_EDITOR_HINT:
            _LAST_EDITOR_HINT = hint
            with open(_tmp_file("bf_editor_mode.txt"), "w", encoding="utf-8") as f:
                f.write(hint)
    except Exception:
        pass


def _poll_bf_queue():
    _update_editor_mode_hint()
    if not _BATCH_STATE["active"]:
        try:
            _v26_emit_active_part(bpy.context, haptic="none", force=False)
        except Exception:
            pass
    qpath = _tmp_file("bf_cmd_queue.jsonl")
    if os.path.exists(qpath):
        work_path = qpath + ".work"
        try:
            os.replace(qpath, work_path)
        except OSError:
            return _POLL_INTERVAL

        try:
            with open(work_path, "r", encoding="utf-8") as f:
                lines = f.readlines()
        except Exception:
            lines = []
        finally:
            try:
                os.remove(work_path)
            except OSError:
                pass

        for raw in lines:
            raw = raw.strip()
            if not raw:
                continue
            try:
                cmd = json.loads(raw)
            except Exception:
                continue
            if not isinstance(cmd, dict):
                continue
            if str(cmd.get("type", "")).lower() == "batch":
                bid = str(cmd.get("batch_id", "batch"))
                items = cmd.get("items", [])
                if items:
                    _PENDING_QUEUE.append({"type": "_batch_start", "batch_id": bid, "total": len(items)})
                    for sub in items:
                        if isinstance(sub, dict):
                            _PENDING_QUEUE.append({
                                "type": "natural",
                                "query": str(sub.get("cmd", "")),
                                "step_id": sub.get("step_id", -1),
                                "batch_id": bid,
                            })
                        else:
                            _PENDING_QUEUE.append({
                                "type": "natural",
                                "query": str(sub),
                                "step_id": -1,
                                "batch_id": bid,
                            })
                    _PENDING_QUEUE.append({"type": "_batch_end", "batch_id": bid, "total": len(items)})
            else:
                _PENDING_QUEUE.append(cmd)

    if _PENDING_QUEUE:
        t0 = time.monotonic()
        executed = 0
        while _PENDING_QUEUE and executed < _MAX_STEPS_PER_TICK:
            item = _PENDING_QUEUE.popleft()
            try:
                is_heavy = bool(_dispatch_command(item))
            except Exception as exc:
                is_heavy = True
                print(f"[BFBridge V18] Command error ({item}): {exc}")
            executed += 1
            if is_heavy or (time.monotonic() - t0) >= _MAX_TICK_BUDGET_SEC:
                break

    return _POLL_INTERVAL


def register():
    global _REGISTERED
    if _REGISTERED:
        return
    _REGISTERED = True
    try:
        with open(_tmp_file("bf_bridge_ready"), "w", encoding="utf-8") as f:
            f.write("1")
    except Exception:
        pass
    try:
        if not bpy.app.timers.is_registered(_poll_bf_queue):
            bpy.app.timers.register(_poll_bf_queue, first_interval=0.25, persistent=True)
        print("[BFBridge V16] 5-Layer RNA + bmesh Universal Voice Engine READY.")
    except Exception as exc:
        print(f"[BFBridge V16] Timer register error: {exc}")


def unregister():
    global _REGISTERED
    _REGISTERED = False
    _V23_BUILD_PLAYER["active"] = False
    try:
        if bpy.app.timers.is_registered(_v23_build_player_tick):
            bpy.app.timers.unregister(_v23_build_player_tick)
    except Exception:
        pass
    try:
        if bpy.app.timers.is_registered(_poll_bf_queue):
            bpy.app.timers.unregister(_poll_bf_queue)
    except Exception:
        pass
