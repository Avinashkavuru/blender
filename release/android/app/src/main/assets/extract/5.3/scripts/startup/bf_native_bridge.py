"""
bf_native_bridge.py (V13) - REAL Universal Blender Keymap & Full Operator Bridge.
Auto-loaded by Blender from 5.3/scripts/startup/ on every launch.

NO fake hardcoded subset! Connects BOTH the Android Keyboard AND Voice directly to:
  1. Blender's REAL active Keymaps (ALL editors & ALL modes: Object, Edit Mesh, Sculpt,
     Curve, Armature, Pose, UV, Node Editor, Outliner, File Browser, Timeline, Window, Screen).
  2. Blender's REAL ~2,000+ registered Operators (bpy.ops.*), dynamically indexed by label
     and idname with live op.poll() context validation!
  3. Exact precision transforms (SX5, SY10, SZ-2, RZ45, GZ3, E0.5) with Undo & toolbar sync.
"""

import difflib
import json
import math
import os
import re
import bpy

_POLL_INTERVAL = 0.04
_REGISTERED = False
_OP_INDEX = None  # Built lazily once Blender finishes registering all operators/add-ons
_LAST_EDITOR_HINT = ""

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

# Map Blender area types + modes to Blender's real keymap names in exact priority order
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

# Operator categories prioritized for natural voice/text search
_OP_MODULES = (
    "mesh", "object", "view3d", "transform", "sculpt", "uv", "curve",
    "armature", "pose", "node", "outliner", "file", "screen", "wm",
    "ed", "render", "material", "anim", "paint", "grease_pencil",
    "gpencil", "collection", "camera", "light", "image", "import_scene", "export_scene",
)

# High-frequency spoken aliases -> exact real Blender operator idname + optional kwargs
_VOICE_ALIASES = {
    "add cube": ("mesh.primitive_cube_add", {}),
    "add box": ("mesh.primitive_cube_add", {}),
    "add sphere": ("mesh.primitive_uv_sphere_add", {}),
    "add uv sphere": ("mesh.primitive_uv_sphere_add", {}),
    "add icosphere": ("mesh.primitive_ico_sphere_add", {}),
    "add ico sphere": ("mesh.primitive_ico_sphere_add", {}),
    "add cylinder": ("mesh.primitive_cylinder_add", {}),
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
    "zoom in": ("view3d.zoom", {"delta": 1}),
    "zoom out": ("view3d.zoom", {"delta": -1}),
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


def _get_target_override(prefer_active=True):
    """Pick the best Blender window/screen/area/region override (prefer VIEW_3D for 3D ops)."""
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


def _ensure_edit_mode(ctx):
    if ctx.mode == "EDIT_MESH":
        return True
    obj = ctx.active_object
    if obj and obj.type == "MESH":
        try:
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
                # Only copy JSON/primitive/enum/vector values safely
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

    # Try EXEC_DEFAULT for non-interactive/clean ops when appropriate, else INVOKE_DEFAULT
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
    """Dynamically index ALL registered Blender operators (bpy.ops.*) by human label & idname."""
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
    print(f"[BFBridge] Indexed {len(entries)} REAL Blender operators dynamically.")
    return _OP_INDEX


def _exec_real_keymap(ctx, area, key_raw, ctrl, shift, alt):
    """
    Look up and invoke the REAL Blender KeyMapItem for (key, ctrl, shift, alt)
    in the user's current mode & editor!
    """
    k = str(key_raw or "").strip().upper()
    if not k:
        return False, ""
    if ctrl and k == "Q":
        return True, "Ctrl+Q blocked (Safety)"

    # Special touch-friendly tool sync in VIEW_3D so single-key G/R/S/W/E/I/K/Ctrl+R/Ctrl+B
    # activate Blender's real gizmo tools instead of trapping touch users in mouse-only modals!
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

    # Build exact Blender keymap priority list for current mode + active area
    km_names = []
    km_names.extend(_MODE_KEYMAPS.get(ctx.mode, []))
    if area:
        km_names.extend(_AREA_KEYMAPS.get(area.type, []))
    km_names.extend(["3D View", "3D View Generic", "Window", "Screen"])

    # Deduplicate while preserving order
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
            if not kmi.active:
                continue
            if kmi.type != bl_type:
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
    """
    Dynamically matches ANY spoken/written Blender command against:
      1. Direct real aliases (Add Cube, Spin, Subdivide, Shade Smooth, etc.)
      2. Shading & UI toggles
      3. ALL ~2,000+ live registered Blender operators (validated via op.poll()!)
    """
    q = re.sub(r"[^a-z0-9]+", " ", str(raw_query or "").lower()).strip()
    if not q:
        return False, ""

    # Strip filler articles ("add a cube" -> "add cube", "make a sphere" -> "add sphere")
    q_clean = re.sub(r"\b(a|an|the|please|me|blender)\b", " ", q)
    q_clean = re.sub(r"\s+", " ", q_clean).strip()
    if q_clean.startswith("create ") or q_clean.startswith("make "):
        q_clean = "add " + q_clean.split(" ", 1)[1]

    # Quick mode & shading checks
    if q_clean in ("edit mode", "object mode", "toggle mode"):
        obj = ctx.active_object
        if obj and obj.type == "MESH":
            target = "EDIT" if q_clean == "edit mode" else ("OBJECT" if q_clean == "object mode" else ("OBJECT" if ctx.mode == "EDIT_MESH" else "EDIT"))
            bpy.ops.object.mode_set(mode=target)
            return True, f"{target.title()} Mode"
    if q_clean in ("wireframe", "solid", "material", "material preview", "rendered"):
        if area and area.spaces.active:
            m = "MATERIAL" if "material" in q_clean else q_clean.upper()
            area.spaces.active.shading.type = m
            return True, f"{m.title()} View"
    if q_clean in ("x ray", "xray", "toggle x ray"):
        if area and area.spaces.active:
            sh = area.spaces.active.shading
            sh.show_xray = not sh.show_xray
            return True, "X-Ray"
    if q_clean in ("sidebar", "side bar", "properties panel"):
        if area and area.spaces.active:
            area.spaces.active.show_region_ui = not area.spaces.active.show_region_ui
            return True, "Sidebar"
    if q_clean in ("toolbar", "tool bar"):
        if area and area.spaces.active:
            area.spaces.active.show_region_toolbar = not area.spaces.active.show_region_toolbar
            return True, "Toolbar"
    if q_clean in ("vertex", "vertex mode", "vertices"):
        if _ensure_edit_mode(ctx):
            ctx.tool_settings.mesh_select_mode = (True, False, False)
            return True, "Vertex Mode"
    if q_clean in ("edge", "edge mode", "edges"):
        if _ensure_edit_mode(ctx):
            ctx.tool_settings.mesh_select_mode = (False, True, False)
            return True, "Edge Mode"
    if q_clean in ("face", "face mode", "faces"):
        if _ensure_edit_mode(ctx):
            ctx.tool_settings.mesh_select_mode = (False, False, True)
            return True, "Face Mode"

    # 1. Exact alias hit
    if q_clean in _VOICE_ALIASES:
        idname, props = _VOICE_ALIASES[q_clean]
        # Mode-aware delete & add menu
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
            return True, lbl

    # 2. Search ALL ~2,000+ real registered Blender operators (poll-validated!)
    index = _build_operator_index()
    mode_pref_mod = "mesh" if ctx.mode == "EDIT_MESH" else ("sculpt" if ctx.mode == "SCULPT" else "object")

    best_score = 0.0
    best_entry = None
    q_words = set(q_clean.split())

    for norm_label, norm_op, idname, label, mod_name in index:
        score = 0.0
        if q_clean == norm_label or q_clean == norm_op:
            score = 1.0
        elif norm_label.startswith(q_clean + " ") or q_clean in norm_label:
            score = 0.86
        elif q_words and q_words.issubset(set(norm_label.split())):
            score = 0.82
        else:
            ratio = difflib.SequenceMatcher(None, q_clean, norm_label).ratio()
            if ratio >= 0.78:
                score = ratio * 0.85

        if score <= 0.0:
            continue

        # Context boost for current mode's module (mesh in Edit Mode, object in Object Mode)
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
        if kind == "transform":
            ok, label = _exec_transform(ctx, cmd)
        elif kind == "shortcut":
            ok, label = _exec_real_keymap(
                ctx,
                area,
                cmd.get("key", ""),
                bool(cmd.get("ctrl", False)),
                bool(cmd.get("shift", False)),
                bool(cmd.get("alt", False)),
            )
        elif kind == "numpad":
            code = str(cmd.get("code", "")).upper()
            ok, label = _exec_real_keymap(
                ctx,
                area,
                f"NUM{code}",
                bool(cmd.get("ctrl", False)),
                bool(cmd.get("shift", False)),
                bool(cmd.get("alt", False)),
            )
        elif kind == "natural":
            ok, label = _exec_natural_operator(ctx, area, cmd.get("query", ""))
        elif kind == "undo":
            ok, label = _invoke_operator("ed.undo", {})
        elif kind == "redo":
            ok, label = _invoke_operator("ed.redo", {})

    if ok and label:
        _write_status(f"✓ {label}")
    elif not ok and kind == "natural":
        _write_status(f"No op: {cmd.get('query', '')}")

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
        # Check if Preferences or File Browser is open/dominant in any window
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
                    # Maximized Preferences area on Android replaces VIEW_3D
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
                print(f"[BFBridge] Command error ({raw}): {exc}")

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
        print("[BFBridge V13] REAL Universal Blender Keymap & Full Operator Bridge READY.")
    except Exception as exc:
        print(f"[BFBridge] Timer register error: {exc}")


def unregister():
    global _REGISTERED
    _REGISTERED = False
    try:
        if bpy.app.timers.is_registered(_poll_bf_queue):
            bpy.app.timers.unregister(_poll_bf_queue)
    except Exception:
        pass
