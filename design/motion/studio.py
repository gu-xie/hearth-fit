"""Hearth Fit · MoveKit-inspired anatomical training studio in metres. Blender 4.5 LTS."""

import argparse
import math
import sys
import time
from functools import cache
from importlib import import_module
from math import cos, pi, sin
from math import radians as rad
from pathlib import Path

import bpy
import numpy as np
from mathutils import Vector
from scipy.interpolate import CubicSpline

import anatomy
from anatomy import BASE_ACTIVATION, MUSCLE_IDS
from timeline import PHASE_FRAMES, Pose, poses


def V(x, y, z):
    return np.array([x, y, z], float)


X, Y, Z = V(1, 0, 0), V(0, 1, 0), V(0, 0, 1)
O = X * 0

if __name__ == "__main__":
    sys.modules["studio"] = sys.modules[__name__]

BASE_MUSCLES = dict(bench="Chest", row="Back", squat="Quads", curl="Biceps", press="Shoulders")
TINTS = {"push": "23A8F9", "pull": "965AFA", "legs": "FF882D"}


def muscle_activation(lift, t=0.5):
    return anatomy.muscle_activation(sys.modules[__name__], lift, t)


@cache
def extensions():
    registry = {}
    for family in (*TINTS, "stations", "core"):
        module = import_module(family)
        for key in module.MOVES:
            if key in BASE_MUSCLES or key in registry:
                raise ValueError(f"Duplicate pose {key}")
            registry[key] = module
    return registry


def muscle(lift):
    if lift in BASE_MUSCLES:
        return BASE_MUSCLES[lift]
    return extensions()[lift].MOVES[lift]["muscle"]


def vec(p):
    return Vector(p.tolist())


def unit(p):
    return p / np.linalg.norm(p)


def mix(a, b, t):
    return (1 - t) * a + t * b


def cap(z, lo, hi):
    return max(lo, min(hi, z))


def square(x):
    return x * x


def sincos(a):
    return sin(rad(a)), cos(rad(a))


def across(d, ref):
    d = unit(d)
    a = ref - d * np.dot(d, ref)
    return unit(a) if np.linalg.norm(a) > 1e-7 else across(d, X if abs(d[0]) < 0.8 else Y)


def basis(w, r=X):
    w = unit(w)
    u = across(w, r)
    v = np.cross(w, u)
    return u, v, w


def rotate_pair(u, v, angle):
    s, c = sincos(angle)
    return u * c + v * s, -u * s + v * c


def ik(a, b, r, R, pole):
    diff = b - a
    dist = np.linalg.norm(diff)
    axis = unit(diff)
    if dist > r + R + 0.00005 or dist < abs(r - R):
        raise ValueError(("reach", dist, r + R, a, b))
    proj = (dist * dist + r * r - R * R) / (2 * dist)
    return a + proj * axis + math.sqrt(max(0, r * r - proj * proj)) * across(axis, pole)


def rgb(h):
    if type(h) != str:
        return h
    s = [int(h.strip("#")[k : k + 2], 16) / 255 for k in [0, 2, 4]]
    return tuple(v / 12.92 if v <= 0.04045 else ((v + 0.055) / 1.055) ** 2.4 for v in s)


def mat(name, col, rough=0.5, metal=0, glow=0, coat=0, sheen=0, spec=0.45):
    m = bpy.data.materials.new(name)
    m.use_nodes = True
    p = m.node_tree.nodes.get("Principled BSDF")
    p.inputs["Base Color"].default_value = (*rgb(col), 1)
    p.inputs["Roughness"].default_value = rough
    p.inputs["Metallic"].default_value = metal
    p.inputs["Specular IOR Level"].default_value = spec
    if glow:
        p.inputs["Emission Color"].default_value = (*rgb(col), 1)
        p.inputs["Emission Strength"].default_value = glow
    if coat:
        p.inputs["Coat Weight"].default_value = coat
    if sheen:
        p.inputs["Sheen Weight"].default_value = sheen
    return m


# Mesh builder. Every frame uses the same topology. Only vertex positions and color attributes change.
class Sculpture:
    def __init__(self):
        self.verts = []
        self.m_attrs = []
        self.f_attrs = []
        self.faces = []
        self.idx = []
        self.uvs = []
        self.colors = []
        self.count = 0
        self.obj = None
        self.init = True

    def begin(self):
        self.verts = []
        self.m_attrs = []
        self.f_attrs = []
        self.count = 0
        self.init = self.obj is None

    def points(self, p, m_attr=None, f_attr=None):
        start = self.count
        arr = np.reshape(p, (-1, 3))
        n = len(arr)
        self.verts.append(arr)
        if m_attr is None:
            ma = np.empty((n, 4), dtype="f")
            ma[:, 0] = 0.0
            ma[:, 1] = 0.0
            ma[:, 2] = 0.0
            ma[:, 3] = 1.0
        else:
            ma = np.reshape(m_attr, (n, 4)).astype("f", copy=False)
        if f_attr is None:
            fa = np.empty((n, 4), dtype="f")
            fa[:, 0] = 0.0
            fa[:, 1] = 0.0
            fa[:, 2] = 0.0
            fa[:, 3] = 0.5
        else:
            fa = np.reshape(f_attr, (n, 4)).astype("f", copy=False)
        self.m_attrs.append(ma)
        self.f_attrs.append(fa)
        self.count += n
        return start

    def face(self, f, m, uv=None):
        if not self.init:
            return
        if m not in self.colors:
            self.colors.append(m)
        self.idx.append(self.colors.index(m))
        self.faces.append(f)
        if uv is None:
            self.uvs.extend([(0.5, 0.5)] * len(f))
        else:
            self.uvs.extend(uv)

    def rings(self, pts, m, closed=True, cyclic=True, reverse=False, uvs=None, m_attr=None, f_attr=None):
        rows, n = pts.shape[:2]
        base = self.points(pts, m_attr=m_attr, f_attr=f_attr)
        if not self.init:
            return
        if uvs is None:
            u_denom = float(n) if cyclic else float(max(1, n - 1))
            v_denom = float(max(1, rows - 1))
            u_arr = np.arange(n, dtype=float) / u_denom
            v_arr = np.arange(rows, dtype=float) / v_denom
        for i in range(rows - 1):
            k = base + i * n
            for j in range(n if cyclic else n - 1):
                l = (j + 1) % n
                f = (k + j, k + l, k + n + l, k + n + j)
                if uvs is not None:
                    uv = (
                        (float(uvs[i, j, 0]), float(uvs[i, j, 1])),
                        (float(uvs[i, l, 0]), float(uvs[i, l, 1])),
                        (float(uvs[i + 1, l, 0]), float(uvs[i + 1, l, 1])),
                        (float(uvs[i + 1, j, 0]), float(uvs[i + 1, j, 1])),
                    )
                else:
                    u0 = float(u_arr[j])
                    u1 = 1.0 if (cyclic and j == n - 1) else float(u_arr[l])
                    v0 = float(v_arr[i])
                    v1 = float(v_arr[i + 1])
                    uv = ((u0, v0), (u1, v0), (u1, v1), (u0, v1))
                self.face(f[::-1] if reverse else f, m if not callable(m) else m(i, j), uv[::-1] if reverse else uv)
        if closed:
            a = tuple(range(base, base + n))
            b = tuple(range(base + (rows - 1) * n, base + rows * n))
            self.face(a if reverse else a[::-1], m if not callable(m) else m(0, 0), [(0.5, 0.0)] * n)
            self.face(b[::-1] if reverse else b, m if not callable(m) else m(rows - 2, 0), [(0.5, 1.0)] * n)

    def finish(self):
        positions = np.concatenate(self.verts).astype("f")
        m_data = np.concatenate(self.m_attrs).astype("f")
        f_data = np.concatenate(self.f_attrs).astype("f")
        if self.init:
            mesh = bpy.data.meshes.new("Form")
            mesh.from_pydata(positions.tolist(), [], self.faces)
            mesh.update()
            for m in self.colors:
                mesh.materials.append(m)
            mesh.polygons.foreach_set("material_index", np.array(self.idx, dtype="i"))
            mesh.polygons.foreach_set("use_smooth", np.ones(len(self.idx), dtype=bool))
            uv_layer = mesh.uv_layers.new(name="FiberUV")
            flat_uv = np.array(self.uvs, dtype="f").ravel()
            assert len(flat_uv) == 2 * len(mesh.loops), (len(flat_uv), 2 * len(mesh.loops))
            uv_layer.data.foreach_set("uv", flat_uv)
            ca_m = mesh.color_attributes.new(name="MuscleAttr", type="FLOAT_COLOR", domain="POINT")
            ca_m.data.foreach_set("color", m_data.ravel())
            ca_f = mesh.color_attributes.new(name="FiberAttr", type="FLOAT_COLOR", domain="POINT")
            ca_f.data.foreach_set("color", f_data.ravel())
            self.obj = bpy.data.objects.new("Motion study", mesh)
            bpy.context.collection.objects.link(self.obj)
            print("Rig |", len(positions), "vertices,", len(self.faces), "surfaces", flush=True)
        else:
            mesh = self.obj.data
            assert len(positions) == len(mesh.vertices), (len(positions), len(mesh.vertices))
            mesh.vertices.foreach_set("co", positions.ravel())
            mesh.color_attributes["MuscleAttr"].data.foreach_set("color", m_data.ravel())
            mesh.color_attributes["FiberAttr"].data.foreach_set("color", f_data.ravel())
            mesh.update()
        self.obj.update_tag()


mesh = Sculpture()


# A profile is a sequence of [height, lateral radius, depth, forward shift, lateral shift].
def loft(
    origin,
    axis,
    profile,
    m,
    side=X,
    n=36,
    sub=3,
    pow=1,
    front=None,
    modifier=None,
    arc=None,
    caps=True,
    attrs_fn=None,
):
    arr = np.array([list(r) + [0] * (5 - len(r)) for r in profile], float)
    if sub > 1:
        span = np.arange(len(arr))
        ts = np.linspace(0, span[-1], sub * (len(arr) - 1) + 1)
        arr = CubicSpline(span, arr)(ts)
    z, rx, ry, offy, offx = arr.T
    u, v, w = basis(axis, side)
    if front is not None and np.dot(front, v) < 0:
        v = -v
    ang = np.linspace(*(arc if arc else (0, 2 * pi)), n, endpoint=bool(arc))
    ca = np.cos(ang)
    sa = np.sin(ang)
    if pow != 1:
        ca = np.sign(ca) * abs(ca) ** pow
        sa = np.sign(sa) * abs(sa) ** pow
    a = offx[:, None] + np.maximum(0.0001, rx[:, None]) * ca
    b = offy[:, None] + np.maximum(0.0001, ry[:, None]) * sa
    c = np.broadcast_to(z[:, None], a.shape).copy()
    if modifier:
        a, b, c = modifier(a, b, c, ang)
    pts = origin + a[..., None] * u + b[..., None] * v + c[..., None] * w
    m_attr = f_attr = None
    if attrs_fn is not None:
        m_attr, f_attr = attrs_fn(pts, a, b, c, ang)
    mesh.rings(
        pts,
        m,
        closed=caps and not arc,
        cyclic=not arc,
        reverse=np.dot(np.cross(u, v), w) < 0,
        m_attr=m_attr,
        f_attr=f_attr,
    )
    return pts


def oval(o, rx, ry, rz, m, w=Z, side=X, n=24, st=14, expo=1, front=None):
    angles = np.linspace(-pi * 0.5 + 0.005, pi * 0.5 - 0.005, st + 1)
    return loft(
        o,
        w,
        [
            (rz * math.copysign(abs(sin(t)) ** expo, sin(t)), rx * cos(t) ** expo, ry * cos(t) ** expo)
            for t in angles
        ],
        m,
        side=side,
        n=n,
        sub=1,
        pow=expo,
        front=front,
    )


def rod(a, b, r, m, bev=0.001, n=26, side=X, pow=1, rb=None):
    d = b - a
    h = np.linalg.norm(d)
    if rb is None:
        rb = r
    be = min(bev, r * 0.5, rb * 0.5, h * 0.25)
    profile = [
        (0, 0.06 * r, 0.06 * rb),
        (0, r - be, rb - be),
        (0.29 * be, r - 0.29 * be, rb - 0.29 * be),
        (be, r, rb),
        (h - be, r, rb),
        (h - 0.29 * be, r - 0.29 * be, rb - 0.29 * be),
        (h, r - be, rb - be),
        (h, 0.06 * r, 0.06 * rb),
    ]
    loft(a, d, profile, m, side=side, n=n, sub=1, pow=pow)


def pipe(points, r, m, n=10, ref=Z):
    a = np.array(points)
    d = np.gradient(a, axis=0)
    d /= np.linalg.norm(d, axis=1)[:, None]
    u = np.cross(d, ref)
    u /= np.linalg.norm(u, axis=1)[:, None]
    v = np.cross(d, u)
    theta = np.linspace(0, 2 * pi, n, endpoint=False)
    verts = a[:, None, :] + r * (
        np.cos(theta)[None, :, None] * u[:, None, :] + np.sin(theta)[None, :, None] * v[:, None, :]
    )
    mesh.rings(verts, m)


def band(o, w, r, h, m, **kw):
    rod(o - w * h / 2, o + w * h / 2, r, m, **kw)


def rect(o, ax, width, depth, height, m, side=X, be=0.005):
    # Rounded rectangular section with a second bevel across the ends.
    w = unit(ax)
    u, v, w = basis(w, side)
    r = min(be, width * 0.45, depth * 0.45, height * 0.28)
    coords = []
    for i in range(4):
        for a in np.linspace(i * pi / 2, (i + 1) * pi / 2, 5):
            coords.append(
                [
                    np.sign(cos(i * pi / 2 + 0.2)) * (width / 2 - r),
                    np.sign(sin(i * pi / 2 + 0.2)) * (depth / 2 - r),
                    cos(a),
                    sin(a),
                ]
            )
    cx, cy, s, t = np.array(coords).T
    pts = []
    for z, b in [
        (-height / 2, 0.01),
        (-height / 2 + 0.14 * r, 0.51),
        (-height / 2 + 0.45 * r, 0.84),
        (-height / 2 + r, 1),
        (height / 2 - r, 1),
        (height / 2 - 0.45 * r, 0.84),
        (height / 2 - 0.14 * r, 0.51),
        (height / 2, 0.01),
    ]:
        pts.append(o + z * w + (cx + r * s * b)[:, None] * u + (cy + r * t * b)[:, None] * v)
    mesh.rings(np.array(pts), m)


def pallet(lift):
    global \
        SKIN, \
        HAIR, \
        TEE, \
        CORE, \
        SEAM, \
        EDGE, \
        SHORT, \
        TIGHT, \
        SHOE, \
        SOLE, \
        SOCK, \
        LACE, \
        STEEL, \
        BAR, \
        DARK, \
        IRON, \
        BELL, \
        GRIP, \
        FELT, \
        FRAME, \
        ACTIVE, \
        HOT, \
        LOW, \
        INK, \
        MARK, \
        TREAD, \
        CHROME
    # Initialize full MoveKit écorché anatomical muscle-fiber shader palette.
    anatomy.init_materials()
    SKIN = anatomy.ANAT_HEAD
    HAIR = anatomy.ANAT_HEAD
    TEE = anatomy.ANAT_ECORCHE
    CORE = mat("Matte pewter", "5D636C", 0.50, 0.16, spec=0.38)
    SEAM = mat("Pewter seam", "4E545C", 0.48, 0.20, spec=0.38)
    EDGE = mat("Satin edge", "7B818A", 0.38, 0.34, spec=0.45)
    SHORT = anatomy.ANAT_ECORCHE
    TIGHT = anatomy.ANAT_ECORCHE
    SHOE = anatomy.ANAT_HEAD
    SOLE = anatomy.ANAT_HEAD
    SOCK = anatomy.ANAT_HEAD
    LACE = anatomy.ANAT_HEAD
    # Understated monochrome MoveKit matte gray / brushed pewter equipment palette (zero neon glow).
    STEEL = mat("Satin steel", "848A93", 0.32, 0.56, spec=0.48)
    CHROME = mat("Brushed chrome", "9A9FA8", 0.26, 0.68, spec=0.52)
    BAR = mat("Knurled bar", "646A73", 0.42, 0.48, spec=0.42)
    DARK = mat("Matte charcoal", "363B42", 0.52, 0.12, spec=0.30)
    IRON = mat("Cast iron gray", "5C626B", 0.46, 0.32, spec=0.38)
    BELL = mat("Matte plate", "6B717A", 0.44, 0.24, spec=0.38)
    GRIP = mat("Rubber grip", "40464E", 0.58, 0.06, spec=0.28)
    FELT = mat("Matte bench pad", "626871", 0.66, 0.02, sheen=0.05, spec=0.26)
    FRAME = mat("Architectural frame", "747A83", 0.42, 0.26, spec=0.40)
    ACTIVE = mat("Pewter trim", "535961", 0.46, 0.18, spec=0.36)
    HOT = mat("Graphite band", "40464E", 0.50, 0.08, spec=0.32)
    LOW = mat("Muted pewter", "666C75", 0.46, 0.20, spec=0.36)
    INK = mat("Charcoal stitch", "343940", 0.56, 0.0, spec=0.24)
    MARK = mat("Satin mark", "8B919A", 0.40, 0.26, spec=0.42)
    TREAD = mat("Matte tread", "444A52", 0.58, 0.02, spec=0.26)


# A solved pose attaches the load to the palms and the shoes to the floor.
def rig(lift, t, side=1, returning=False):
    if lift not in BASE_MUSCLES:
        pose = extensions()[lift].pose(sys.modules[__name__], lift, t, side, returning)
        pose.update(lift=lift, t=t, side=side)
        return pose
    squat = lift == "squat"
    bench = lift == "bench"
    row = lift == "row"
    if bench:
        tilt = -90
        hip = V(0, 0.305, 0.565)
        width = 0.273
        footY = 0.605
        toe = 17
        headtilt = 0
    elif row:
        tilt = 58
        hip = V(0, -0.205, 0.88)
        width = 0.189
        footY = 0
        toe = 8
        headtilt = -8
    elif squat:
        # Begin tall, sit between the heels, then let the hips lead the ascent.
        mid = sin(pi * t)
        tilt = 1 + 24 * t + (6 if returning else 4) * mid
        hip = V(0, -0.009 - 0.147 * t - (0.116 if returning else 0.104) * mid, 0.997 - 0.625 * t)
        width = 0.235
        footY = 0
        toe = 22
        headtilt = -17 * t
    else:
        tilt = -1
        hip = V(0, -0.008, 0.991)
        width = 0.157
        footY = 0
        toe = 10
        headtilt = 2
    f, w = rotate_pair(Y, Z, -tilt)
    hf, hw = rotate_pair(f, w, -headtilt)
    # Scapular motion follows the implement.
    shrug = 0.024 * t if lift == "press" else 0
    protract = 0.036 * (1 - t) - 0.012 if row else 0.012
    arms = []
    legs = []
    for s in (-1, 1):
        direction = Y * cos(rad(toe)) + s * X * sin(rad(toe))
        a = V(s * width, footY, 0.104)
        h = hip + s * X * 0.10
        k = (
            ik(h, a, 0.451, 0.453, Y + (0.42 if squat else 0.1) * s * X)
            if not bench
            else ik(h, a, 0.451, 0.453, Z + 0.5 * Y + 0.06 * s * X)
        )
        legs.append((s, h, k, a, direction))
        S = hip + s * 0.195 * X + (0.528 + shrug) * w + protract * f
        U = 0.325
        R = 0.321
        if bench:
            G = V(s * 0.425, -0.211 + 0.16 * t, 1.179 - 0.458 * t)
            E = ik(S, G, U, R, 0.234 * s * X + 0.152 * Y - 0.25 * Z)
            axis = X
        elif squat:
            middle = hip + 0.515 * w + 0.244 * f
            G = middle + 0.097 * s * X + 0.059 * Z
            E = ik(S, G, U, R, -0.115 * t * s * X - 0.50 * w + 0.10 * f)
            axis = Z
        elif row:
            # Arms hang under the shoulder, then draw back toward the hip.
            G = S + (0.105 + 0.007 * sin(pi * t)) * s * X + 0.025 * Y - 0.635 * Z + t * (0.45 * Z - 0.18 * Y)
            E = ik(S, G, U, R, (0.17 + 0.29 * t**3) * s * X - 0.1 * Z - Y)
            axis = unit(Y - 0.055 * s * X)
        elif lift == "press":
            # Lower the elbows below the shoulders. Start slightly forward
            # of the frontal plane and stack the hands as the arms extend.
            angle = rad(-47 + t * 132)
            forward = 0.58 - 0.28 * t + (0.06 * sin(pi * t) if returning else 0)
            directionArm = unit(s * X + forward * Y)
            E = S + U * (cos(angle) * directionArm + sin(angle) * Z)
            G = E + R * unit(-(0.032 + 0.06 * t) * s * X + 0.055 * (1 - t) * Y + Z)
            axis = unit(X - (0.48 - 0.32 * t) * s * Y)
        else:
            E = S + U * unit(0.19 * s * X + 0.088 * Y - Z)
            angle = rad(18 + 119 * t)
            G = E + R * unit(0.063 * s * X + Y * sin(angle) - Z * cos(angle))
            axis = unit(X - (0.48 - 0.38 * t) * s * Y)
        arms.append((s, S, E, G, axis))
    result = dict(hip=hip, w=w, f=f, hf=hf, hw=hw, arms=arms, legs=legs, t=t, lift=lift)
    if squat:
        result["single"] = middle
    return result


def head(r):
    anatomy.build_head(sys.modules[__name__], r)


def torso(r):
    anatomy.build_torso(sys.modules[__name__], r)


def shoe(a, f, s, normal):
    anatomy.bare_foot(sys.modules[__name__], a, f, s, normal)


def leg(r, leg_info):
    anatomy.build_leg(sys.modules[__name__], r, leg_info)


def hand(center, forward, facing, s):
    """Open hand with a flattened palm, four fingers and a splayed thumb."""
    palm = unit(facing)
    along = across(palm, forward)
    inward = s * unit(np.cross(along, palm))
    oval(center, 0.046, 0.0255, 0.062, SKIN, w=along, side=inward, expo=0.78)
    for i, length in enumerate((0.058, 0.072, 0.08, 0.072)):
        start = center + (0.021 * i - 0.0315) * inward + 0.038 * along + 0.010 * palm
        axis = unit(along + (i - 1.5) * 0.045 * inward + 0.08 * palm)
        oval(
            start + axis * (0.5 * length),
            0.0105,
            0.011,
            0.5 * length + 0.004,
            SKIN,
            w=axis,
            side=inward,
            expo=0.76,
            n=14,
            st=9,
        )
    thumb = unit(along * 0.66 + inward)
    oval(
        center + 0.047 * inward + 0.005 * along + 0.010 * palm,
        0.015,
        0.015,
        0.041,
        SKIN,
        w=thumb,
        side=palm,
        n=18,
        st=11,
    )


def fingers(o, axis, along, s):
    x = unit(axis)
    z = across(x, -along)
    y = unit(np.cross(z, x))
    # Closed grip around a metal shaft.
    palm = o + 0.015 * z
    oval(palm, 0.052, 0.038, 0.046, SKIN, w=z, side=x, n=24, expo=0.8)
    for i in range(4):
        q = o + (-0.0315 + 0.021 * i) * x
        oval(q - 0.012 * z + 0.019 * y, 0.0112, 0.023, 0.028, SKIN, w=z, side=x, expo=0.84, n=14, st=9)
        oval(q - 0.027 * z + 0.002 * y, 0.0102, 0.023, 0.014, SKIN, w=z, side=x, expo=0.94, n=14, st=9)
    oval(
        o - 0.034 * s * x - 0.022 * y, 0.019, 0.02, 0.043, SKIN, w=unit(z - 0.84 * s * x), side=x, n=18, st=12
    )


def arm(r, arm_info):
    anatomy.build_arm(sys.modules[__name__], r, arm_info)


def bench():
    # Flat pad and two splayed feet. Bench is 45 cm high.
    for y in (-0.51, 0.402):
        rect(Y * y + 0.037 * Z, X, 0.086, 0.056, 0.525, IRON, side=Y, be=0.012)
        for side in (-1, 1):
            rect(Y * y + 0.035 * Z + side * 0.238 * X, X, 0.099, 0.069, 0.074, GRIP, side=Y, be=0.012)
        rect(Y * y + 0.206 * Z, Z, 0.064, 0.082, 0.34, FRAME, be=0.008)
        rect(Y * y + 0.331 * Z, Z, 0.066, 0.085, 0.022, ACTIVE, be=0.005)
        for s in (-1, 1):
            band(s * 0.034 * X + Y * y + 0.087 * Z, X, 0.017, 0.009, CHROME, n=6)
    rect(-0.063 * Y + 0.325 * Z, Y, 0.094, 0.080, 1.215, IRON, side=X, be=0.012)
    rect(-0.068 * Y + 0.383 * Z, Z, 0.304, 1.297, 0.035, CORE, be=0.012)
    rect(-0.068 * Y + 0.413 * Z, Z, 0.319, 1.31, 0.077, FELT, be=0.029)
    rect(-0.068 * Y + 0.409 * Z, Z, 0.320, 1.312, 0.005, EDGE, be=0.0022)


def barbell(pos):
    band(pos, X, 0.014, 0.0 + 1.46, CHROME, n=34, side=Y)
    for s in (-1, 1):

        def collar(a, b, rad, m, bev=0.002):
            rod(pos + s * a * X, pos + s * b * X, rad, m, n=64 if rad > 0.03 else 28, side=Y, bev=bev)

        collar(0.165, 0.627, 0.0145, BAR)
        collar(0.378, 0.384, 0.015, CHROME)
        collar(0.64, 0.678, 0.042, STEEL, 0.005)
        collar(0.678, 1.057, 0.026, STEEL)
        collar(1.051, 1.060, 0.025, CHROME)
        collar(1.059, 1.061, 0.019, ACTIVE)
        base = 0.682
        collar(base, base + 0.068, 0.207, BELL, 0.012)
        collar(base + 0.004, base + 0.009, 0.2078, ACTIVE)
        collar(base + 0.059, base + 0.064, 0.2078, ACTIVE)
        for row in (-1, 1):
            a = base + 0.034 + row * 0.034

            def plate(depth, top, r, c, be=0.001):
                collar(a + row * depth, a + row * top, r, c, be)

            plate(-0.001, 0.004, 0.176, IRON)
            plate(0.004, 0.005, 0.163, BELL)
            plate(0.003, 0.007, 0.078, IRON)
            plate(0.007, 0.01, 0.056, DARK)
            plate(0.010, 0.013, 0.043, CHROME)
            plate(0.013, 0.015, 0.031, BAR)
            for i in range(4):
                th = pi * i / 2 + 0.15
                for j in range(3):
                    ang = th + j * 0.092
                    center = pos + s * (a + 0.006 * row) * X + 0.124 * (cos(ang) * Z + sin(ang) * Y)
                    rect(
                        center,
                        X,
                        0.009,
                        0.022,
                        0.0013,
                        EDGE if j != 1 else ACTIVE,
                        side=Y * cos(ang) - Z * sin(ang),
                        be=0.0005,
                    )
        collar(0.766, 0.815, 0.047, STEEL, 0.006)
        collar(0.772, 0.805, 0.0485, GRIP, 0.005)
        collar(0.801, 0.809, 0.0479, ACTIVE)


def dumbbell(center, axis, radius=0.087, side=None):
    # Rounded steel discs, recessed end caps and split-color bumpers.
    axis = unit(axis)

    def disk(a, b, r, m, be=0.003, n=40):
        rod(
            center + a * axis,
            center + b * axis,
            r,
            m,
            n=n,
            bev=be,
            side=side if side is not None else (Z if abs(axis[2]) < 0.9 else X),
        )

    disk(-0.1, 0.1, 0.015, CHROME, n=18)
    for s in (-1, 1):

        def part(a, b, r, m, be=0.003):
            disk(s * a, s * b, r, m, be)

        part(0.067, 0.084, 0.027, STEEL)
        part(0.08, 0.143, radius, BELL, 0.009)
        part(0.092, 0.105, radius + 0.0008, ACTIVE, 0.001)
        part(0.127, 0.139, radius + 0.0006, IRON, 0.003)
        part(0.142, 0.146, radius * 0.81, IRON, 0.001)
        part(0.146, 0.148, radius * 0.71, DARK, 0.001)
        part(0.147, 0.15, radius * 0.39, STEEL, 0.001)
        part(0.149, 0.152, radius * 0.285, ACTIVE, 0.001)


def pull_up_bar(height=2.35):
    # Freestanding steel uprights and a fixed overhead bar with grip bands.
    for s in (-1, 1):
        x = 0.708 * s
        rect(V(x, 0.08, 0.041), Y, 0.078, 0.070, 1.06, IRON, be=0.008)
        for y in (-0.422, 0.582):
            rect(V(x, y, 0.041), Y, 0.095, 0.082, 0.082, GRIP, be=0.006)
        rect(V(x, 0.155, height / 2 + 0.024), Z, 0.063, 0.071, height, FRAME)
        rect(V(x, 0.155, 0.168), Z, 0.064, 0.072, 0.018, ACTIVE)
        rect(V(x, 0.07, height), Y, 0.068, 0.072, 0.249, IRON)
        band(V(x, 0, height), X, 0.025, 0.074, STEEL, side=Y)
        band(V(s * 0.354, 0, height), X, 0.019, 0.288, GRIP, side=Y)
        for d in (0.207, 0.501):
            band(V(s * d, 0, height), X, 0.020, 0.012, ACTIVE, side=Y)
    band(height * Z, X, 0.016, 1.42, CHROME, side=Y)


def actor(lift, t, side=1, returning=False):
    mesh.begin()
    r = rig(lift, t, side, returning)
    r["active_muscles"] = muscle_activation(lift, t)
    if len(PHASE_FRAMES.get(lift, ())) == 4:
        for muscle in r["active_muscles"].values():
            if muscle["sides"] != "both":
                # Fade unilateral highlights out at neutral before changing limbs.
                muscle["intensity"] *= min(1.0, 6 * t)
                if side < 0:
                    muscle["sides"] = "left" if muscle["sides"] == "right" else "right"
    if lift == "bench":
        bench()
    for legInfo in r["legs"]:
        leg(r, legInfo)
    torso(r)
    head(r)
    for armInfo in r["arms"]:
        arm(r, armInfo)
    if lift not in BASE_MUSCLES:
        extensions()[lift].equipment(sys.modules[__name__], r)
    elif lift == "bench":
        barbell(r["arms"][0][3] * V(0, 1, 1))
    elif lift == "squat":
        dumbbell(r["single"], Z, 0.091)
    else:
        for info in r["arms"]:
            dumbbell(info[3], info[4], 0.092 if lift == "row" else 0.081)
    mesh.finish()
    return r


def light(name, pos, focus, col, energy, size, height=None):
    data = bpy.data.lights.new(name, type="AREA")
    data.shape = "RECTANGLE" if height else "DISK"
    data.energy = energy
    data.size = size
    data.color = rgb(col)
    if height:
        data.size_y = height
    ob = bpy.data.objects.new(name, data)
    bpy.context.collection.objects.link(ob)
    ob.location = vec(pos)
    ob.rotation_euler = vec(focus - pos).to_track_quat("-Z", "Y").to_euler()
    return ob


def _eevee_unshadowed_floor_lum(sc, target):
    """Analytically estimate unshadowed Lambertian floor luminance at target XY for EEVEE shadow catching."""
    bpy.context.view_layer.update()
    p = np.array([float(target[0]), float(target[1]), -0.003], float)
    n = np.array([0.0, 0.0, 1.0], float)
    total = 0.0
    for node in sc.world.node_tree.nodes:
        if node.type == "BACKGROUND" and node.inputs["Strength"].default_value < 1.0:
            col = node.inputs["Color"].default_value
            lum = 0.2126 * col[0] + 0.7152 * col[1] + 0.0722 * col[2]
            total += lum * node.inputs["Strength"].default_value
    for ob in bpy.data.objects:
        if ob.type == "LIGHT":
            pos = np.array(ob.location, float)
            to_l = pos - p
            d2 = float(np.dot(to_l, to_l))
            if d2 <= 1e-9:
                continue
            l_dir = to_l / math.sqrt(d2)
            cos_surf = max(0.0, float(np.dot(n, l_dir)))
            mat3 = np.array(ob.matrix_world.to_3x3(), float)
            emit_dir = -mat3[:, 2]
            cos_light = max(0.0, float(np.dot(emit_dir, -l_dir)))
            col = ob.data.color
            lum = 0.2126 * col[0] + 0.7152 * col[1] + 0.0722 * col[2]
            total += lum * ob.data.energy * cos_surf * cos_light / (pi * pi * d2)
    # Empirical calibration ratio matching EEVEE Next area-light integration at target XY.
    return total * 0.93


def _configure_eevee_studio(sc, target, samples):
    """Configure headless BLENDER_EEVEE_NEXT with seamless #F2F2F0 shadow catcher and Cycles-matched fill."""
    sc.render.engine = "BLENDER_EEVEE_NEXT"
    sc.eevee.taa_render_samples = max(1, int(samples))
    sc.eevee.use_shadows = True
    sc.eevee.shadow_ray_count = 3
    sc.eevee.shadow_step_count = 8
    sc.eevee.shadow_resolution_scale = 1.0
    sc.eevee.use_raytracing = True
    sc.eevee.use_gtao = True
    sc.eevee.gtao_distance = 0.25
    sc.eevee.gtao_quality = 0.5

    for ob in bpy.data.objects:
        if ob.type == "LIGHT":
            if ob.data.use_shadow:
                if hasattr(ob.data, "use_shadow_jitter"):
                    ob.data.use_shadow_jitter = True
                if hasattr(ob.data, "shadow_jitter_overblur"):
                    ob.data.shadow_jitter_overblur = 18.0
            if ob.name == "Fill":
                ob.data.energy = 115
            elif ob.name == "BackFill":
                ob.data.energy = 85
            elif ob.name == "Rim":
                ob.data.energy = 155

    for node in sc.world.node_tree.nodes:
        if node.type == "BACKGROUND" and node.inputs["Strength"].default_value < 1.0:
            node.inputs["Strength"].default_value = 0.42

    e_actual = max(0.5, _eevee_unshadowed_floor_lum(sc, target))
    floor_mat = bpy.data.materials.get("StudioFloor")
    nt = floor_mat.node_tree
    nodes, links = nt.nodes, nt.links
    nodes.clear()
    out = nodes.new("ShaderNodeOutputMaterial")

    diff = nodes.new("ShaderNodeBsdfDiffuse")
    diff.inputs["Color"].default_value = (1.0, 1.0, 1.0, 1.0)
    s2rgb = nodes.new("ShaderNodeShaderToRGB")
    links.new(diff.outputs["BSDF"], s2rgb.inputs["Shader"])
    rgb2bw = nodes.new("ShaderNodeRGBToBW")
    links.new(s2rgb.outputs["Color"], rgb2bw.inputs["Color"])

    # Radial distance on the floor centered on scene target XY for cos^3(theta) flat-field compensation
    # and clean far-edge fade (r=2.2..3.6m) so wide/offset footprints never clip shadows.
    geom = nodes.new("ShaderNodeNewGeometry")
    dist = nodes.new("ShaderNodeVectorMath")
    dist.operation = "DISTANCE"
    dist.inputs[1].default_value = (float(target[0]), float(target[1]), -0.003)
    links.new(geom.outputs["Position"], dist.inputs[0])

    # Compensate overhead area-light 1/(1 + (r/H)^2)^1.5 falloff so unshadowed floor stays flat across XY.
    h_eff = max(2.8, float(target[2]) + 3.25)
    r_norm = nodes.new("ShaderNodeMath")
    r_norm.operation = "DIVIDE"
    links.new(dist.outputs["Value"], r_norm.inputs[0])
    r_norm.inputs[1].default_value = h_eff
    r_sq = nodes.new("ShaderNodeMath")
    r_sq.operation = "MULTIPLY"
    links.new(r_norm.outputs["Value"], r_sq.inputs[0])
    links.new(r_norm.outputs["Value"], r_sq.inputs[1])
    one_plus = nodes.new("ShaderNodeMath")
    one_plus.operation = "ADD"
    links.new(r_sq.outputs["Value"], one_plus.inputs[0])
    one_plus.inputs[1].default_value = 1.0
    falloff_inv = nodes.new("ShaderNodeMath")
    falloff_inv.operation = "POWER"
    links.new(one_plus.outputs["Value"], falloff_inv.inputs[0])
    falloff_inv.inputs[1].default_value = 1.35
    flat_lum = nodes.new("ShaderNodeMath")
    flat_lum.operation = "MULTIPLY"
    links.new(rgb2bw.outputs["Val"], flat_lum.inputs[0])
    links.new(falloff_inv.outputs["Value"], flat_lum.inputs[1])

    mr_dir = nodes.new("ShaderNodeMapRange")
    mr_dir.clamp = True
    mr_dir.interpolation_type = "SMOOTHSTEP"
    mr_dir.inputs["From Min"].default_value = 0.22 * e_actual
    mr_dir.inputs["From Max"].default_value = 0.94 * e_actual
    mr_dir.inputs["To Min"].default_value = 0.48
    mr_dir.inputs["To Max"].default_value = 1.00
    links.new(flat_lum.outputs["Value"], mr_dir.inputs["Value"])

    ao = nodes.new("ShaderNodeAmbientOcclusion")
    ao.samples = 8
    ao.inputs["Distance"].default_value = 0.42
    mr_ao = nodes.new("ShaderNodeMapRange")
    mr_ao.clamp = True
    mr_ao.interpolation_type = "SMOOTHSTEP"
    mr_ao.inputs["From Min"].default_value = 0.20
    mr_ao.inputs["From Max"].default_value = 0.98
    mr_ao.inputs["To Min"].default_value = 0.45
    mr_ao.inputs["To Max"].default_value = 1.00
    links.new(ao.outputs["AO"], mr_ao.inputs["Value"])

    comb = nodes.new("ShaderNodeMath")
    comb.operation = "MULTIPLY"
    links.new(mr_dir.outputs["Result"], comb.inputs[0])
    links.new(mr_ao.outputs["Result"], comb.inputs[1])

    far_fade = nodes.new("ShaderNodeMapRange")
    far_fade.clamp = True
    far_fade.interpolation_type = "SMOOTHSTEP"
    far_fade.inputs["From Min"].default_value = 2.20
    far_fade.inputs["From Max"].default_value = 3.60
    far_fade.inputs["To Min"].default_value = 0.0
    far_fade.inputs["To Max"].default_value = 1.0
    links.new(dist.outputs["Value"], far_fade.inputs["Value"])

    shad_fac = nodes.new("ShaderNodeMix")
    shad_fac.data_type = "FLOAT"
    shad_fac.clamp_factor = True
    links.new(far_fade.outputs["Result"], shad_fac.inputs[0])
    links.new(comb.outputs["Value"], shad_fac.inputs[2])
    shad_fac.inputs[3].default_value = 1.0

    shad_pow = nodes.new("ShaderNodeMath")
    shad_pow.operation = "POWER"
    links.new(shad_fac.outputs[0], shad_pow.inputs[0])
    shad_pow.inputs[1].default_value = 1.75

    em_strength = nodes.new("ShaderNodeMath")
    em_strength.operation = "MULTIPLY"
    links.new(shad_pow.outputs["Value"], em_strength.inputs[0])
    em_strength.inputs[1].default_value = 3.60

    em = nodes.new("ShaderNodeEmission")
    em.inputs["Color"].default_value = (1.0, 1.0, 0.962, 1.0)
    links.new(em_strength.outputs["Value"], em.inputs["Strength"])

    bounce_diff = nodes.new("ShaderNodeBsdfDiffuse")
    bounce_diff.inputs["Color"].default_value = (0.85, 0.85, 0.83, 1.0)

    lp = nodes.new("ShaderNodeLightPath")
    mix_s = nodes.new("ShaderNodeMixShader")
    links.new(lp.outputs["Is Camera Ray"], mix_s.inputs["Fac"])
    links.new(bounce_diff.outputs["BSDF"], mix_s.inputs[1])
    links.new(em.outputs["Emission"], mix_s.inputs[2])
    links.new(mix_s.outputs["Shader"], out.inputs["Surface"])


def scene_setup(lift, view, width, height, samples, engine="METAL"):
    global mesh
    bpy.ops.wm.read_factory_settings(use_empty=True)
    sc = bpy.context.scene
    use_eevee = engine.upper() in ("EEVEE", "EEVEE_NEXT", "BLENDER_EEVEE_NEXT")
    sc.render.engine = "CYCLES"
    sc.cycles.samples = samples
    sc.cycles.use_denoising = True
    sc.cycles.max_bounces = 4
    sc.cycles.diffuse_bounces = 2
    sc.cycles.glossy_bounces = 2
    sc.cycles.use_adaptive_sampling = True
    sc.cycles.adaptive_threshold = 0.025
    sc.cycles.seed = 5
    sc.render.use_persistent_data = True
    if not use_eevee and engine in ("METAL", "CUDA", "OPTIX", "HIP"):
        prefs = bpy.context.preferences.addons["cycles"].preferences
        prefs.compute_device_type = engine
        prefs.get_devices()
        for dev in prefs.devices:
            dev.use = dev.type == engine
        sc.cycles.device = "GPU"
    else:
        sc.cycles.device = "CPU"
    sc.render.image_settings.file_format = "PNG"
    sc.render.image_settings.color_mode = "RGB"
    sc.render.image_settings.compression = 20
    sc.render.resolution_x = width
    sc.render.resolution_y = height
    sc.render.resolution_percentage = 100
    sc.view_settings.view_transform = "AgX"
    sc.view_settings.look = "AgX - Medium High Contrast"
    sc.view_settings.exposure = 0.0

    # Seamless MoveKit warm-alabaster studio backdrop (~#F2F2F0) for camera rays + soft wrap-around studio dome.
    sc.world = bpy.data.worlds.new("Studio")
    sc.world.use_nodes = True
    wnodes = sc.world.node_tree.nodes
    wlinks = sc.world.node_tree.links
    wnodes.clear()
    w_out = wnodes.new("ShaderNodeOutputWorld")
    lp = wnodes.new("ShaderNodeLightPath")
    bg_env = wnodes.new("ShaderNodeBackground")
    bg_env.inputs["Color"].default_value = (*rgb("EDF0F4"), 1.0)
    bg_env.inputs["Strength"].default_value = 0.16
    bg_cam = wnodes.new("ShaderNodeBackground")
    # Calibrated linear alabaster radiance under AgX Medium High Contrast (~#F2F2F0 sRGB).
    bg_cam.inputs["Color"].default_value = (1.0, 1.0, 0.962, 1.0)
    bg_cam.inputs["Strength"].default_value = 3.60
    w_mix = wnodes.new("ShaderNodeMixShader")
    wlinks.new(lp.outputs["Is Camera Ray"], w_mix.inputs["Fac"])
    wlinks.new(bg_env.outputs["Background"], w_mix.inputs[1])
    wlinks.new(bg_cam.outputs["Background"], w_mix.inputs[2])
    wlinks.new(w_mix.outputs["Shader"], w_out.inputs["Surface"])

    pallet(lift)
    # Lens, elevation, orbit, the subject's center and the horizontal span.
    shots = {
        "bench": [(43, 19, V(0, 0.02, 0.634), 2.455), (0, 64, V(0, 0.105, 0.63), 2.545)],
        "squat": [(72, 8, V(0, 0.064, 0.89), 2.5), (-20, 10, V(0, 0.04, 0.89), 2.50)],
        "row": [(67, 12, V(0, 0.093, 0.712), 2.075), (-129, 19, V(0, 0.077, 0.697), 2.19)],
        "press": [(20, 9, V(0, 0.015, 1.11), 3.03), (-57, 10, V(0, 0.015, 1.11), 3.03)],
        "curl": [(31, 11, V(0, 0.05, 0.900), 2.49), (-74, 9, V(0, 0.07, 0.902), 2.49)],
    }
    if lift not in BASE_MUSCLES:
        shots[lift] = extensions()[lift].MOVES[lift]["shots"]
    yaw, el, target, span = shots[lift][view]
    elev = rad(el)
    a = rad(yaw)
    towards = cos(a) * Y + sin(a) * X
    right = unit(np.cross(Z, towards))
    direction = towards * cos(elev) + Z * sin(elev)
    eye = target + direction * 5.8
    data = bpy.data.cameras.new("Demonstration")
    data.type = "ORTHO"
    data.ortho_scale = span
    cam = bpy.data.objects.new("Preview", data)
    bpy.context.collection.objects.link(cam)
    sc.camera = cam
    cam.location = vec(eye)
    cam.rotation_euler = vec(-direction).to_track_quat("-Z", "Y").to_euler()

    # Directional MoveKit studio lighting: crisp overhead + front-left key for grounded contact shadows,
    # with gentle shadowless wrap fill and clean rim sculpting so feet, bench, and rack sit firmly grounded!
    light("Key", target + towards * 2.35 - right * 2.00 + Z * 3.15, target, "FFFDFB", 330, 1.25, 1.50)
    light("Top", target + Z * 3.40 - towards * 0.10, target, "FFFFFF", 250, 1.05)
    fill_ob = light("Fill", target + towards * 1.65 + right * 2.85 + Z * 1.75, target, "EFF3F9", 74, 2.4, 2.6)
    fill_ob.data.use_shadow = False
    rim_ob = light("Rim", target - towards * 2.15 + right * 1.45 + Z * 1.95, target, "F7FAFF", 130, 1.1, 2.2)
    rim_ob.data.use_shadow = False
    back_ob = light("BackFill", target - towards * 2.0 - right * 1.75 + Z * 1.25, target, "F2F5F8", 52, 1.5, 2.2)
    back_ob.data.use_shadow = False

    # Seamless shadow-catcher studio floor at z=-0.003 for crisp, grounded soft contact shadows.
    floor_mat = mat("StudioFloor", "EAEAE7", 0.92, 0.0, spec=0.03)
    bpy.ops.mesh.primitive_plane_add(size=140, location=(0, 0, -0.003))
    floor_obj = bpy.context.object
    floor_obj.data.materials.append(floor_mat)
    floor_obj.is_shadow_catcher = True
    if use_eevee:
        _configure_eevee_studio(sc, target, samples)

    mesh = Sculpture()
    return sc


def render(lift, view, width, height, samples, engine, values, out):
    start = time.time()
    sc = scene_setup(lift, view, width, height, samples, engine)
    for i, pose in enumerate(values):
        name = f"{i:03}"
        output = out / f"{lift}-{view}-{name}.png"
        if output.exists():
            continue
        ts = time.time()
        actor(lift, *pose)
        # A partial render should never be mistaken for a complete pose on resume.
        temporary = output.with_suffix(".pending.png")
        sc.render.filepath = str(temporary.resolve())
        bpy.ops.render.render(write_still=True)
        temporary.replace(output)
        print(f"Frame {output} at {pose.t:.3f} | {time.time() - ts:.2f}s | {time.time() - start:.2f}s", flush=True)


if __name__ == "__main__":
    args = argparse.ArgumentParser()
    args.add_argument("--lifts", default="squat", help="Comma-separated pose keys or all")
    args.add_argument("--view", default="0")
    args.add_argument("--width", type=int, default=720)
    args.add_argument("--height", type=int)
    args.add_argument("--samples", type=int, default=8)
    args.add_argument("--engine", default="METAL")
    args.add_argument("--poses", default="0,.5,1")
    args.add_argument("--side", type=int, choices=(-1, 1), default=1, help="Working side for draft poses")
    args.add_argument("--returning", action="store_true", help="Review the return phase in a draft")
    args.add_argument("--out", default="draft")
    args.add_argument("--production", action="store_true", help="Render all source frames for each scene")
    args.add_argument("--half", type=int, default=0, help="54 also selects the production schedule")
    a = args.parse_args()
    path = Path(a.out)
    path.mkdir(exist_ok=True, parents=True)
    selected = list(BASE_MUSCLES) + list(extensions()) if a.lifts == "all" else a.lifts.split(",")
    for lift in selected:
        if a.production or a.half == 54:
            frames = poses(lift)
        elif a.half:
            frames = [Pose(0.5 - 0.5 * cos(pi * i / a.half), a.side, a.returning) for i in range(a.half + 1)]
        else:
            frames = [Pose(float(t), a.side, a.returning) for t in a.poses.split(",")]
        for vi in a.view.split(","):
            render(
                lift, int(vi), a.width, a.height or round(a.width * 5 / 6), a.samples, a.engine, frames, path
            )
