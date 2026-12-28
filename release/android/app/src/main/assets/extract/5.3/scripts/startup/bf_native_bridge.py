"""
bf_native_bridge.py - Built-in Native Android <-> Blender 5.3 Python Command Bridge.
Auto-loaded by Blender from 5.3/scripts/startup/ on every launch (no add-on install needed!).

Reads atomic JSON-lines commands from $TMPDIR/bf_cmd_queue.jsonl every 40ms:
  - 100% cursor-independent VIEW_3D execution (works even if finger last touched keyboard/timeline!).
  - Exact numeric transforms (SX9, SZ5, SY2, Scale Z 10, Rotate Z 45, Move X -2) with ZERO mouse drift!
  - Full Blender toolbar tool synchronization (G->Move, R->Rotate, S->Scale, W->Select, Ctrl+R->Loop Cut, Ctrl+B->Bevel).
  - Direct voice primitives (Add Cube / Sphere / Cylinder / Plane / Cone / Torus / Monkey / Light / Camera).
  - Direct shading (Wireframe / Solid / Material / Rendered / X-Ray), Sidebar (N), Toolbar (T), Numpad views.
"""

import json
import math
import os
import bpy

_POLL_INTERVAL = 0.04
_REGISTERED = False

_TOOL_FOR_OP = {
    "G": "builtin.move",
    "R": "builtin.rotate",
    "S": "builtin.scale",
    "W": "builtin.select_box",
    "E": "builtin.extrude_region",
    "I": "builtin.inset_faces",
    "K": "builtin.knife",
}


def _queue_path():
    tmp = os.environ.get("TMPDIR") or "/tmp"
    return os.path.join(tmp, "bf_cmd_queue.jsonl")


def _ready_path():
    tmp = os.environ.get("TMPDIR") or "/tmp"
    return os.path.join(tmp, "bf_bridge_ready")


def _get_view3d_override():
    wm = getattr(bpy.context, "window_manager", None)
    if not wm:
        return None
    for win in wm.windows:
        scr = win.screen
        if not scr:
            continue
        for area in scr.areas:
            if area.type == "VIEW_3D":
                region = next((r for r in area.regions if r.type == "WINDOW"), None)
                if region is not None:
                    return {
                        "window": win,
                        "screen": scr,
                        "area": area,
                        "region": region,
                    }
    return None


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
        return
    try:
        bpy.ops.wm.tool_set_by_id(name=tool_id)
    except Exception:
        pass


def _push_undo(msg):
    try:
        bpy.ops.ed.undo_push(message=msg)
    except Exception:
        pass


def _ensure_selection(ctx):
    """If nothing is selected in Object Mode, auto-select active object so voice/ink transforms still work."""
    if ctx.mode == "OBJECT":
        if not ctx.selected_objects and ctx.active_object is not None:
            try:
                ctx.active_object.select_set(True)
            except Exception:
                pass


def _exec_transform(ctx, cmd):
    op = str(cmd.get("op", "")).upper()
    axis = str(cmd.get("axis", "")).upper()
    val = cmd.get("value")
    if val is None:
        return

    try:
        num = float(val)
    except (TypeError, ValueError):
        return

    _ensure_selection(ctx)

    # Sync Blender's official left-toolbar tool so active tool always matches!
    if op in _TOOL_FOR_OP:
        if op != "E" or ctx.mode == "EDIT_MESH":
            _set_tool(_TOOL_FOR_OP[op])

    cx = axis == "X"
    cy = axis == "Y"
    cz = axis == "Z"
    has_axis = cx or cy or cz

    if op == "S":
        if cx:
            vec = (num, 1.0, 1.0)
        elif cy:
            vec = (1.0, num, 1.0)
        elif cz:
            vec = (1.0, 1.0, num)
        else:
            vec = (num, num, num)
        try:
            if has_axis:
                bpy.ops.transform.resize(value=vec, constraint_axis=(cx, cy, cz))
            else:
                bpy.ops.transform.resize(value=vec)
            _push_undo(f"Scale {axis} {num:g}".strip())
        except Exception:
            # Fallback direct scale in Object Mode
            for obj in ctx.selected_objects:
                obj.scale.x *= vec[0]
                obj.scale.y *= vec[1]
                obj.scale.z *= vec[2]
            _push_undo(f"Scale {axis} {num:g}".strip())

    elif op == "R":
        rot_axis = axis if has_axis else "Z"
        rad = math.radians(num)
        try:
            bpy.ops.transform.rotate(
                value=rad,
                orient_axis=rot_axis,
                orient_type="GLOBAL",
                constraint_axis=(rot_axis == "X", rot_axis == "Y", rot_axis == "Z"),
            )
            _push_undo(f"Rotate {rot_axis} {num:g}")
        except Exception:
            idx = {"X": 0, "Y": 1, "Z": 2}[rot_axis]
            for obj in ctx.selected_objects:
                obj.rotation_euler[idx] += rad
            _push_undo(f"Rotate {rot_axis} {num:g}")

    elif op == "G":
        if cx:
            vec = (num, 0.0, 0.0)
        elif cy:
            vec = (0.0, num, 0.0)
        elif cz:
            vec = (0.0, 0.0, num)
        else:
            vec = (num, 0.0, 0.0)
        try:
            if has_axis:
                bpy.ops.transform.translate(value=vec, constraint_axis=(cx, cy, cz))
            else:
                bpy.ops.transform.translate(value=vec)
            _push_undo(f"Move {axis} {num:g}".strip())
        except Exception:
            for obj in ctx.selected_objects:
                obj.location.x += vec[0]
                obj.location.y += vec[1]
                obj.location.z += vec[2]
            _push_undo(f"Move {axis} {num:g}".strip())

    elif op == "E":
        if _ensure_edit_mode(ctx):
            if cx:
                vec = (num, 0.0, 0.0)
            elif cy:
                vec = (0.0, num, 0.0)
            elif cz:
                vec = (0.0, 0.0, num)
            else:
                vec = (0.0, 0.0, num)
            bpy.ops.mesh.extrude_region_move(
                TRANSFORM_OT_translate={
                    "value": vec,
                    "constraint_axis": (cx, cy, cz) if has_axis else (False, False, True),
                }
            )
            _push_undo(f"Extrude {axis} {num:g}".strip())


def _exec_add_primitive(ctx, prim):
    p = str(prim or "").upper()
    if p == "CUBE":
        bpy.ops.mesh.primitive_cube_add()
    elif p == "SPHERE":
        bpy.ops.mesh.primitive_uv_sphere_add()
    elif p == "ICOSPHERE":
        bpy.ops.mesh.primitive_ico_sphere_add()
    elif p == "CYLINDER":
        bpy.ops.mesh.primitive_cylinder_add()
    elif p == "PLANE":
        bpy.ops.mesh.primitive_plane_add()
    elif p == "CONE":
        bpy.ops.mesh.primitive_cone_add()
    elif p == "TORUS":
        bpy.ops.mesh.primitive_torus_add()
    elif p == "CIRCLE":
        bpy.ops.mesh.primitive_circle_add()
    elif p == "MONKEY":
        bpy.ops.mesh.primitive_monkey_add()
    elif p == "LIGHT":
        bpy.ops.object.light_add(type="POINT")
    elif p == "CAMERA":
        bpy.ops.object.camera_add()
    else:
        return
    _push_undo(f"Add {p.title()}")


def _exec_shortcut(ctx, area, cmd):
    key = str(cmd.get("key", "")).upper()
    ctrl = bool(cmd.get("ctrl", False))
    shift = bool(cmd.get("shift", False))
    alt = bool(cmd.get("alt", False))
    m = ctx.mode

    # Safety: never allow Ctrl+Q to abruptly quit Blender
    if ctrl and key == "Q":
        return

    if not ctrl and not shift and not alt:
        if key in ("W", "G", "R", "S"):
            _set_tool(_TOOL_FOR_OP[key])
            return
        if key == "E":
            if m == "EDIT_MESH":
                _set_tool("builtin.extrude_region")
            return
        if key == "I":
            if m == "EDIT_MESH":
                _set_tool("builtin.inset_faces")
            return
        if key == "K":
            if m == "EDIT_MESH":
                _set_tool("builtin.knife")
            return
        if key == "N":
            if area and area.spaces.active:
                area.spaces.active.show_region_ui = not area.spaces.active.show_region_ui
            return
        if key == "T":
            if area and area.spaces.active:
                area.spaces.active.show_region_toolbar = not area.spaces.active.show_region_toolbar
            return
        if key == "A":
            (bpy.ops.mesh.select_all if m == "EDIT_MESH" else bpy.ops.object.select_all)(action="TOGGLE")
            return
        if key == "Z":
            bpy.ops.wm.call_menu_pie(name="VIEW3D_MT_shading_pie")
            return
        if key == "X":
            if m == "EDIT_MESH":
                bpy.ops.wm.call_menu(name="VIEW3D_MT_edit_mesh_delete")
            else:
                _ensure_selection(ctx)
                bpy.ops.object.delete(use_global=False)
                _push_undo("Delete")
            return
        if key == "F" and m == "EDIT_MESH":
            bpy.ops.mesh.edge_face_add()
            _push_undo("Fill Face")
            return
        if key == "M":
            if m == "EDIT_MESH":
                bpy.ops.wm.call_menu(name="VIEW3D_MT_edit_mesh_merge")
            else:
                bpy.ops.object.move_to_collection("INVOKE_DEFAULT")
            return
        if key == "P" and m == "EDIT_MESH":
            bpy.ops.wm.call_menu(name="VIEW3D_MT_edit_mesh_separate")
            return
        if key == "H":
            (bpy.ops.mesh.hide if m == "EDIT_MESH" else bpy.ops.object.hide_view_set)(unselected=False)
            _push_undo("Hide")
            return
        if key == "Q":
            bpy.ops.wm.call_menu(name="SCREEN_MT_user_menu")
            return
        if key == "TAB":
            obj = ctx.active_object
            if obj and obj.type == "MESH":
                bpy.ops.object.mode_set(mode="OBJECT" if m == "EDIT_MESH" else "EDIT")
            return
        if key == "1":
            if _ensure_edit_mode(ctx):
                ctx.tool_settings.mesh_select_mode = (True, False, False)
            return
        if key == "2":
            if _ensure_edit_mode(ctx):
                ctx.tool_settings.mesh_select_mode = (False, True, False)
            return
        if key == "3":
            if _ensure_edit_mode(ctx):
                ctx.tool_settings.mesh_select_mode = (False, False, True)
            return
        if key == "F3":
            bpy.ops.wm.search_menu()
            return

    if ctrl and not shift and not alt:
        if key == "R":
            if _ensure_edit_mode(ctx):
                _set_tool("builtin.loop_cut")
            return
        if key == "B":
            if _ensure_edit_mode(ctx):
                _set_tool("builtin.bevel")
            return
        if key == "Z":
            bpy.ops.ed.undo()
            return
        if key == "S":
            try:
                bpy.ops.wm.save_mainfile("INVOKE_DEFAULT")
            except Exception:
                pass
            return
        if key == "A":
            bpy.ops.wm.call_menu(name="VIEW3D_MT_object_apply")
            return
        if key == "J" and m == "OBJECT":
            bpy.ops.object.join()
            _push_undo("Join")
            return
        if key == "P" and m == "OBJECT":
            bpy.ops.wm.call_menu(name="VIEW3D_MT_object_parent")
            return
        if key == "I":
            (bpy.ops.mesh.select_all if m == "EDIT_MESH" else bpy.ops.object.select_all)(action="INVERT")
            return
        if key == "E" and m == "EDIT_MESH":
            bpy.ops.wm.call_menu(name="VIEW3D_MT_edit_mesh_edges")
            return
        if key == "F" and m == "EDIT_MESH":
            bpy.ops.wm.call_menu(name="VIEW3D_MT_edit_mesh_faces")
            return
        if key == "V" and m == "EDIT_MESH":
            bpy.ops.wm.call_menu(name="VIEW3D_MT_edit_mesh_vertices")
            return

    if ctrl and shift and not alt:
        if key == "Z":
            bpy.ops.ed.redo()
            return
        if key == "B":
            if _ensure_edit_mode(ctx):
                _set_tool("builtin.bevel")
            return

    if shift and not ctrl and not alt:
        if key == "A":
            bpy.ops.wm.call_menu(name="VIEW3D_MT_mesh_add" if m == "EDIT_MESH" else "VIEW3D_MT_add")
            return
        if key == "D":
            if m == "EDIT_MESH":
                bpy.ops.mesh.duplicate_move("INVOKE_DEFAULT")
            else:
                bpy.ops.object.duplicate(linked=False)
                _set_tool("builtin.move")
                _push_undo("Duplicate")
            return
        if key == "S":
            bpy.ops.wm.call_menu_pie(name="VIEW3D_MT_snap_pie")
            return
        if key == "N" and m == "EDIT_MESH":
            bpy.ops.mesh.normals_make_consistent(inside=False)
            _push_undo("Recalculate Normals")
            return
        if key == "R":
            bpy.ops.screen.repeat_last()
            return
        if key == "H":
            (bpy.ops.mesh.hide if m == "EDIT_MESH" else bpy.ops.object.hide_view_set)(unselected=True)
            _push_undo("Hide Unselected")
            return

    if alt and not ctrl and not shift:
        if key == "Z":
            if area and area.spaces.active:
                sh = area.spaces.active.shading
                sh.show_xray = not sh.show_xray
            return
        if key == "A":
            (bpy.ops.mesh.select_all if m == "EDIT_MESH" else bpy.ops.object.select_all)(action="DESELECT")
            return
        if key == "H":
            (bpy.ops.mesh.reveal() if m == "EDIT_MESH" else bpy.ops.object.hide_view_clear())
            _push_undo("Unhide")
            return
        if key == "G" and m == "OBJECT":
            bpy.ops.object.location_clear()
            _push_undo("Clear Location")
            return
        if key == "R" and m == "OBJECT":
            bpy.ops.object.rotation_clear()
            _push_undo("Clear Rotation")
            return
        if key == "S":
            if m == "EDIT_MESH":
                bpy.ops.transform.shrink_fatten("INVOKE_DEFAULT")
            else:
                bpy.ops.object.scale_clear()
                _push_undo("Clear Scale")
            return
        if key == "E" and m == "EDIT_MESH":
            bpy.ops.wm.call_menu(name="VIEW3D_MT_edit_mesh_extrude")
            return


def _exec_numpad(ctx, code, ctrl=False):
    c = str(code or "").upper()
    if c == "7":
        bpy.ops.view3d.view_axis(type="BOTTOM" if ctrl else "TOP")
    elif c == "1":
        bpy.ops.view3d.view_axis(type="BACK" if ctrl else "FRONT")
    elif c == "3":
        bpy.ops.view3d.view_axis(type="LEFT" if ctrl else "RIGHT")
    elif c == "8":
        bpy.ops.view3d.view_orbit(type="ORBITUP")
    elif c == "2":
        bpy.ops.view3d.view_orbit(type="ORBITDOWN")
    elif c == "4":
        bpy.ops.view3d.view_orbit(type="ORBITLEFT")
    elif c == "6":
        bpy.ops.view3d.view_orbit(type="ORBITRIGHT")
    elif c == "9":
        bpy.ops.view3d.view_orbit(angle=math.pi, type="ORBITRIGHT")
    elif c == "5":
        bpy.ops.view3d.view_persportho()
    elif c == "0":
        bpy.ops.view3d.view_camera()
    elif c == ".":
        try:
            if ctx.selected_objects or ctx.mode == "EDIT_MESH":
                bpy.ops.view3d.view_selected()
            else:
                bpy.ops.view3d.view_all()
        except Exception:
            try:
                bpy.ops.view3d.view_all()
            except Exception:
                pass
    elif c == "/":
        bpy.ops.view3d.localview()
    elif c == "+":
        bpy.ops.view3d.zoom(delta=1)
    elif c == "-":
        bpy.ops.view3d.zoom(delta=-1)


def _exec_shading(area, mode):
    if not area or not area.spaces.active:
        return
    m = str(mode or "").upper()
    if m in ("WIREFRAME", "SOLID", "MATERIAL", "RENDERED"):
        area.spaces.active.shading.type = m
    elif m == "XRAY":
        sh = area.spaces.active.shading
        sh.show_xray = not sh.show_xray


def _dispatch_command(cmd):
    ov = _get_view3d_override()
    if not ov:
        return
    area = ov["area"]
    kind = str(cmd.get("type", "")).lower()

    with bpy.context.temp_override(**ov):
        ctx = bpy.context
        if kind == "transform":
            _exec_transform(ctx, cmd)
        elif kind == "shortcut":
            _exec_shortcut(ctx, area, cmd)
        elif kind == "numpad":
            _exec_numpad(ctx, cmd.get("code"), bool(cmd.get("ctrl", False)))
        elif kind == "add":
            _exec_add_primitive(ctx, cmd.get("primitive"))
        elif kind == "shading":
            _exec_shading(area, cmd.get("mode"))
        elif kind == "play_toggle":
            bpy.ops.screen.animation_play()
        elif kind == "undo":
            bpy.ops.ed.undo()
        elif kind == "redo":
            bpy.ops.ed.redo()

    try:
        area.tag_redraw()
    except Exception:
        pass


def _poll_bf_queue():
    qpath = _queue_path()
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
        with open(_ready_path(), "w", encoding="utf-8") as f:
            f.write("1")
    except Exception:
        pass
    try:
        if not bpy.app.timers.is_registered(_poll_bf_queue):
            bpy.app.timers.register(_poll_bf_queue, first_interval=0.25, persistent=True)
        print("[BFBridge] Native Android <-> Blender Python bridge READY.")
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
