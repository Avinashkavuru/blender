# -*- coding: utf-8 -*-
"""
bf_native_bridge.py — Blender 5.3.0 Android Native Bridge (V18 + V17 Full Restore)
5-Layer RNA + bmesh Engine with:
  1. Chunked Native Fast Batch Queue (15-20 steps / 40ms tick, yields on heavy ops)
  2. RAM-Safe Batch Undo Grouping (single undo_push at batch end)
  3. Non-Destructive Object Recipe + Live Highlight Glow + Single-Object In-Place Rebuild
  4. 1-Command Smart Boolean Cutter (auto-apply + cutter cleanup)
  5. Procedural PBR Materials (stone, wood, water, brick, marble, grass) + Glow Emission
  6. Sky & World Lighting Presets (Nishita Sky + Sun 4.5 + Studio 3-point)
  7. Curved Pipe, Arch, Stairs N, Fuzzy Typo Auto-Fix + Telugu Bridge
  8. Full V17 Spatial & Modeling Commands: Size AxBxC, On Top of <obj>, Snap Under,
     Frame All, Apply Object Transform, Color <mat>, Add Sun/Camera, Inset, etc.
"""

import collections
import difflib
import json
import math
import os
import re
import tempfile
import time

try:
    import bpy
    import bmesh
    from mathutils import Vector, Matrix, Euler
except ImportError:
    bpy = None
    bmesh = None
    Vector = None
    Matrix = None
    Euler = None


BRIDGE_VERSION = "18.1"
TICK_INTERVAL_SEC = 0.04
MAX_STEPS_PER_TICK = 18
MAX_TICK_BUDGET_SEC = 0.028

_ACTIVE_BRIDGE_DIR = None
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
}
_RECIPES_CACHE = {}
_TIMER_REGISTERED = False


# ==============================================================================
# IPC DIRECTORY & FILE HELPERS
# ==============================================================================

def _candidate_dirs():
    cands = []
    env_custom = os.environ.get("BF_BRIDGE_DIR")
    if env_custom:
        cands.append(env_custom)
    env_tmp = os.environ.get("TMPDIR")
    if env_tmp:
        cands.append(env_tmp)
    cands.extend([
        "/data/user/0/org.blender.blender/cache",
        "/data/data/org.blender.blender/cache",
        tempfile.gettempdir(),
    ])
    seen = set()
    out = []
    for d in cands:
        if d and d not in seen:
            seen.add(d)
            out.append(d)
    return out


def _resolve_bridge_dir():
    global _ACTIVE_BRIDGE_DIR
    if _ACTIVE_BRIDGE_DIR and os.path.isdir(_ACTIVE_BRIDGE_DIR):
        return _ACTIVE_BRIDGE_DIR
    for d in _candidate_dirs():
        q = os.path.join(d, "bf_cmd_queue.jsonl")
        if os.path.exists(q):
            _ACTIVE_BRIDGE_DIR = d
            return d
    for d in _candidate_dirs():
        if os.path.isdir(d) and os.access(d, os.W_OK):
            _ACTIVE_BRIDGE_DIR = d
            return d
    fallback = tempfile.gettempdir()
    _ACTIVE_BRIDGE_DIR = fallback
    return fallback


def _tmp_file(name):
    return os.path.join(_resolve_bridge_dir(), name)


def _write_status(msg):
    try:
        path = _tmp_file("bf_status.txt")
        tmp_path = path + ".tmp"
        with open(tmp_path, "w", encoding="utf-8") as f:
            f.write(str(msg)[:300])
        os.replace(tmp_path, path)
    except Exception:
        pass


def _emit_step_ack(step_id, batch_id, obj_name, cmd, ok, msg, recipe_len=0):
    try:
        path = _tmp_file("bf_step_ack.jsonl")
        payload = {
            "step_id": int(step_id) if step_id is not None else -1,
            "batch_id": str(batch_id or ""),
            "obj_name": str(obj_name or ""),
            "cmd": str(cmd or ""),
            "ok": bool(ok),
            "msg": str(msg or "")[:180],
            "recipe_len": int(recipe_len),
            "ts": int(time.time() * 1000),
        }
        with open(path, "a", encoding="utf-8") as f:
            f.write(json.dumps(payload, ensure_ascii=False) + "\n")
    except Exception:
        pass


def _save_recipes_disk():
    try:
        path = _tmp_file("bf_recipes.json")
        tmp_path = path + ".tmp"
        with open(tmp_path, "w", encoding="utf-8") as f:
            json.dump(_RECIPES_CACHE, f, ensure_ascii=False)
        os.replace(tmp_path, path)
    except Exception:
        pass


def _record_recipe_step(obj, cmd_text, step_id=-1):
    if obj is None or not cmd_text:
        return 0
    try:
        raw = obj.get("bf_recipe_json", "[]")
        steps = json.loads(raw) if isinstance(raw, str) else []
        if not isinstance(steps, list):
            steps = []
    except Exception:
        steps = []
    steps.append({
        "step_id": int(step_id) if step_id is not None else -1,
        "cmd": str(cmd_text).strip(),
    })
    try:
        obj["bf_recipe_json"] = json.dumps(steps, ensure_ascii=False)
    except Exception:
        pass
    _RECIPES_CACHE[obj.name] = steps
    return len(steps)


# ==============================================================================
# LAYER 1: TELUGU BRIDGE + FUZZY TYPO AUTO-FIX NORMALIZER
# ==============================================================================

TELUGU_MAP = {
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

EXACT_TYPO_MAP = {
    "bavel": "bevel",
    "bevl": "bevel",
    "bevell": "bevel",
    "beval": "bevel",
    "widht": "width",
    "wdith": "width",
    "widh": "width",
    "heigth": "height",
    "hight": "height",
    "heigh": "height",
    "lenght": "length",
    "lenth": "length",
    "dept": "depth",
    "deph": "depth",
    "cyllinder": "cylinder",
    "cylnder": "cylinder",
    "cilinder": "cylinder",
    "cylider": "cylinder",
    "spher": "sphere",
    "spere": "sphere",
    "sphear": "sphere",
    "shere": "sphere",
    "cub": "cube",
    "cuub": "cube",
    "trous": "torus",
    "toruss": "torus",
    "extude": "extrude",
    "extrud": "extrude",
    "exrude": "extrude",
    "inest": "inset",
    "subdivde": "subdivide",
    "subdiv": "subdivide",
    "subd": "subdivide",
    "bolean": "boolean",
    "boolen": "boolean",
    "boolian": "boolean",
    "subract": "subtract",
    "subtrct": "subtract",
    "substract": "subtract",
    "unoin": "union",
    "intersec": "intersect",
    "interset": "intersect",
    "materal": "material",
    "matrial": "material",
    "materail": "material",
    "stares": "stairs",
    "stiars": "stairs",
    "stais": "stairs",
    "curvd": "curved",
    "curv": "curved",
    "pype": "pipe",
    "pip": "pipe",
    "arhc": "arch",
    "ach": "arch",
    "rotat": "rotate",
    "roate": "rotate",
    "rotatt": "rotate",
    "scael": "scale",
    "scal": "scale",
    "sacle": "scale",
    "moev": "move",
    "mve": "move",
    "duplicat": "duplicate",
    "duplcate": "duplicate",
    "smoth": "smooth",
    "smoothh": "smooth",
    "sunst": "sunset",
    "sunet": "sunset",
    "daylite": "daylight",
    "dayligth": "daylight",
    "moonlite": "moonlight",
    "moonligth": "moonlight",
    "gloden": "golden",
    "glden": "golden",
    "marbel": "marble",
    "marbl": "marble",
    "brik": "brick",
    "birck": "brick",
    "woter": "water",
    "watr": "water",
    "stne": "stone",
    "ston": "stone",
    "wod": "wood",
    "woood": "wood",
    "gras": "grass",
    "grss": "grass",
    "glw": "glow",
    "gloww": "glow",
    "solify": "solidify",
    "solidfy": "solidify",
    "miror": "mirror",
    "aray": "array",
    "deleet": "delete",
    "delet": "delete",
    "renam": "rename",
    "selct": "select",
    "selet": "select",
    "studoi": "studio",
    "studo": "studio",
    "lighs": "lights",
    "ligths": "lights",
    "oragne": "orange",
    "oraneg": "orange",
    "cayn": "cyan",
    "withe": "white",
    "wite": "white",
}

FUZZY_VOCAB = sorted(set([
    "add", "create", "cube", "sphere", "cylinder", "cone", "torus", "plane",
    "grid", "monkey", "circle", "stairs", "arch", "curved", "pipe", "camera",
    "light", "sun", "move", "grab", "rotate", "scale", "width", "height", "length",
    "depth", "radius", "size", "dimensions", "location", "bevel", "extrude",
    "inset", "subdivide", "solidify", "subsurf", "mirror", "array", "remesh",
    "decimate", "wireframe", "boolean", "subtract", "union", "intersect",
    "material", "color", "stone", "wood", "water", "brick", "marble", "grass",
    "metal", "gold", "silver", "chrome", "copper", "glass", "glow", "emission",
    "orange", "blue", "white", "cyan", "green", "purple", "yellow", "pink",
    "golden", "hour", "sunset", "daylight", "night", "moonlight", "studio",
    "lights", "smooth", "flat", "shade", "delete", "duplicate", "rename",
    "select", "deselect", "join", "parent", "origin", "apply", "transform",
    "clear", "scene", "undo", "redo", "edit", "object", "mode", "render",
    "save", "segments", "thickness", "angle", "roughness", "metallic",
    "ground", "under", "frame",
]))

_SKIP_FUZZY = {
    "with", "from", "into", "onto", "that", "this", "then", "than", "over",
    "under", "near", "back", "left", "right", "front", "top", "bottom",
    "mesh", "name", "step", "steps", "cube", "wall", "roof", "door", "post",
    "base", "body", "head", "pillar", "column", "floor", "tower", "bridge",
    "table", "chair", "lamp", "window", "frame", "ring", "ring1", "part",
}


def normalize_and_fix_typos(raw_cmd):
    if not raw_cmd:
        return ""
    text = str(raw_cmd).strip()
    if not text:
        return ""

    # 1. Telugu phrase/word replacement
    for k, v in TELUGU_MAP.items():
        if k in text:
            text = text.replace(k, " " + v + " ")

    text = re.sub(r"\s+", " ", text).strip()

    # 2. Protect object names after rename / select / on top of / under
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
        if clean in ("rename", "select", "delete_obj"):
            out.append(clean)
            preserve_next = True
            continue
        if clean == "of" and len(out) >= 2 and out[-2].lower() == "on" and out[-1].lower() == "top":
            out.append(tok)
            preserve_next = True
            continue

        # Context-aware "with" -> "width" fix (never breaks "Cut with cube")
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

        if clean in EXACT_TYPO_MAP:
            out.append(EXACT_TYPO_MAP[clean])
            continue

        if (
            len(clean) >= 4
            and clean.isalpha()
            and clean not in FUZZY_VOCAB
            and clean not in _SKIP_FUZZY
        ):
            matches = difflib.get_close_matches(clean, FUZZY_VOCAB, n=1, cutoff=0.82)
            if matches:
                out.append(matches[0])
                continue

        out.append(tok)

    # Handle Telugu SOV verb-at-end order (e.g. "cube add" -> "add cube")
    if len(out) >= 2 and out[-1].lower() in ("add", "delete", "move", "rotate", "scale"):
        out = [out[-1]] + out[:-1]
    return " ".join(out)


# ==============================================================================
# CONTEXT & SPATIAL HELPERS
# ==============================================================================

def _is_heavy_command(cmd_low):
    heavy_tokens = (
        "boolean", "cut with", "remesh", "subsurf", "subdivision",
        "stairs", "arch", "curved pipe", "clear scene", "golden hour",
        "sunset", "daylight", "moonlight", "studio lights", "extrude",
        "bevel", "inset", "subdivide", "solidify", "edit mode",
    )
    return any(t in cmd_low for t in heavy_tokens)


def _get_active_obj():
    if bpy is None:
        return None
    ctx = bpy.context
    obj = getattr(ctx, "active_object", None)
    if obj is None and getattr(ctx, "selected_objects", None):
        obj = ctx.selected_objects[0]
    return obj


def _set_active_and_select(obj, exclusive=True):
    if bpy is None or obj is None:
        return
    vl = bpy.context.view_layer
    if exclusive:
        for o in list(vl.objects):
            try:
                o.select_set(False)
            except Exception:
                pass
    try:
        obj.select_set(True)
    except Exception:
        pass
    try:
        vl.objects.active = obj
    except Exception:
        pass


def _ensure_object_mode():
    if bpy is None:
        return
    obj = _get_active_obj()
    if obj is not None and getattr(obj, "mode", "OBJECT") != "OBJECT":
        try:
            bpy.ops.object.mode_set(mode="OBJECT")
        except Exception:
            pass


def _link_mesh_object(name, bm, location=(0.0, 0.0, 0.0), smooth=False):
    mesh = bpy.data.meshes.new(name + "_Mesh")
    bm.normal_update()
    bm.to_mesh(mesh)
    bm.free()
    if smooth:
        for poly in mesh.polygons:
            poly.use_smooth = True
    obj = bpy.data.objects.new(name, mesh)
    obj.location = Vector(location)
    bpy.context.collection.objects.link(obj)
    _set_active_and_select(obj, exclusive=True)
    return obj


def _world_bbox_bounds(obj):
    bpy.context.view_layer.update()
    pts = [obj.matrix_world @ Vector(c) for c in obj.bound_box]
    xs = [p.x for p in pts]
    ys = [p.y for p in pts]
    zs = [p.z for p in pts]
    return (min(xs), max(xs), min(ys), max(ys), min(zs), max(zs))


def _find_reference_object(exclude_obj, named=None):
    if named:
        nl = named.strip().lower()
        for o in bpy.data.objects:
            if o != exclude_obj and o.name.lower() == nl:
                return o
    mesh_objs = [o for o in bpy.data.objects if o != exclude_obj and o.type == "MESH"]
    if mesh_objs:
        return mesh_objs[-1]
    return None


def _parse_float(text, key, default):
    m = re.search(r"\b" + key + r"\s*(?:=|:)?\s*(-?\d+(?:\.\d+)?)", text)
    if m:
        try:
            return float(m.group(1))
        except Exception:
            return default
    return default


def _parse_int(text, key, default):
    m = re.search(r"\b" + key + r"\s*(?:=|:)?\s*(\d+)", text)
    if m:
        try:
            return int(m.group(1))
        except Exception:
            return default
    return default


def _parse_vec3_after(text, keyword):
    m = re.search(
        r"\b" + keyword + r"\s+(-?\d+(?:\.\d+)?)\s*,?\s*(-?\d+(?:\.\d+)?)\s*,?\s*(-?\d+(?:\.\d+)?)",
        text,
    )
    if m:
        return (float(m.group(1)), float(m.group(2)), float(m.group(3)))
    return None


def _extract_all_numbers(text):
    return [float(x) for x in re.findall(r"-?\d+(?:\.\d+)?", text)]


def _prune_orphans():
    if bpy is None:
        return
    try:
        for m in list(bpy.data.meshes):
            if m.users == 0:
                bpy.data.meshes.remove(m)
    except Exception:
        pass


# ==============================================================================
# PRIMITIVES + ARCHITECTURAL BMESH BUILDERS (CURVED PIPE, ARCH, STAIRS)
# ==============================================================================

def _create_primitive(kind, cmd_low):
    _ensure_object_mode()
    bm = bmesh.new()
    smooth = False
    name = kind.capitalize()

    if kind == "cube":
        size = _parse_float(cmd_low, "size", 2.0)
        bmesh.ops.create_cube(bm, size=size)
    elif kind == "sphere":
        rad = _parse_float(cmd_low, "radius", 1.0)
        segs = max(6, min(64, _parse_int(cmd_low, "segments", 24)))
        rings = max(4, min(48, _parse_int(cmd_low, "rings", 16)))
        bmesh.ops.create_uvsphere(bm, u_segments=segs, v_segments=rings, radius=rad)
        smooth = True
    elif kind == "icosphere":
        rad = _parse_float(cmd_low, "radius", 1.0)
        sub = max(1, min(5, _parse_int(cmd_low, "subdivisions", 2)))
        bmesh.ops.create_icosphere(bm, subdivisions=sub, radius=rad)
        smooth = True
    elif kind == "cylinder":
        rad = _parse_float(cmd_low, "radius", 1.0)
        depth = _parse_float(cmd_low, "depth", _parse_float(cmd_low, "height", 2.0))
        segs = max(6, min(64, _parse_int(cmd_low, "segments", 24)))
        bmesh.ops.create_cone(
            bm, cap_ends=True, cap_tris=False, segments=segs,
            radius1=rad, radius2=rad, depth=depth
        )
        smooth = True
    elif kind == "cone":
        rad1 = _parse_float(cmd_low, "radius", 1.0)
        depth = _parse_float(cmd_low, "depth", _parse_float(cmd_low, "height", 2.0))
        segs = max(6, min(64, _parse_int(cmd_low, "segments", 24)))
        bmesh.ops.create_cone(
            bm, cap_ends=True, cap_tris=False, segments=segs,
            radius1=rad1, radius2=0.0, depth=depth
        )
        smooth = True
    elif kind == "plane":
        size = _parse_float(cmd_low, "size", 4.0)
        bmesh.ops.create_grid(bm, x_segments=1, y_segments=1, size=size * 0.5)
    elif kind == "grid":
        size = _parse_float(cmd_low, "size", 4.0)
        segs = max(2, min(64, _parse_int(cmd_low, "segments", 10)))
        bmesh.ops.create_grid(bm, x_segments=segs, y_segments=segs, size=size * 0.5)
    elif kind == "circle":
        rad = _parse_float(cmd_low, "radius", 1.0)
        segs = max(6, min(64, _parse_int(cmd_low, "segments", 24)))
        bmesh.ops.create_circle(bm, cap_ends=True, radius=rad, segments=segs)
    elif kind == "torus":
        major_r = _parse_float(cmd_low, "radius", 1.0)
        minor_r = _parse_float(cmd_low, "thickness", 0.28)
        maj_s = max(8, min(64, _parse_int(cmd_low, "segments", 28)))
        min_s = 14
        rings = []
        for i in range(maj_s):
            theta = 2.0 * math.pi * i / maj_s
            ct, st = math.cos(theta), math.sin(theta)
            ring = []
            for j in range(min_s):
                phi = 2.0 * math.pi * j / min_s
                r = major_r + minor_r * math.cos(phi)
                v = bm.verts.new((r * ct, r * st, minor_r * math.sin(phi)))
                ring.append(v)
            rings.append(ring)
        for i in range(maj_s):
            r0 = rings[i]
            r1 = rings[(i + 1) % maj_s]
            for j in range(min_s):
                jn = (j + 1) % min_s
                bm.faces.new((r0[j], r1[j], r1[jn], r0[jn]))
        smooth = True
    elif kind == "monkey":
        bmesh.ops.create_monkey(bm)
        smooth = True
    else:
        bmesh.ops.create_cube(bm, size=2.0)

    loc = _parse_vec3_after(cmd_low, "at") or (0.0, 0.0, 0.0)
    obj = _link_mesh_object(name, bm, location=loc, smooth=smooth)
    return obj


def _create_curved_pipe(cmd_low):
    _ensure_object_mode()
    tube_r = max(0.02, _parse_float(cmd_low, "radius", 0.16))
    bend_r = max(tube_r + 0.05, _parse_float(cmd_low, "bend", _parse_float(cmd_low, "length", 1.2)))
    angle_deg = max(15.0, min(360.0, _parse_float(cmd_low, "angle", 90.0)))
    arc_segs = max(6, min(64, _parse_int(cmd_low, "segments", 20)))
    ring_segs = max(6, min(32, _parse_int(cmd_low, "rings", 16)))

    bm = bmesh.new()
    angle_rad = math.radians(angle_deg)
    rings = []
    for i in range(arc_segs + 1):
        t = i / float(arc_segs)
        theta = t * angle_rad
        cx = bend_r * math.cos(theta) - bend_r
        cz = bend_r * math.sin(theta)
        rx, rz = math.cos(theta), math.sin(theta)
        ring = []
        for j in range(ring_segs):
            phi = 2.0 * math.pi * j / float(ring_segs)
            cp, sp = math.cos(phi), math.sin(phi)
            vx = cx + tube_r * cp * rx
            vy = tube_r * sp
            vz = cz + tube_r * cp * rz
            ring.append(bm.verts.new((vx, vy, vz)))
        rings.append(ring)

    for i in range(arc_segs):
        r0 = rings[i]
        r1 = rings[i + 1]
        for j in range(ring_segs):
            jn = (j + 1) % ring_segs
            bm.faces.new((r0[j], r0[jn], r1[jn], r1[j]))

    if angle_deg < 359.0:
        bm.faces.new(list(reversed(rings[0])))
        bm.faces.new(list(rings[-1]))

    bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
    loc = _parse_vec3_after(cmd_low, "at") or (0.0, 0.0, 0.0)
    return _link_mesh_object("CurvedPipe", bm, location=loc, smooth=True)


def _create_arch(cmd_low):
    _ensure_object_mode()
    width = max(0.4, _parse_float(cmd_low, "width", 2.4))
    height = max(0.6, _parse_float(cmd_low, "height", 2.8))
    depth = max(0.1, _parse_float(cmd_low, "depth", 0.6))
    thick = max(0.08, min(width * 0.4, _parse_float(cmd_low, "thickness", 0.36)))
    segs = max(6, min(48, _parse_int(cmd_low, "segments", 16)))

    outer_r = width * 0.5
    inner_r = max(0.1, outer_r - thick)
    pillar_h = max(0.2, height - outer_r)
    hy = depth * 0.5

    bm = bmesh.new()

    def _add_prism(x0, x1, z0, z1):
        v0 = bm.verts.new((x0, -hy, z0))
        v1 = bm.verts.new((x1, -hy, z0))
        v2 = bm.verts.new((x1, -hy, z1))
        v3 = bm.verts.new((x0, -hy, z1))
        v4 = bm.verts.new((x0, hy, z0))
        v5 = bm.verts.new((x1, hy, z0))
        v6 = bm.verts.new((x1, hy, z1))
        v7 = bm.verts.new((x0, hy, z1))
        bm.faces.new((v0, v1, v2, v3))
        bm.faces.new((v5, v4, v7, v6))
        bm.faces.new((v4, v0, v3, v7))
        bm.faces.new((v1, v5, v6, v2))
        bm.faces.new((v3, v2, v6, v7))
        bm.faces.new((v4, v5, v1, v0))

    _add_prism(-outer_r, -inner_r, 0.0, pillar_h)
    _add_prism(inner_r, outer_r, 0.0, pillar_h)

    rings = []
    for i in range(segs + 1):
        ang = math.pi * (1.0 - i / float(segs))
        ca, sa = math.cos(ang), math.sin(ang)
        ix, iz = inner_r * ca, pillar_h + inner_r * sa
        ox, oz = outer_r * ca, pillar_h + outer_r * sa
        r_verts = (
            bm.verts.new((ix, -hy, iz)),
            bm.verts.new((ox, -hy, oz)),
            bm.verts.new((ox, hy, oz)),
            bm.verts.new((ix, hy, iz)),
        )
        rings.append(r_verts)

    for i in range(segs):
        a = rings[i]
        b = rings[i + 1]
        for k in range(4):
            kn = (k + 1) % 4
            bm.faces.new((a[k], a[kn], b[kn], b[k]))

    bmesh.ops.remove_doubles(bm, verts=bm.verts, dist=1e-4)
    bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
    loc = _parse_vec3_after(cmd_low, "at") or (0.0, 0.0, 0.0)
    return _link_mesh_object("Arch", bm, location=loc, smooth=False)


def _create_stairs(cmd_low):
    _ensure_object_mode()
    m_num = re.search(r"\bstairs\s+(\d+)", cmd_low)
    n_steps = int(m_num.group(1)) if m_num else _parse_int(cmd_low, "steps", 10)
    n_steps = max(1, min(200, n_steps))
    width = max(0.2, _parse_float(cmd_low, "width", 1.4))
    step_h = max(0.05, _parse_float(cmd_low, "height", 0.18))
    step_d = max(0.08, _parse_float(cmd_low, "depth", 0.28))

    bm = bmesh.new()
    hw = width * 0.5
    for i in range(n_steps):
        y0 = i * step_d
        y1 = (i + 1) * step_d
        z0 = 0.0
        z1 = (i + 1) * step_h
        verts = [
            bm.verts.new((-hw, y0, z0)),
            bm.verts.new((hw, y0, z0)),
            bm.verts.new((hw, y1, z0)),
            bm.verts.new((-hw, y1, z0)),
            bm.verts.new((-hw, y0, z1)),
            bm.verts.new((hw, y0, z1)),
            bm.verts.new((hw, y1, z1)),
            bm.verts.new((-hw, y1, z1)),
        ]
        bm.faces.new((verts[0], verts[3], verts[2], verts[1]))
        bm.faces.new((verts[4], verts[5], verts[6], verts[7]))
        bm.faces.new((verts[0], verts[1], verts[5], verts[4]))
        bm.faces.new((verts[2], verts[3], verts[7], verts[6]))
        bm.faces.new((verts[0], verts[4], verts[7], verts[3]))
        bm.faces.new((verts[1], verts[2], verts[6], verts[5]))

    bmesh.ops.remove_doubles(bm, verts=bm.verts, dist=1e-4)
    bmesh.ops.recalc_face_normals(bm, faces=bm.faces)
    loc = _parse_vec3_after(cmd_low, "at") or (0.0, 0.0, 0.0)
    return _link_mesh_object("Stairs", bm, location=loc, smooth=False)


# ==============================================================================
# 1-COMMAND SMART BOOLEAN CUTTER (AUTO-APPLY + CLEANUP)
# ==============================================================================

def _apply_boolean_clean(target, cutter, operation="DIFFERENCE"):
    _ensure_object_mode()
    if target is None or cutter is None or target == cutter:
        return False, "Need valid target and cutter objects"
    if target.type != "MESH" or cutter.type != "MESH":
        return False, "Boolean requires MESH objects"

    mod = target.modifiers.new(name="BF_Boolean", type="BOOLEAN")
    mod.operation = operation
    mod.object = cutter
    try:
        mod.solver = "EXACT"
    except Exception:
        pass

    applied = False
    _set_active_and_select(target, exclusive=True)
    try:
        deps = bpy.context.evaluated_depsgraph_get()
        eval_obj = target.evaluated_get(deps)
        new_mesh = bpy.data.meshes.new_from_object(
            eval_obj, preserve_all_data_layers=True, depsgraph=deps
        )
        old_mesh = target.data
        target.modifiers.remove(mod)
        target.data = new_mesh
        if old_mesh and old_mesh.users == 0:
            bpy.data.meshes.remove(old_mesh)
        applied = True
    except Exception:
        try:
            bpy.ops.object.modifier_apply(modifier=mod.name)
            applied = True
        except Exception:
            applied = False

    try:
        cutter_mesh = cutter.data
        bpy.data.objects.remove(cutter, do_unlink=True)
        if cutter_mesh and cutter_mesh.users == 0:
            bpy.data.meshes.remove(cutter_mesh)
    except Exception:
        pass

    _set_active_and_select(target, exclusive=True)
    return applied, ("Boolean " + operation.lower() + " applied & cutter cleaned" if applied else "Boolean failed")


def _smart_cut_with_primitive(cmd_low):
    target = _get_active_obj()
    if target is None or target.type != "MESH":
        meshes_in_scene = [o for o in bpy.data.objects if o.type == "MESH"]
        target = meshes_in_scene[-1] if meshes_in_scene else None
    if target is None or target.type != "MESH":
        return False, "Select a mesh object before cutting", None

    shape = "cube"
    if "cylinder" in cmd_low:
        shape = "cylinder"
    elif "sphere" in cmd_low:
        shape = "sphere"

    bb_world = [target.matrix_world @ Vector(corner) for corner in target.bound_box]
    center = sum(bb_world, Vector((0.0, 0.0, 0.0))) / 8.0
    dims = target.dimensions
    min_dim = max(0.2, min(dims.x, dims.y, dims.z))

    custom_at = _parse_vec3_after(cmd_low, "at")
    cutter_loc = Vector(custom_at) if custom_at else center.copy()
    offset = _parse_vec3_after(cmd_low, "offset")
    if offset:
        cutter_loc += Vector(offset)

    bm = bmesh.new()
    if shape == "cube":
        size = _parse_float(cmd_low, "size", min_dim * 0.62)
        bmesh.ops.create_cube(bm, size=size)
    elif shape == "cylinder":
        rad = _parse_float(cmd_low, "radius", min_dim * 0.34)
        depth = _parse_float(cmd_low, "depth", max(dims.z, min_dim) * 1.35)
        bmesh.ops.create_cone(
            bm, cap_ends=True, cap_tris=False, segments=28,
            radius1=rad, radius2=rad, depth=depth
        )
    else:
        rad = _parse_float(cmd_low, "radius", min_dim * 0.45)
        bmesh.ops.create_uvsphere(bm, u_segments=24, v_segments=16, radius=rad)

    cutter = _link_mesh_object("__BF_Cutter__", bm, location=cutter_loc, smooth=False)
    w = _parse_float(cmd_low, "width", -1.0)
    h = _parse_float(cmd_low, "height", -1.0)
    d = _parse_float(cmd_low, "length", -1.0)
    if w > 0:
        cutter.dimensions.x = w
    if d > 0:
        cutter.dimensions.y = d
    if h > 0:
        cutter.dimensions.z = h
    bpy.context.view_layer.update()

    ok, msg = _apply_boolean_clean(target, cutter, operation="DIFFERENCE")
    return ok, msg, target


def _handle_boolean_command(cmd_low):
    op = "DIFFERENCE"
    if "union" in cmd_low:
        op = "UNION"
    elif "intersect" in cmd_low:
        op = "INTERSECT"

    target = _get_active_obj()
    if target is None:
        return False, "No active target object for boolean", None

    m = re.search(r"boolean\s+(?:subtract|difference|union|intersect)\s+([a-zA-Z0-9_.-]+)", cmd_low)
    cutter = None
    if m:
        cname = m.group(1)
        for o in bpy.data.objects:
            if o.name.lower() == cname.lower() and o != target:
                cutter = o
                break
    if cutter is None:
        for o in bpy.context.selected_objects:
            if o != target and o.type == "MESH":
                cutter = o
                break
    if cutter is None:
        return False, "Need a second selected or named cutter object", target

    ok, msg = _apply_boolean_clean(target, cutter, operation=op)
    return ok, msg, target


# ==============================================================================
# PROCEDURAL PBR MATERIALS + GLOWING EMISSION (BLENDER 5.3 SAFE)
# ==============================================================================

def _set_socket(node, names, val):
    for n in names:
        if n in node.inputs:
            try:
                node.inputs[n].default_value = val
                return node.inputs[n]
            except Exception:
                pass
    return None


def _assign_material(obj, mat):
    if obj is None or not hasattr(obj.data, "materials"):
        return
    if len(obj.data.materials) == 0:
        obj.data.materials.append(mat)
    else:
        obj.data.materials[0] = mat


def _fresh_pbr_mat(name):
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


def _apply_procedural_pbr(obj, mat_kind):
    mat, nt, bsdf = _fresh_pbr_mat("BF_PBR_" + mat_kind.capitalize())
    tc = nt.nodes.new("ShaderNodeTexCoord")
    tc.location = (-720, 0)
    mp = nt.nodes.new("ShaderNodeMapping")
    mp.location = (-520, 0)
    nt.links.new(tc.outputs["Object"], mp.inputs["Vector"])

    if mat_kind == "stone":
        noise = nt.nodes.new("ShaderNodeTexNoise")
        noise.location = (-300, 120)
        noise.inputs["Scale"].default_value = 11.0
        noise.inputs["Detail"].default_value = 10.0
        noise.inputs["Roughness"].default_value = 0.65
        nt.links.new(mp.outputs["Vector"], noise.inputs["Vector"])

        ramp = nt.nodes.new("ShaderNodeValToRGB")
        ramp.location = (-60, 140)
        ramp.color_ramp.elements[0].position = 0.25
        ramp.color_ramp.elements[0].color = (0.14, 0.14, 0.15, 1.0)
        ramp.color_ramp.elements[1].position = 0.78
        ramp.color_ramp.elements[1].color = (0.48, 0.47, 0.45, 1.0)
        nt.links.new(noise.outputs["Fac"], ramp.inputs["Fac"])
        nt.links.new(ramp.outputs["Color"], bsdf.inputs["Base Color"])

        bump = nt.nodes.new("ShaderNodeBump")
        bump.location = (-20, -140)
        bump.inputs["Strength"].default_value = 0.45
        bump.inputs["Distance"].default_value = 0.04
        nt.links.new(noise.outputs["Fac"], bump.inputs["Height"])
        nt.links.new(bump.outputs["Normal"], bsdf.inputs["Normal"])
        _set_socket(bsdf, ("Roughness",), 0.86)

    elif mat_kind == "wood":
        mp.inputs["Scale"].default_value = (1.5, 1.5, 6.0)
        wave = nt.nodes.new("ShaderNodeTexWave")
        wave.location = (-300, 120)
        wave.wave_type = "RINGS"
        wave.rings_direction = "Z"
        wave.inputs["Scale"].default_value = 4.5
        wave.inputs["Distortion"].default_value = 6.5
        wave.inputs["Detail"].default_value = 6.0
        nt.links.new(mp.outputs["Vector"], wave.inputs["Vector"])

        ramp = nt.nodes.new("ShaderNodeValToRGB")
        ramp.location = (-60, 140)
        ramp.color_ramp.elements[0].position = 0.2
        ramp.color_ramp.elements[0].color = (0.12, 0.055, 0.022, 1.0)
        ramp.color_ramp.elements[1].position = 0.8
        ramp.color_ramp.elements[1].color = (0.42, 0.22, 0.09, 1.0)
        nt.links.new(wave.outputs["Fac"], ramp.inputs["Fac"])
        nt.links.new(ramp.outputs["Color"], bsdf.inputs["Base Color"])

        bump = nt.nodes.new("ShaderNodeBump")
        bump.location = (-20, -140)
        bump.inputs["Strength"].default_value = 0.24
        bump.inputs["Distance"].default_value = 0.02
        nt.links.new(wave.outputs["Fac"], bump.inputs["Height"])
        nt.links.new(bump.outputs["Normal"], bsdf.inputs["Normal"])
        _set_socket(bsdf, ("Roughness",), 0.56)

    elif mat_kind == "water":
        noise = nt.nodes.new("ShaderNodeTexNoise")
        noise.location = (-300, -80)
        noise.inputs["Scale"].default_value = 18.0
        noise.inputs["Detail"].default_value = 8.0
        noise.inputs["Roughness"].default_value = 0.55
        nt.links.new(mp.outputs["Vector"], noise.inputs["Vector"])

        bump = nt.nodes.new("ShaderNodeBump")
        bump.location = (-20, -120)
        bump.inputs["Strength"].default_value = 0.16
        bump.inputs["Distance"].default_value = 0.02
        nt.links.new(noise.outputs["Fac"], bump.inputs["Height"])
        nt.links.new(bump.outputs["Normal"], bsdf.inputs["Normal"])

        _set_socket(bsdf, ("Base Color",), (0.05, 0.34, 0.44, 1.0))
        _set_socket(bsdf, ("Roughness",), 0.03)
        _set_socket(bsdf, ("IOR",), 1.333)
        _set_socket(bsdf, ("Transmission Weight", "Transmission"), 0.92)

    elif mat_kind == "brick":
        brick = nt.nodes.new("ShaderNodeTexBrick")
        brick.location = (-280, 120)
        brick.inputs["Scale"].default_value = 5.5
        brick.inputs["Mortar Size"].default_value = 0.024
        brick.inputs["Color1"].default_value = (0.48, 0.14, 0.08, 1.0)
        brick.inputs["Color2"].default_value = (0.34, 0.10, 0.06, 1.0)
        brick.inputs["Mortar"].default_value = (0.62, 0.60, 0.56, 1.0)
        nt.links.new(mp.outputs["Vector"], brick.inputs["Vector"])
        nt.links.new(brick.outputs["Color"], bsdf.inputs["Base Color"])

        bump = nt.nodes.new("ShaderNodeBump")
        bump.location = (-20, -140)
        bump.inputs["Strength"].default_value = 0.38
        bump.inputs["Distance"].default_value = 0.03
        nt.links.new(brick.outputs["Fac"], bump.inputs["Height"])
        nt.links.new(bump.outputs["Normal"], bsdf.inputs["Normal"])
        _set_socket(bsdf, ("Roughness",), 0.82)

    elif mat_kind == "marble":
        wave = nt.nodes.new("ShaderNodeTexWave")
        wave.location = (-300, 120)
        wave.wave_type = "BANDS"
        wave.inputs["Scale"].default_value = 3.2
        wave.inputs["Distortion"].default_value = 9.0
        wave.inputs["Detail"].default_value = 8.0
        nt.links.new(mp.outputs["Vector"], wave.inputs["Vector"])

        ramp = nt.nodes.new("ShaderNodeValToRGB")
        ramp.location = (-60, 140)
        ramp.color_ramp.elements[0].position = 0.15
        ramp.color_ramp.elements[0].color = (0.16, 0.17, 0.19, 1.0)
        ramp.color_ramp.elements[1].position = 0.42
        ramp.color_ramp.elements[1].color = (0.93, 0.92, 0.89, 1.0)
        nt.links.new(wave.outputs["Fac"], ramp.inputs["Fac"])
        nt.links.new(ramp.outputs["Color"], bsdf.inputs["Base Color"])
        _set_socket(bsdf, ("Roughness",), 0.12)
        _set_socket(bsdf, ("Coat Weight", "Clearcoat"), 0.25)

    elif mat_kind == "grass":
        noise = nt.nodes.new("ShaderNodeTexNoise")
        noise.location = (-300, 120)
        noise.inputs["Scale"].default_value = 24.0
        noise.inputs["Detail"].default_value = 12.0
        noise.inputs["Roughness"].default_value = 0.72
        nt.links.new(mp.outputs["Vector"], noise.inputs["Vector"])

        ramp = nt.nodes.new("ShaderNodeValToRGB")
        ramp.location = (-60, 140)
        ramp.color_ramp.elements[0].position = 0.28
        ramp.color_ramp.elements[0].color = (0.04, 0.17, 0.03, 1.0)
        ramp.color_ramp.elements[1].position = 0.76
        ramp.color_ramp.elements[1].color = (0.19, 0.42, 0.06, 1.0)
        nt.links.new(noise.outputs["Fac"], ramp.inputs["Fac"])
        nt.links.new(ramp.outputs["Color"], bsdf.inputs["Base Color"])

        bump = nt.nodes.new("ShaderNodeBump")
        bump.location = (-20, -140)
        bump.inputs["Strength"].default_value = 0.34
        bump.inputs["Distance"].default_value = 0.025
        nt.links.new(noise.outputs["Fac"], bump.inputs["Height"])
        nt.links.new(bump.outputs["Normal"], bsdf.inputs["Normal"])
        _set_socket(bsdf, ("Roughness",), 0.88)

    _assign_material(obj, mat)
    return True, "Applied procedural " + mat_kind + " PBR"


GLOW_COLORS = {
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

BASIC_COLORS = {
    "red": ((0.72, 0.06, 0.05, 1.0), 0.45, 0.0),
    "blue": ((0.06, 0.22, 0.72, 1.0), 0.45, 0.0),
    "green": ((0.08, 0.48, 0.12, 1.0), 0.50, 0.0),
    "yellow": ((0.85, 0.72, 0.08, 1.0), 0.42, 0.0),
    "orange": ((0.86, 0.32, 0.04, 1.0), 0.45, 0.0),
    "purple": ((0.42, 0.08, 0.68, 1.0), 0.45, 0.0),
    "pink": ((0.85, 0.24, 0.52, 1.0), 0.45, 0.0),
    "cyan": ((0.05, 0.68, 0.78, 1.0), 0.40, 0.0),
    "white": ((0.92, 0.92, 0.92, 1.0), 0.50, 0.0),
    "black": ((0.03, 0.03, 0.035, 1.0), 0.55, 0.0),
    "gray": ((0.36, 0.36, 0.38, 1.0), 0.60, 0.0),
    "grey": ((0.36, 0.36, 0.38, 1.0), 0.60, 0.0),
    "brown": ((0.26, 0.13, 0.05, 1.0), 0.65, 0.0),
    "gold": ((0.96, 0.74, 0.22, 1.0), 0.20, 1.0),
    "silver": ((0.88, 0.89, 0.91, 1.0), 0.18, 1.0),
    "chrome": ((0.94, 0.95, 0.96, 1.0), 0.06, 1.0),
    "copper": ((0.85, 0.40, 0.24, 1.0), 0.24, 1.0),
    "metal": ((0.65, 0.67, 0.70, 1.0), 0.25, 1.0),
    "glass": ((0.94, 0.98, 1.0, 1.0), 0.04, 0.0),
}


def _apply_glow_material(obj, color_name, strength=8.0):
    rgba = GLOW_COLORS.get(color_name, GLOW_COLORS["cyan"])
    mat, nt, bsdf = _fresh_pbr_mat("BF_Glow_" + color_name.capitalize())
    _set_socket(bsdf, ("Base Color",), rgba)
    _set_socket(bsdf, ("Emission Color", "Emission"), rgba)
    _set_socket(bsdf, ("Emission Strength",), float(strength))
    _set_socket(bsdf, ("Roughness",), 0.25)
    _assign_material(obj, mat)
    return True, "Applied glow " + color_name + " (" + str(strength) + ")"


def _apply_basic_material(obj, color_name):
    rgba, rough, metal = BASIC_COLORS[color_name]
    mat, nt, bsdf = _fresh_pbr_mat("BF_Mat_" + color_name.capitalize())
    _set_socket(bsdf, ("Base Color",), rgba)
    _set_socket(bsdf, ("Roughness",), rough)
    _set_socket(bsdf, ("Metallic",), metal)
    if color_name == "glass":
        _set_socket(bsdf, ("IOR",), 1.45)
        _set_socket(bsdf, ("Transmission Weight", "Transmission"), 0.95)
    _assign_material(obj, mat)
    return True, "Applied material " + color_name


# ==============================================================================
# SKY & WORLD LIGHTING PRESETS (NISHITA SKY + SUN POWER 4.5 + STUDIO RIG)
# ==============================================================================

def _clear_preset_lights():
    for o in list(bpy.data.objects):
        if o.type == "LIGHT" and o.name.startswith("BF_Light_"):
            ld = o.data
            bpy.data.objects.remove(o, do_unlink=True)
            if ld and ld.users == 0:
                bpy.data.lights.remove(ld)


def _spawn_light(name, ltype, energy, color, loc, rot_deg, size=3.0):
    ldata = bpy.data.lights.new(name=name + "_Data", type=ltype)
    ldata.energy = float(energy)
    ldata.color = color
    if ltype == "AREA":
        ldata.size = float(size)
    lobj = bpy.data.objects.new(name=name, object_data=ldata)
    lobj.location = Vector(loc)
    lobj.rotation_euler = Euler(
        (math.radians(rot_deg[0]), math.radians(rot_deg[1]), math.radians(rot_deg[2])),
        "XYZ",
    )
    bpy.context.collection.objects.link(lobj)
    return lobj


def _apply_lighting_preset(preset_key):
    scene = bpy.context.scene
    if scene.world is None:
        scene.world = bpy.data.worlds.new("BF_World")
    world = scene.world
    world.use_nodes = True
    nt = world.node_tree
    nt.nodes.clear()

    wout = nt.nodes.new("ShaderNodeOutputWorld")
    wout.location = (420, 0)
    bg = nt.nodes.new("ShaderNodeBackground")
    bg.location = (180, 0)
    nt.links.new(bg.outputs["Background"], wout.inputs["Surface"])

    _clear_preset_lights()

    def _setup_nishita(elev_deg, rot_deg, air, dust, ozone, bg_str):
        try:
            sky = nt.nodes.new("ShaderNodeTexSky")
            sky.location = (-160, 0)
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
        _setup_nishita(8.0, 35.0, 1.6, 2.2, 1.2, 0.85)
        _spawn_light("BF_Light_Sun", "SUN", 4.5, (1.0, 0.72, 0.38), (0, 0, 12), (82, 0, 35))
        return True, "Lighting: Golden hour (Nishita + Sun 4.5)"

    if preset_key == "sunset":
        _setup_nishita(2.8, 52.0, 2.1, 3.4, 2.0, 0.75)
        _spawn_light("BF_Light_Sun", "SUN", 4.5, (1.0, 0.45, 0.18), (0, 0, 12), (87, 0, 52))
        return True, "Lighting: Sunset (Nishita + Sun 4.5)"

    if preset_key == "daylight":
        _setup_nishita(52.0, 20.0, 1.0, 1.0, 1.0, 1.0)
        _spawn_light("BF_Light_Sun", "SUN", 4.5, (1.0, 0.97, 0.92), (0, 0, 14), (38, 0, 20))
        return True, "Lighting: Daylight (Nishita + Sun 4.5)"

    if preset_key == "night":
        bg.inputs["Color"].default_value = (0.008, 0.014, 0.036, 1.0)
        bg.inputs["Strength"].default_value = 0.35
        _spawn_light("BF_Light_NightRim", "SUN", 0.6, (0.45, 0.58, 0.95), (0, 0, 12), (45, 0, 120))
        return True, "Lighting: Night sky"

    if preset_key == "moonlight":
        bg.inputs["Color"].default_value = (0.014, 0.028, 0.062, 1.0)
        bg.inputs["Strength"].default_value = 0.55
        _spawn_light("BF_Light_Moon", "SUN", 1.8, (0.72, 0.85, 1.0), (0, 0, 14), (42, 0, -40))
        return True, "Lighting: Moonlight"

    if preset_key == "studio":
        bg.inputs["Color"].default_value = (0.075, 0.08, 0.09, 1.0)
        bg.inputs["Strength"].default_value = 0.5
        _spawn_light("BF_Light_StudioKey", "AREA", 420.0, (1.0, 0.96, 0.90), (5.0, -5.0, 6.0), (52, 0, 42), size=3.5)
        _spawn_light("BF_Light_StudioFill", "AREA", 180.0, (0.82, 0.90, 1.0), (-5.5, -3.5, 4.0), (62, 0, -52), size=4.0)
        _spawn_light("BF_Light_StudioRim", "AREA", 260.0, (1.0, 0.98, 0.95), (0.0, 6.0, 5.5), (-55, 0, 0), size=3.0)
        return True, "Lighting: Studio 3-point rig"

    return False, "Unknown lighting preset"


# ==============================================================================
# LIVE HIGHLIGHT GLOW & NON-DESTRUCTIVE SINGLE-OBJECT IN-PLACE REBUILD
# ==============================================================================

def _clear_highlight():
    obj_name = _HIGHLIGHT_STATE.get("obj_name")
    if not obj_name or bpy is None:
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
            orig_mats = _HIGHLIGHT_STATE.get("orig_mats")
            if orig_mats is not None and hasattr(obj.data, "materials"):
                obj.data.materials.clear()
                for m_name in orig_mats:
                    m = bpy.data.materials.get(m_name) if m_name else None
                    obj.data.materials.append(m)
                obj.active_material_index = _HIGHLIGHT_STATE.get("orig_active_idx", 0)
        except Exception:
            pass
    _HIGHLIGHT_STATE["obj_name"] = None
    _HIGHLIGHT_STATE["orig_color"] = None
    _HIGHLIGHT_STATE["orig_mats"] = None


def _get_or_create_highlight_mat():
    mat = bpy.data.materials.get("__BF_HIGHLIGHT_GLOW__")
    if mat is None:
        mat, nt, bsdf = _fresh_pbr_mat("__BF_HIGHLIGHT_GLOW__")
        _set_socket(bsdf, ("Base Color",), (0.10, 0.58, 1.0, 1.0))
        _set_socket(bsdf, ("Emission Color", "Emission"), (0.12, 0.62, 1.0, 1.0))
        _set_socket(bsdf, ("Emission Strength",), 5.5)
        _set_socket(bsdf, ("Roughness",), 0.2)
    return mat


def _highlight_object(obj_name):
    if bpy is None or not obj_name:
        return False, "No object name to highlight"
    _clear_highlight()
    _ensure_object_mode()

    obj = bpy.data.objects.get(obj_name)
    if obj is None:
        for o in bpy.data.objects:
            if o.name.lower() == str(obj_name).lower():
                obj = o
                break
    if obj is None:
        return False, "Object not found: " + str(obj_name)

    _set_active_and_select(obj, exclusive=True)
    _HIGHLIGHT_STATE["obj_name"] = obj.name
    try:
        _HIGHLIGHT_STATE["orig_color"] = tuple(obj.color)
        obj.color = (0.12, 0.58, 1.0, 1.0)
    except Exception:
        pass
    try:
        if hasattr(obj.data, "materials"):
            _HIGHLIGHT_STATE["orig_mats"] = [m.name if m else None for m in obj.data.materials]
            _HIGHLIGHT_STATE["orig_active_idx"] = obj.active_material_index
            hl_mat = _get_or_create_highlight_mat()
            if len(obj.data.materials) == 0:
                obj.data.materials.append(hl_mat)
            else:
                obj.data.materials[0] = hl_mat
    except Exception:
        pass

    bpy.context.view_layer.update()
    _write_status("Editing & Glowing: " + obj.name)
    return True, "Highlighted " + obj.name


def _rebuild_single_object(obj_name, recipe_cmds, edited_step_id=-1):
    if bpy is None:
        return False, "Blender context unavailable", ""
    _clear_highlight()
    _ensure_object_mode()

    target = bpy.data.objects.get(obj_name)
    if target is None:
        for o in bpy.data.objects:
            if o.name.lower() == str(obj_name).lower():
                target = o
                break

    orig_name = target.name if target else str(obj_name)
    orig_cols = list(target.users_collection) if target else [bpy.context.collection]
    orig_parent = target.parent if target else None
    orig_children = list(target.children) if target else []

    if target is not None:
        old_data = target.data
        bpy.data.objects.remove(target, do_unlink=True)
        if old_data and getattr(old_data, "users", 1) == 0:
            try:
                if isinstance(old_data, bpy.types.Mesh):
                    bpy.data.meshes.remove(old_data)
            except Exception:
                pass

    rebuilt = None
    ran = 0
    for r_cmd in recipe_cmds:
        c_str = str(r_cmd).strip()
        if not c_str:
            continue
        ok, _msg, cur_obj = _execute_natural_core(c_str, record_recipe=False, step_id=-1)
        if cur_obj is not None:
            rebuilt = cur_obj
        if ok:
            ran += 1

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

        new_recipe_objs = [{"step_id": -1, "cmd": str(c).strip()} for c in recipe_cmds if str(c).strip()]
        try:
            rebuilt["bf_recipe_json"] = json.dumps(new_recipe_objs, ensure_ascii=False)
        except Exception:
            pass
        _RECIPES_CACHE[rebuilt.name] = new_recipe_objs
        _save_recipes_disk()
        _set_active_and_select(rebuilt, exclusive=True)

    bpy.context.view_layer.update()
    try:
        bpy.ops.ed.undo_push(message="BF Rebuild " + orig_name)
    except Exception:
        pass

    msg = "Rebuilt " + orig_name + " (" + str(ran) + "/" + str(len(recipe_cmds)) + " steps)"
    _write_status(msg)
    _emit_step_ack(edited_step_id, "rebuild", orig_name, "REBUILD", rebuilt is not None, msg, len(recipe_cmds))
    return rebuilt is not None, msg, orig_name


# ==============================================================================
# LAYER 5: UNIVERSAL NATURAL COMMAND ENGINE (V17 + V18 RNA + BMESH)
# ==============================================================================

def _execute_natural_core(raw_cmd, record_recipe=True, step_id=-1):
    cmd_norm = normalize_and_fix_typos(raw_cmd)
    cmd_low = cmd_norm.lower().strip()
    if not cmd_low:
        return False, "Empty command", _get_active_obj()

    obj = _get_active_obj()

    # 1. Clear scene / undo / redo / Frame All
    if cmd_low in ("clear scene", "delete all", "reset scene", "new scene"):
        _clear_highlight()
        _ensure_object_mode()
        for o in list(bpy.data.objects):
            if o.type in ("MESH", "CURVE", "EMPTY", "TEXT", "LIGHT"):
                bpy.data.objects.remove(o, do_unlink=True)
        _prune_orphans()
        return True, "Scene cleared", None

    if cmd_low == "undo":
        try:
            bpy.ops.ed.undo()
            return True, "Undo", _get_active_obj()
        except Exception as e:
            return False, "Undo failed: " + str(e), _get_active_obj()

    if cmd_low == "redo":
        try:
            bpy.ops.ed.redo()
            return True, "Redo", _get_active_obj()
        except Exception as e:
            return False, "Redo failed: " + str(e), _get_active_obj()

    if cmd_low in ("frame all", "view all", "fit all", "zoom all"):
        try:
            for area in bpy.context.screen.areas:
                if area.type == "VIEW_3D":
                    reg = next((r for r in area.regions if r.type == "WINDOW"), None)
                    if reg is not None:
                        with bpy.context.temp_override(area=area, region=reg):
                            bpy.ops.view3d.view_all(center=False)
                    break
        except Exception:
            pass
        return True, "Frame All", obj

    # 2. Sky & World Lighting Presets
    if "golden hour" in cmd_low:
        ok, msg = _apply_lighting_preset("golden_hour")
        return ok, msg, obj
    if "sunset" in cmd_low:
        ok, msg = _apply_lighting_preset("sunset")
        return ok, msg, obj
    if "daylight" in cmd_low or "day light" in cmd_low:
        ok, msg = _apply_lighting_preset("daylight")
        return ok, msg, obj
    if "moonlight" in cmd_low or "moon light" in cmd_low:
        ok, msg = _apply_lighting_preset("moonlight")
        return ok, msg, obj
    if cmd_low in ("night", "night sky", "night light", "night lighting") or "set night" in cmd_low:
        ok, msg = _apply_lighting_preset("night")
        return ok, msg, obj
    if "studio light" in cmd_low or cmd_low == "studio":
        ok, msg = _apply_lighting_preset("studio")
        return ok, msg, obj

    # 2b. Lights & Camera (V17: "Add sun", "Add camera")
    if re.match(r"^(?:add|create|spawn)\s+(?:a\s+)?sun\b", cmd_low):
        energy = _parse_float(cmd_low, "energy", 4.5)
        loc = _parse_vec3_after(cmd_low, "at") or (0.0, 0.0, 12.0)
        lobj = _spawn_light("Sun", "SUN", energy, (1.0, 0.96, 0.90), loc, (45.0, 0.0, 35.0))
        _set_active_and_select(lobj, exclusive=True)
        return True, "Added Sun", lobj

    if re.match(r"^(?:add|create|spawn)\s+(?:a\s+)?(?:point\s+)?light\b", cmd_low):
        energy = _parse_float(cmd_low, "energy", 250.0)
        loc = _parse_vec3_after(cmd_low, "at") or (0.0, 0.0, 5.0)
        lobj = _spawn_light("PointLight", "POINT", energy, (1.0, 0.96, 0.92), loc, (0.0, 0.0, 0.0))
        _set_active_and_select(lobj, exclusive=True)
        return True, "Added Light", lobj

    # 3. Architectural / Special Primitives (Curved Pipe, Arch, Stairs N)
    if "curved pipe" in cmd_low:
        new_obj = _create_curved_pipe(cmd_low)
        if record_recipe:
            _record_recipe_step(new_obj, cmd_norm, step_id)
        return True, "Created " + new_obj.name, new_obj

    if re.search(r"\b(?:add|create|make)\s+arch\b", cmd_low) or cmd_low.startswith("arch"):
        new_obj = _create_arch(cmd_low)
        if record_recipe:
            _record_recipe_step(new_obj, cmd_norm, step_id)
        return True, "Created " + new_obj.name, new_obj

    if re.search(r"\b(?:add|create|make)\s+stairs\b", cmd_low) or cmd_low.startswith("stairs"):
        new_obj = _create_stairs(cmd_low)
        if record_recipe:
            _record_recipe_step(new_obj, cmd_norm, step_id)
        return True, "Created " + new_obj.name, new_obj

    # 4. Smart 1-Command Boolean Cutter & Booleans
    if "cut with" in cmd_low:
        ok, msg, res_obj = _smart_cut_with_primitive(cmd_low)
        if ok and record_recipe and res_obj is not None:
            _record_recipe_step(res_obj, cmd_norm, step_id)
        return ok, msg, res_obj

    if cmd_low.startswith("boolean ") or re.search(r"\bboolean\s+(subtract|difference|union|intersect)\b", cmd_low):
        ok, msg, res_obj = _handle_boolean_command(cmd_low)
        if ok and record_recipe and res_obj is not None:
            _record_recipe_step(res_obj, cmd_norm, step_id)
        return ok, msg, res_obj

    # 5. Standard Primitives
    m_add = re.match(r"^(?:add|create|spawn|make)\s+(?:a\s+|an\s+)?(uv\s*sphere|ico\s*sphere|cube|sphere|cylinder|cone|torus|plane|grid|circle|monkey|suzanne)\b", cmd_low)
    if m_add:
        raw_kind = m_add.group(1).replace(" ", "")
        if raw_kind in ("uvsphere",):
            raw_kind = "sphere"
        elif raw_kind == "suzanne":
            raw_kind = "monkey"
        new_obj = _create_primitive(raw_kind, cmd_low)
        if record_recipe:
            _record_recipe_step(new_obj, cmd_norm, step_id)
        return True, "Added " + new_obj.name, new_obj

    # 6. Glow Emission Materials ("Glow orange", "Glow cyan 12", etc.)
    m_glow = re.search(r"\b(?:glow|emission|emissive)\s+([a-z]+)(?:\s+(\d+(?:\.\d+)?))?", cmd_low)
    if m_glow and obj is not None:
        g_col = m_glow.group(1)
        g_str = float(m_glow.group(2)) if m_glow.group(2) else 8.0
        if g_col in GLOW_COLORS:
            ok, msg = _apply_glow_material(obj, g_col, g_str)
            if ok and record_recipe:
                _record_recipe_step(obj, cmd_norm, step_id)
            return ok, msg, obj

    # 7. Procedural PBR Materials (stone, wood, water, brick, marble, grass)
    for pbr_kind in ("stone", "wood", "water", "brick", "marble", "grass"):
        if re.search(r"\b(?:material|mat|pbr|texture|color|colour|make|set|apply)?\s*" + pbr_kind + r"\b", cmd_low) and (
            cmd_low == pbr_kind or any(w in cmd_low for w in ("material", "color", "colour", "pbr", "texture", "make ", "set ", "apply "))
        ):
            if obj is None:
                return False, "Select an object for " + pbr_kind + " material", None
            ok, msg = _apply_procedural_pbr(obj, pbr_kind)
            if ok and record_recipe:
                _record_recipe_step(obj, cmd_norm, step_id)
            return ok, msg, obj

    # 8. Basic Color / Metal / Glass Materials ("Material gold", "Color gold", etc.)
    for col_key in BASIC_COLORS:
        if cmd_low == col_key or re.search(r"\b(?:material|color|colour|paint|make|set)\s+" + col_key + r"\b", cmd_low):
            if obj is None:
                return False, "Select an object for material " + col_key, None
            ok, msg = _apply_basic_material(obj, col_key)
            if ok and record_recipe:
                _record_recipe_step(obj, cmd_norm, step_id)
            return ok, msg, obj

    # 9. Object Selection / Rename / Duplicate / Delete / Shading
    m_sel = re.match(r"^select\s+(.+)$", cmd_norm.strip(), re.IGNORECASE)
    if m_sel:
        target_name = m_sel.group(1).strip()
        if target_name.lower() == "all":
            for o in bpy.context.view_layer.objects:
                o.select_set(True)
            return True, "Selected all", _get_active_obj()
        for o in bpy.data.objects:
            if o.name.lower() == target_name.lower():
                _set_active_and_select(o, exclusive=True)
                return True, "Selected " + o.name, o
        return False, "Object not found: " + target_name, obj

    if cmd_low in ("deselect", "deselect all"):
        for o in bpy.context.view_layer.objects:
            o.select_set(False)
        return True, "Deselected all", None

    m_ren = re.match(r"^rename\s+(?:to\s+)?(.+)$", cmd_norm.strip(), re.IGNORECASE)
    if m_ren and obj is not None:
        old_n = obj.name
        new_n = m_ren.group(1).strip()
        obj.name = new_n
        if old_n in _RECIPES_CACHE:
            _RECIPES_CACHE[obj.name] = _RECIPES_CACHE.pop(old_n)
        if record_recipe:
            _record_recipe_step(obj, cmd_norm, step_id)
        return True, "Renamed to " + obj.name, obj

    if cmd_low.startswith("duplicate") and obj is not None:
        _ensure_object_mode()
        dup = obj.copy()
        if obj.data is not None:
            dup.data = obj.data.copy()
        bpy.context.collection.objects.link(dup)
        _set_active_and_select(dup, exclusive=True)
        vec = _parse_vec3_after(cmd_low, "at")
        if vec:
            dup.location = Vector(vec)
        if record_recipe:
            _record_recipe_step(dup, cmd_norm, step_id)
        return True, "Duplicated -> " + dup.name, dup

    if cmd_low in ("delete", "remove", "delete selected") and obj is not None:
        _ensure_object_mode()
        name_del = obj.name
        old_mesh = obj.data
        bpy.data.objects.remove(obj, do_unlink=True)
        if old_mesh and getattr(old_mesh, "users", 1) == 0 and isinstance(old_mesh, bpy.types.Mesh):
            bpy.data.meshes.remove(old_mesh)
        return True, "Deleted " + name_del, _get_active_obj()

    if "shade smooth" in cmd_low or cmd_low == "smooth":
        if obj is not None and obj.type == "MESH":
            for p in obj.data.polygons:
                p.use_smooth = True
            if record_recipe:
                _record_recipe_step(obj, cmd_norm, step_id)
            return True, "Shaded smooth: " + obj.name, obj

    if "shade flat" in cmd_low or cmd_low == "flat":
        if obj is not None and obj.type == "MESH":
            for p in obj.data.polygons:
                p.use_smooth = False
            if record_recipe:
                _record_recipe_step(obj, cmd_norm, step_id)
            return True, "Shaded flat: " + obj.name, obj

    # 10. V17 Spatial Alignment & Transforms
    if obj is not None:
        # V17: "Apply Object Transform" / "Apply transform" / "Apply scale"
        if "apply" in cmd_low and any(w in cmd_low for w in ("transform", "scale", "rotation", "all")):
            _ensure_object_mode()
            _set_active_and_select(obj, exclusive=True)
            do_loc = "all" in cmd_low or "location" in cmd_low
            do_rot = "all" in cmd_low or "transform" in cmd_low or "rotation" in cmd_low
            do_scl = "all" in cmd_low or "transform" in cmd_low or "scale" in cmd_low
            try:
                bpy.ops.object.transform_apply(location=do_loc, rotation=do_rot, scale=do_scl)
            except Exception:
                if obj.type == "MESH":
                    mat = obj.matrix_basis.copy()
                    if not do_loc:
                        mat.translation = (0.0, 0.0, 0.0)
                    bm = bmesh.new()
                    bm.from_mesh(obj.data)
                    bmesh.ops.transform(bm, matrix=mat, verts=bm.verts)
                    bm.normal_update()
                    bm.to_mesh(obj.data)
                    bm.free()
                    if do_loc:
                        obj.location = (0.0, 0.0, 0.0)
                    if do_rot:
                        obj.rotation_euler = (0.0, 0.0, 0.0)
                    if do_scl:
                        obj.scale = (1.0, 1.0, 1.0)
            if record_recipe:
                _record_recipe_step(obj, cmd_norm, step_id)
            return True, "Apply Object Transform", obj

        # V17: "On Top of <ObjName>" / "Snap on top"
        m_top = re.match(r"^(?:snap\s+)?on\s+top(?:\s+of\s+(.+))?$", cmd_norm.strip(), re.IGNORECASE)
        if m_top:
            ref_name = m_top.group(1).strip() if m_top.group(1) else None
            ref = _find_reference_object(obj, ref_name)
            if ref is not None:
                _rx0, _rx1, _ry0, _ry1, _rz0, rz1 = _world_bbox_bounds(ref)
                _ox0, _ox1, _oy0, _oy1, oz0, _oz1 = _world_bbox_bounds(obj)
                obj.location.z += (rz1 - oz0)
                if record_recipe:
                    _record_recipe_step(obj, cmd_norm, step_id)
                return True, "On Top of " + ref.name, obj

        # V17: "snap under" / "snap under <ObjName>"
        m_under = re.match(r"^snap\s+under(?:\s+(?:of\s+)?(.+))?$", cmd_norm.strip(), re.IGNORECASE)
        if m_under:
            ref_name = m_under.group(1).strip() if m_under.group(1) else None
            ref = _find_reference_object(obj, ref_name)
            if ref is not None:
                _rx0, _rx1, _ry0, _ry1, rz0, _rz1 = _world_bbox_bounds(ref)
                _ox0, _ox1, _oy0, _oy1, _oz0, oz1 = _world_bbox_bounds(obj)
                obj.location.z += (rz0 - oz1)
                if record_recipe:
                    _record_recipe_step(obj, cmd_norm, step_id)
                return True, "Snap under " + ref.name, obj

        if "snap to ground" in cmd_low or "drop to ground" in cmd_low or "on ground" in cmd_low:
            _ox0, _ox1, _oy0, _oy1, min_z, _oz1 = _world_bbox_bounds(obj)
            obj.location.z -= min_z
            if record_recipe:
                _record_recipe_step(obj, cmd_norm, step_id)
            return True, "Snapped " + obj.name + " to Z=0", obj

        if cmd_low.startswith(("move", "grab", "translate")):
            nums = _extract_all_numbers(cmd_low)
            if len(nums) >= 3 and not re.search(r"\b[xyz]\b", cmd_low):
                obj.location.x += nums[0]
                obj.location.y += nums[1]
                obj.location.z += nums[2]
            else:
                val = nums[0] if nums else 1.0
                if re.search(r"\b(up|z)\b", cmd_low):
                    obj.location.z += val
                elif re.search(r"\bdown\b", cmd_low):
                    obj.location.z -= abs(val)
                elif re.search(r"\b(right|x)\b", cmd_low):
                    obj.location.x += val
                elif re.search(r"\bleft\b", cmd_low):
                    obj.location.x -= abs(val)
                elif re.search(r"\b(forward|y)\b", cmd_low):
                    obj.location.y += val
                elif re.search(r"\bback\b", cmd_low):
                    obj.location.y -= abs(val)
                else:
                    obj.location.z += val
            if record_recipe:
                _record_recipe_step(obj, cmd_norm, step_id)
            return True, "Moved " + obj.name, obj

        if cmd_low.startswith(("set location", "location", "position")):
            nums = _extract_all_numbers(cmd_low)
            if len(nums) >= 3:
                obj.location = Vector((nums[0], nums[1], nums[2]))
                if record_recipe:
                    _record_recipe_step(obj, cmd_norm, step_id)
                return True, "Set location " + obj.name, obj

        if cmd_low.startswith("rotate"):
            nums = _extract_all_numbers(cmd_low)
            deg = nums[0] if nums else 45.0
            rad = math.radians(deg)
            if re.search(r"\bx\b", cmd_low):
                obj.rotation_euler.x += rad
            elif re.search(r"\by\b", cmd_low):
                obj.rotation_euler.y += rad
            else:
                obj.rotation_euler.z += rad
            if record_recipe:
                _record_recipe_step(obj, cmd_norm, step_id)
            return True, "Rotated " + obj.name + " by " + str(deg) + " deg", obj

        if cmd_low.startswith("scale"):
            nums = _extract_all_numbers(cmd_low)
            if len(nums) >= 3 and not re.search(r"\b[xyz]\b", cmd_low):
                obj.scale.x *= nums[0]
                obj.scale.y *= nums[1]
                obj.scale.z *= nums[2]
            else:
                val = nums[0] if nums else 1.5
                if re.search(r"\bx\b", cmd_low):
                    obj.scale.x *= val
                elif re.search(r"\by\b", cmd_low):
                    obj.scale.y *= val
                elif re.search(r"\bz\b", cmd_low):
                    obj.scale.z *= val
                else:
                    obj.scale *= val
            if record_recipe:
                _record_recipe_step(obj, cmd_norm, step_id)
            return True, "Scaled " + obj.name, obj

        # V17 & V18 Dimensions: "Size 0.9x0.9x3.2", "dimensions 2 3 4", "width 3", "height 2.5"
        m_size3 = re.search(
            r"\b(?:size|dimensions)\s+(-?\d+(?:\.\d+)?)\s*[x*, ]\s*(-?\d+(?:\.\d+)?)\s*[x*, ]\s*(-?\d+(?:\.\d+)?)",
            cmd_low,
        )
        if m_size3:
            bpy.context.view_layer.update()
            sx, sy, sz = float(m_size3.group(1)), float(m_size3.group(2)), float(m_size3.group(3))
            obj.dimensions = Vector((sx, sy, sz))
            if record_recipe:
                _record_recipe_step(obj, cmd_norm, step_id)
            return True, "Size " + str(sx) + "x" + str(sy) + "x" + str(sz), obj

        if any(k in cmd_low for k in ("width", "height", "length", "depth", "dimensions")):
            bpy.context.view_layer.update()
            changed = False
            if "dimensions" in cmd_low:
                nums = _extract_all_numbers(cmd_low)
                if len(nums) >= 3:
                    obj.dimensions = Vector((nums[0], nums[1], nums[2]))
                    changed = True
            else:
                w = _parse_float(cmd_low, "width", -1.0)
                l = _parse_float(cmd_low, "length", _parse_float(cmd_low, "depth", -1.0))
                h = _parse_float(cmd_low, "height", -1.0)
                if w > 0:
                    obj.dimensions.x = w
                    changed = True
                if l > 0:
                    obj.dimensions.y = l
                    changed = True
                if h > 0:
                    obj.dimensions.z = h
                    changed = True
            if changed:
                if record_recipe:
                    _record_recipe_step(obj, cmd_norm, step_id)
                return True, "Updated dimensions on " + obj.name, obj

        # 11. Modifiers & BMesh Ops (Bevel, Solidify, Subsurf, Array, Mirror, Extrude, Inset, Subdivide)
        if "bevel" in cmd_low and obj.type == "MESH":
            nums = _extract_all_numbers(cmd_low)
            width_b = _parse_float(cmd_low, "width", nums[0] if nums else 0.08)
            segs_b = max(1, min(12, _parse_int(cmd_low, "segments", 3)))
            mod = obj.modifiers.new(name="BF_Bevel", type="BEVEL")
            mod.width = width_b
            mod.segments = segs_b
            if record_recipe:
                _record_recipe_step(obj, cmd_norm, step_id)
            return True, "Added Bevel (" + str(width_b) + ") to " + obj.name, obj

        if "solidify" in cmd_low and obj.type == "MESH":
            nums = _extract_all_numbers(cmd_low)
            thick = _parse_float(cmd_low, "thickness", nums[0] if nums else 0.12)
            mod = obj.modifiers.new(name="BF_Solidify", type="SOLIDIFY")
            mod.thickness = thick
            if record_recipe:
                _record_recipe_step(obj, cmd_norm, step_id)
            return True, "Added Solidify to " + obj.name, obj

        if ("subsurf" in cmd_low or "subdivision" in cmd_low) and obj.type == "MESH":
            nums = _extract_all_numbers(cmd_low)
            lvl = max(1, min(4, int(nums[0]) if nums else 2))
            mod = obj.modifiers.new(name="BF_Subsurf", type="SUBSURF")
            mod.levels = lvl
            mod.render_levels = lvl
            if record_recipe:
                _record_recipe_step(obj, cmd_norm, step_id)
            return True, "Added Subsurf level " + str(lvl), obj

        if "array" in cmd_low and obj.type == "MESH":
            nums = _extract_all_numbers(cmd_low)
            cnt = max(2, min(100, int(nums[0]) if nums else 4))
            off = nums[1] if len(nums) >= 2 else 1.2
            mod = obj.modifiers.new(name="BF_Array", type="ARRAY")
            mod.count = cnt
            if re.search(r"\by\b", cmd_low):
                mod.relative_offset_displace = (0.0, off, 0.0)
            elif re.search(r"\bz\b", cmd_low):
                mod.relative_offset_displace = (0.0, 0.0, off)
            else:
                mod.relative_offset_displace = (off, 0.0, 0.0)
            if record_recipe:
                _record_recipe_step(obj, cmd_norm, step_id)
            return True, "Added Array x" + str(cnt), obj

        if "mirror" in cmd_low and obj.type == "MESH":
            mod = obj.modifiers.new(name="BF_Mirror", type="MIRROR")
            mod.use_axis[0] = ("x" in cmd_low) or not any(a in cmd_low for a in ("y", "z"))
            mod.use_axis[1] = "y" in cmd_low
            mod.use_axis[2] = "z" in cmd_low
            if record_recipe:
                _record_recipe_step(obj, cmd_norm, step_id)
            return True, "Added Mirror to " + obj.name, obj

        if "extrude" in cmd_low and obj.type == "MESH":
            nums = _extract_all_numbers(cmd_low)
            dist = nums[0] if nums else 0.5
            bm = bmesh.new()
            bm.from_mesh(obj.data)
            bm.faces.ensure_lookup_table()
            top_faces = [f for f in bm.faces if f.normal.z > 0.5] or list(bm.faces)
            ret = bmesh.ops.extrude_face_region(bm, geom=top_faces)
            ext_verts = [g for g in ret["geom"] if isinstance(g, bmesh.types.BMVert)]
            bmesh.ops.translate(bm, verts=ext_verts, vec=(0.0, 0.0, dist))
            bm.normal_update()
            bm.to_mesh(obj.data)
            bm.free()
            obj.data.update()
            if record_recipe:
                _record_recipe_step(obj, cmd_norm, step_id)
            return True, "Extruded top faces by " + str(dist), obj

        if "inset" in cmd_low and obj.type == "MESH":
            nums = _extract_all_numbers(cmd_low)
            thick = nums[0] if nums else 0.12
            bm = bmesh.new()
            bm.from_mesh(obj.data)
            bm.faces.ensure_lookup_table()
            top_faces = [f for f in bm.faces if f.normal.z > 0.5] or list(bm.faces)
            bmesh.ops.inset_individual(bm, faces=top_faces, thickness=thick, depth=0.0)
            bm.normal_update()
            bm.to_mesh(obj.data)
            bm.free()
            obj.data.update()
            if record_recipe:
                _record_recipe_step(obj, cmd_norm, step_id)
            return True, "Inset faces by " + str(thick), obj

        if "subdivide" in cmd_low and obj.type == "MESH":
            nums = _extract_all_numbers(cmd_low)
            cuts = max(1, min(6, int(nums[0]) if nums else 2))
            bm = bmesh.new()
            bm.from_mesh(obj.data)
            bmesh.ops.subdivide_edges(bm, edges=list(bm.edges), cuts=cuts, use_grid_fill=True)
            bm.to_mesh(obj.data)
            bm.free()
            obj.data.update()
            if record_recipe:
                _record_recipe_step(obj, cmd_norm, step_id)
            return True, "Subdivided " + obj.name + " (" + str(cuts) + " cuts)", obj

        if cmd_low == "edit mode":
            try:
                bpy.ops.object.mode_set(mode="EDIT")
                return True, "Entered Edit Mode", obj
            except Exception as e:
                return False, "Edit mode failed: " + str(e), obj

        if cmd_low == "object mode":
            _ensure_object_mode()
            return True, "Entered Object Mode", obj

    return False, "Unrecognized command: " + cmd_norm, obj


# ==============================================================================
# LAYER 2 & 3: CHUNKED FAST BATCH QUEUE + RAM-SAFE UNDO TIMER LOOP
# ==============================================================================

def _ingest_queue_file():
    q_path = _tmp_file("bf_cmd_queue.jsonl")
    if not os.path.exists(q_path):
        return
    proc_path = q_path + ".proc"
    try:
        os.replace(q_path, proc_path)
    except Exception:
        return

    try:
        with open(proc_path, "r", encoding="utf-8") as f:
            lines = f.readlines()
    except Exception:
        lines = []
    try:
        os.remove(proc_path)
    except Exception:
        pass

    for line in lines:
        s = line.strip()
        if not s:
            continue
        try:
            item = json.loads(s)
        except Exception:
            continue
        if not isinstance(item, dict):
            continue
        itype = item.get("type", "")
        if itype == "batch":
            batch_id = str(item.get("batch_id", "batch"))
            sub_items = item.get("items", [])
            if sub_items:
                _PENDING_QUEUE.append({
                    "type": "_batch_start",
                    "batch_id": batch_id,
                    "total": len(sub_items),
                })
                for sub in sub_items:
                    if isinstance(sub, dict):
                        _PENDING_QUEUE.append({
                            "type": "natural",
                            "query": str(sub.get("cmd", "")),
                            "step_id": sub.get("step_id", -1),
                            "batch_id": batch_id,
                        })
                    else:
                        _PENDING_QUEUE.append({
                            "type": "natural",
                            "query": str(sub),
                            "step_id": -1,
                            "batch_id": batch_id,
                        })
                _PENDING_QUEUE.append({
                    "type": "_batch_end",
                    "batch_id": batch_id,
                    "total": len(sub_items),
                })
        else:
            _PENDING_QUEUE.append(item)


def _dispatch_single_item(item):
    itype = item.get("type", "")

    if itype == "_batch_start":
        _BATCH_STATE["active"] = True
        _BATCH_STATE["batch_id"] = item.get("batch_id", "")
        _BATCH_STATE["total"] = int(item.get("total", 0))
        _BATCH_STATE["done"] = 0
        _BATCH_STATE["errors"] = 0
        _BATCH_STATE["t0"] = time.monotonic()
        _write_status("Batch started: 0/" + str(_BATCH_STATE["total"]))
        return False

    if itype == "_batch_end":
        elapsed = max(0.01, time.monotonic() - _BATCH_STATE["t0"])
        done = _BATCH_STATE["done"]
        total = _BATCH_STATE["total"]
        errs = _BATCH_STATE["errors"]
        _BATCH_STATE["active"] = False
        _prune_orphans()
        _save_recipes_disk()
        if bpy is not None:
            try:
                bpy.context.view_layer.update()
            except Exception:
                pass
            try:
                bpy.ops.ed.undo_push(message="BF Batch (" + str(done) + " steps)")
            except Exception:
                pass
        _write_status(
            "Batch done: " + str(done) + "/" + str(total)
            + (" (" + str(errs) + " err)" if errs else "")
            + " in " + "{:.2f}s".format(elapsed)
        )
        return True

    if itype == "highlight_obj":
        _highlight_object(item.get("obj_name", ""))
        return True

    if itype == "clear_highlight":
        _clear_highlight()
        _write_status("Highlight cleared")
        return False

    if itype == "rebuild_obj":
        _rebuild_single_object(
            item.get("obj_name", ""),
            item.get("recipe", []),
            item.get("edited_step_id", -1),
        )
        return True

    if itype == "transform":
        op = str(item.get("op", "G")).upper()
        axis = str(item.get("axis", "")).upper()
        val = float(item.get("value", 1.0))
        cmd_map = {"G": "move", "R": "rotate", "S": "scale"}
        q = cmd_map.get(op, "move") + (" " + axis if axis else "") + " " + str(val)
        ok, msg, obj = _execute_natural_core(q, record_recipe=True, step_id=item.get("step_id", -1))
        if not _BATCH_STATE["active"] and bpy is not None:
            try:
                bpy.ops.ed.undo_push(message="BF " + q)
            except Exception:
                pass
        _write_status(msg)
        return False

    if itype in ("natural", "cmd"):
        query = str(item.get("query", item.get("cmd", "")))
        step_id = item.get("step_id", -1)
        batch_id = item.get("batch_id", "")
        heavy = _is_heavy_command(query.lower())
        ok, msg, obj = _execute_natural_core(query, record_recipe=True, step_id=step_id)
        obj_name = obj.name if obj is not None else ""
        r_len = len(_RECIPES_CACHE.get(obj_name, [])) if obj_name else 0
        _emit_step_ack(step_id, batch_id, obj_name, query, ok, msg, r_len)
        if _BATCH_STATE["active"]:
            _BATCH_STATE["done"] += 1
            if not ok:
                _BATCH_STATE["errors"] += 1
            if _BATCH_STATE["done"] % 60 == 0:
                _prune_orphans()
            if _BATCH_STATE["done"] % 10 == 0:
                _write_status(
                    "Batch " + str(_BATCH_STATE["done"]) + "/" + str(_BATCH_STATE["total"]) + ": " + obj_name
                )
        else:
            if bpy is not None:
                try:
                    bpy.context.view_layer.update()
                    bpy.ops.ed.undo_push(message="BF: " + query[:40])
                except Exception:
                    pass
            _save_recipes_disk()
            _write_status(msg)
        return heavy

    if itype == "shortcut":
        key = str(item.get("key", "")).upper()
        ctrl = bool(item.get("ctrl", False))
        shift = bool(item.get("shift", False))
        if ctrl and key == "Z":
            _execute_natural_core("redo" if shift else "undo", record_recipe=False)
        elif shift and key == "D":
            _execute_natural_core("duplicate", record_recipe=True)
        elif key == "X":
            _execute_natural_core("delete", record_recipe=False)
        elif key == "A":
            _execute_natural_core("deselect all" if shift else "select all", record_recipe=False)
        return False

    if itype == "numpad":
        code = str(item.get("code", "")).strip()
        if bpy is not None:
            view_map = {"1": "FRONT", "3": "RIGHT", "7": "TOP"}
            if code in view_map:
                try:
                    for area in bpy.context.screen.areas:
                        if area.type == "VIEW_3D":
                            with bpy.context.temp_override(area=area):
                                bpy.ops.view3d.view_axis(type=view_map[code])
                            break
                except Exception:
                    pass
        return False

    if itype == "simple":
        st = str(item.get("action", item.get("simple", ""))).lower()
        if st == "undo":
            _execute_natural_core("undo", record_recipe=False)
        elif st == "redo":
            _execute_natural_core("redo", record_recipe=False)
        elif st == "clear_scene":
            _execute_natural_core("clear scene", record_recipe=False)
        return True

    return False


def _bf_timer_tick():
    try:
        _ingest_queue_file()
        if not _PENDING_QUEUE:
            return TICK_INTERVAL_SEC

        t0 = time.monotonic()
        executed = 0
        while _PENDING_QUEUE and executed < MAX_STEPS_PER_TICK:
            item = _PENDING_QUEUE.popleft()
            try:
                is_heavy = _dispatch_single_item(item)
            except Exception as exc:
                is_heavy = True
                _write_status("Bridge error: " + str(exc)[:120])
            executed += 1
            if is_heavy or (time.monotonic() - t0) >= MAX_TICK_BUDGET_SEC:
                break
    except Exception:
        pass
    return TICK_INTERVAL_SEC


def register():
    global _TIMER_REGISTERED
    if bpy is None or _TIMER_REGISTERED:
        return
    try:
        bpy.app.timers.register(_bf_timer_tick, first_interval=0.2, persistent=True)
        _TIMER_REGISTERED = True
        _write_status("BF Native Bridge V18 Ready")
    except Exception:
        pass


def unregister():
    global _TIMER_REGISTERED
    _TIMER_REGISTERED = False


if __name__ == "__main__" or bpy is not None:
    register()
