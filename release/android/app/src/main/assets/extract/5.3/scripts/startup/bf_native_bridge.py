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

import difflib
import json
import math
import os
import re
import bpy
import bmesh
from mathutils import Vector

_POLL_INTERVAL = 0.04
_REGISTERED = False
_OP_INDEX = None
_LAST_EDITOR_HINT = ""
_CUSTOM_ALIASES_CACHE = None
_CUSTOM_ALIASES_MTIME = 0.0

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

_OP_MODULES = (
    "mesh", "object", "view3d", "transform", "sculpt", "uv", "curve",
    "armature", "pose", "node", "outliner", "file", "screen", "wm",
    "ed", "render", "material", "anim", "paint", "grease_pencil",
    "gpencil", "collection", "camera", "light", "image", "import_scene", "export_scene",
)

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


def _get_target_override():
    wm = getattr(bpy.context, "window_manager", None)
    if not wm:
        return None
    fallback = None
    for win in wm.windows:
        scr = win.screen
        if not scr:
            continue
        for area in scr.areas:
            region = next((r for r in area.regions if r.type == "WINDOW"), None)
            if region is None:
                continue
            ov = {"window": win, "screen": scr, "area": area, "region": region}
            if area.type == "VIEW_3D":
                return ov
            if fallback is None:
                fallback = ov
    return fallback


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


def _invoke_operator(idname, props=None):
    op = _resolve_op(idname)
    if op is None:
        return False, ""
    kwargs = dict(props or {})
    try:
        if not op.poll():
            return False, ""
    except Exception:
        pass

    label = idname.split(".", 1)[-1].replace("_", " ").title()
    try:
        rna = op.get_rna_type()
        if rna and getattr(rna, "name", ""):
            label = rna.name
    except Exception:
        pass

    try:
        res = op("INVOKE_DEFAULT", **kwargs)
        if res != {"CANCELLED"}:
            return True, label
    except Exception:
        pass
    try:
        res = op("EXEC_DEFAULT", **kwargs)
        if res != {"CANCELLED"}:
            return True, label
    except Exception:
        pass
    return False, ""


def _build_operator_index():
    global _OP_INDEX
    if _OP_INDEX is not None:
        return _OP_INDEX
    entries = []
    seen = set()
    for mod_name in _OP_MODULES:
        mod = getattr(bpy.ops, mod_name, None)
        if mod is None:
            continue
        for op_name in dir(mod):
            if op_name.startswith("_"):
                continue
            idname = f"{mod_name}.{op_name}"
            if idname in seen:
                continue
            seen.add(idname)
            try:
                op = getattr(mod, op_name)
                rna = op.get_rna_type()
                label = (getattr(rna, "name", "") or op_name.replace("_", " ")).strip()
            except Exception:
                label = op_name.replace("_", " ").strip()
            norm_label = re.sub(r"[^a-z0-9]+", " ", label.lower()).strip()
            norm_op = re.sub(r"[^a-z0-9]+", " ", op_name.lower()).strip()
            if norm_label:
                entries.append((norm_label, norm_op, idname, label, mod_name))
    _OP_INDEX = entries
    print(f"[BFBridge V16] Indexed {len(entries)} REAL Blender operators.")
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
    if ws_q in _WORKSPACE_ALIASES:
        # Don't hijack "shading" if user meant Shading Pie; allow "shading tab" or "go to shading"
        if ws_q != "shading" or ("tab" in q_clean or "workspace" in q_clean or "go to" in q_clean or "switch" in q_clean):
            target_ws = _WORKSPACE_ALIASES[ws_q]
            if target_ws in bpy.data.workspaces:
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
        if re.search(rf"\b(?:color|colour|material|make it|paint|set)\s+(?:it\s+)?{cname}\b", q_clean) or q_clean == f"{cname} material":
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


def _exec_natural_operator(ctx, area, raw_query):
    q = re.sub(r"[^a-z0-9.+-]+", " ", str(raw_query or "").lower()).strip()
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

    # 7. Dynamic search across ALL ~2,000+ real registered Blender operators!
    index = _build_operator_index()
    mode_pref_mod = "mesh" if ctx.mode == "EDIT_MESH" else ("sculpt" if ctx.mode == "SCULPT" else "object")

    best_score = 0.0
    best_entry = None
    q_words = set(q_alias.split())

    for norm_label, norm_op, idname, label, mod_name in index:
        score = 0.0
        if q_alias == norm_label or q_alias == norm_op:
            score = 1.0
        elif norm_label.startswith(q_alias + " ") or q_alias in norm_label:
            score = 0.86
        elif q_words and q_words.issubset(set(norm_label.split())):
            score = 0.82
        else:
            ratio = difflib.SequenceMatcher(None, q_alias, norm_label).ratio()
            if ratio >= 0.78:
                score = ratio * 0.85

        if score <= 0.0:
            continue

        if mod_name == mode_pref_mod:
            score += 0.08
        elif mod_name in ("view3d", "transform", "wm", "ed"):
            score += 0.03

        if score > best_score:
            op = _resolve_op(idname)
            try:
                if op is not None and op.poll():
                    best_score = score
                    best_entry = (idname, label)
            except Exception:
                pass

    if best_entry is not None and best_score >= 0.74:
        idname, label = best_entry
        ok, invoked_lbl = _invoke_operator(idname, {})
        if ok:
            _track_active_object(ctx)
            return True, invoked_lbl or label

    return False, ""


def _dispatch_command(cmd):
    ov = _get_target_override()
    if not ov:
        return
    area = ov["area"]
    kind = str(cmd.get("type", "")).lower()
    ok = False
    label = ""

    with bpy.context.temp_override(**ov):
        ctx = bpy.context
        _track_active_object(ctx)
        if kind == "transform":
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
            ok, label = _exec_natural_operator(ctx, area, cmd.get("query", ""))
        elif kind == "undo":
            ok, label = _invoke_operator("ed.undo", {})
        elif kind == "redo":
            ok, label = _invoke_operator("ed.redo", {})
        _track_active_object(ctx)

    if ok and label:
        _write_status(f"OK|{label}")
    elif not ok:
        err_msg = label if label else str(cmd.get("query") or cmd.get("key") or "Not matched")
        _write_status(f"ERR|{err_msg}")

    try:
        area.tag_redraw()
    except Exception:
        pass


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
                _dispatch_command(cmd)
            except Exception as exc:
                print(f"[BFBridge V16] Command error ({raw}): {exc}")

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
    try:
        if bpy.app.timers.is_registered(_poll_bf_queue):
            bpy.app.timers.unregister(_poll_bf_queue)
    except Exception:
        pass
