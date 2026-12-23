"""Hearth Fit · Blue Steel. Parametric training model in metres. Blender 4.5 LTS."""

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


def V(x, y, z):
    return np.array([x, y, z], float)


X, Y, Z = V(1, 0, 0), V(0, 1, 0), V(0, 0, 1)
O = X * 0

if __name__ == "__main__":
    sys.modules["studio"] = sys.modules[__name__]

BASE_MUSCLES = dict(bench="Chest", row="Back", squat="Quads", curl="Biceps", press="Shoulders")
TINTS = {"push": "23A8F9", "pull": "965AFA", "legs": "FF882D"}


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


# Mesh builder. Every frame uses the same topology. Only vertex positions change.
class Sculpture:
    def __init__(self):
        self.verts = []
        self.faces = []
        self.idx = []
        self.colors = []
        self.count = 0
        self.obj = None
        self.init = True

    def begin(self):
        self.verts = []
        self.count = 0
        self.init = self.obj is None

    def points(self, p):
        start = self.count
        arr = np.reshape(p, (-1, 3))
        self.verts.append(arr)
        self.count += len(arr)
        return start

    def face(self, f, m):
        if not self.init:
            return
        if m not in self.colors:
            self.colors.append(m)
        self.idx.append(self.colors.index(m))
        self.faces.append(f)

    def rings(self, pts, m, closed=True, cyclic=True, reverse=False):
        rows, n = pts.shape[:2]
        base = self.points(pts)
        if not self.init:
            return
        for i in range(rows - 1):
            k = base + i * n
            for j in range(n if cyclic else n - 1):
                l = (j + 1) % n
                f = (k + j, k + l, k + n + l, k + n + j)
                self.face(f[::-1] if reverse else f, m if not callable(m) else m(i, j))
        if closed:
            a = tuple(range(base, base + n))
            b = tuple(range(base + (rows - 1) * n, base + rows * n))
            self.face(a if reverse else a[::-1], m if not callable(m) else m(0, 0))
            self.face(b[::-1] if reverse else b, m if not callable(m) else m(rows - 2, 0))

    def finish(self):
        positions = np.concatenate(self.verts).astype("f")
        if self.init:
            mesh = bpy.data.meshes.new("Form")
            mesh.from_pydata(positions.tolist(), [], self.faces)
            mesh.update()
            for m in self.colors:
                mesh.materials.append(m)
            mesh.polygons.foreach_set("material_index", np.array(self.idx, dtype="i"))
            mesh.polygons.foreach_set("use_smooth", np.ones(len(self.idx), dtype=bool))
            self.obj = bpy.data.objects.new("Motion study", mesh)
            bpy.context.collection.objects.link(self.obj)
            print("Rig |", len(positions), "vertices,", len(self.faces), "surfaces", flush=True)
        else:
            mesh = self.obj.data
            assert len(positions) == len(mesh.vertices), (len(positions), len(mesh.vertices))
            mesh.vertices.foreach_set("co", positions.ravel())
            mesh.update()
        self.obj.update_tag()


mesh = Sculpture()


# A profile is a sequence of [height, lateral radius, depth, forward shift, lateral shift].
def loft(
    origin, axis, profile, m, side=X, n=36, sub=3, pow=1, front=None, modifier=None, arc=None, caps=True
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
    mesh.rings(pts, m, closed=caps and not arc, cyclic=not arc, reverse=np.dot(np.cross(u, v), w) < 0)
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
    if lift in BASE_MUSCLES:
        group = {"bench": "push", "press": "push", "row": "pull", "curl": "pull", "squat": "legs"}[lift]
    else:
        module = extensions()[lift]
        group = module.MOVES[lift].get("group", module.__name__)
    tone = TINTS[group]
    SKIN = mat("Porcelain", "AFBDC9", 0.46, 0.09, coat=0.035)
    HAIR = mat("Slate", "263044", 0.56, 0.05)
    TEE = mat("Performance fabric", "14314C", 0.56, 0.03, sheen=0.06, spec=0.30)
    CORE = mat("Side panels", "102036", 0.55, 0.02, sheen=0.09)
    SEAM = mat("Cut seams", "375578", 0.43, 0.08)
    EDGE = mat("Reflective binding", "7896AC", 0.34, 0.25)
    SHORT = mat("Training shorts", "1C2738", 0.67, 0.02, sheen=0.06, spec=0.29)
    TIGHT = mat("Inseam", "080F20", 0.55, 0.05)
    SHOE = mat("Woven uppers", "9EB0C1", 0.46, 0.03)
    SOLE = mat("Rubber sole", "E4F0F9", 0.48, 0.06)
    SOCK = mat("Ribbed cotton", "607283", 0.58, 0.05)
    LACE = mat("Laces", "DAE9F4", 0.66, 0)
    STEEL = mat("Satin steel", "8FA1B5", 0.26, 0.86)
    CHROME = mat("Chromed collars", "CFDEEB", 0.21, 0.92)
    BAR = mat("Knurled bar", "5A697E", 0.35, 0.76)
    DARK = mat("Inlay", "061327", 0.38, 0.22)
    IRON = mat("Iron", "303F56", 0.31, 0.58)
    BELL = mat("Plate", "1E2A3D", 0.4, 0.31)
    GRIP = mat("Grip", "162139", 0.43, 0.22)
    FELT = mat("Bench pad", "1E3049", 0.58, 0.1, sheen=0.08)
    FRAME = mat("Aluminium", "43566F", 0.34, 0.56)
    ACTIVE = mat("Accent", tone, 0.4, 0.16, glow=0.20, coat=0.05)
    HOT = mat("Glowing detail", tone, 0.37, 0.1, glow=0.8)
    LOW = mat("Tint", tuple(i * 0.45 for i in rgb(tone)), 0.4, 0.18, glow=0.1)
    INK = mat("Stitch", "040C18", 0.54, 0)
    MARK = mat("Transfer", "D6F0FF", 0.43, 0.17, glow=0.15)
    TREAD = mat("Tread", "172437", 0.51, 0)


# A solved pose attaches the load to the palms and the shoes to the floor.
def rig(lift, t):
    if lift not in BASE_MUSCLES:
        pose = extensions()[lift].pose(sys.modules[__name__], lift, t)
        pose.update(lift=lift, t=t)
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
        tilt = 3 + 29 * t
        hip = V(0, -0.018 - 0.236 * np.sqrt(t * (1.71 - 0.71 * t)), 0.984 - 0.478 * t)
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
            middle = hip + 0.481 * w + 0.23 * f
            G = middle + 0.057 * s * X + 0.046 * Z
            E = ik(S, G, U, R, 0.002 * s * X - 0.50 * w + 0.065 * f)
            axis = Z
        elif row:
            # Arms hang under the shoulder, then draw back toward the hip.
            G = S + (0.105 + 0.007 * sin(pi * t)) * s * X + 0.025 * Y - 0.635 * Z + t * (0.45 * Z - 0.18 * Y)
            E = ik(S, G, U, R, (0.17 + 0.29 * t**3) * s * X - 0.1 * Z - Y)
            axis = unit(Y - 0.055 * s * X)
        elif lift == "press":
            angle = rad(-9 + t * 91)
            directionArm = unit(0.909 * s * X + 0.385 * Y)
            E = S + U * (cos(angle) * directionArm + sin(angle) * Z)
            G = E + R * unit(-(0.054 + 0.15 * t) * s * X - 0.02 * Y + Z)
            axis = unit(X - 0.32 * s * Y)
        else:
            E = S + U * unit(0.19 * s * X + 0.088 * Y - Z)
            angle = rad(18 + 119 * t)
            G = E + R * unit(0.063 * s * X + Y * sin(angle) - Z * cos(angle))
            axis = unit(X - (0.48 - 0.38 * t) * s * Y)
        arms.append((s, S, E, G, axis))
    return dict(hip=hip, w=w, f=f, hf=hf, hw=hw, arms=arms, legs=legs, t=t, lift=lift)


def head(r):
    p = r["hip"]
    fw = r["f"]
    up = r["w"]
    f = r["hf"]
    w = r["hw"]
    lat = r.get("hlat", r.get("lat", X))
    base = r.get("headBase", p + 0.619 * up + 0.025 * fw)
    # C7 to jaw. The face is a blank cast, with a small nose ridge and ears for orientation.
    a = p + 0.52 * up + 0.003 * fw
    b = base + 0.085 * w
    loft(
        a,
        b - a,
        [
            (0, 0.086, 0.066),
            (0.066, 0.066, 0.062),
            (0.116, 0.057, 0.055),
            (0.157, 0.055, 0.056),
            (0.187, 0.063, 0.06),
            (0.207, 0.049, 0.052),
        ],
        SKIN,
        side=lat,
        front=f,
    )

    def face(x, y, z, ang):
        mask = np.maximum(0, np.sin(ang)) ** 6
        ridge = np.exp(-square(x / 0.016)) * np.exp(-square((z - 0.106) / 0.034)) * 0.013
        nose = np.exp(-square(x / 0.015)) * np.exp(-square((z - 0.087) / 0.012)) * 0.014
        cheek = 0.003 * np.exp(-square((abs(x) - 0.04) / 0.023)) * np.exp(-square((z - 0.091) / 0.017))
        eye = 0.005 * np.exp(-square((abs(x) - 0.034) / 0.023)) * np.exp(-square((z - 0.122) / 0.012))
        y += (ridge + nose + cheek - eye) * mask
        return x, y, z

    o = base - 0.004 * f
    loft(
        o,
        w,
        [
            (0.018, 0.018, 0.027, 0.055),
            (0.022, 0.033, 0.044, 0.042),
            (0.033, 0.05, 0.06, 0.033),
            (0.053, 0.066, 0.081, 0.011),
            (0.083, 0.075, 0.097, -0.001),
            (0.109, 0.079, 0.101, -0.006),
            (0.136, 0.078, 0.10, -0.006),
            (0.167, 0.079, 0.096, -0.007),
            (0.198, 0.07, 0.086, -0.012),
            (0.221, 0.049, 0.062, -0.013),
            (0.232, 0.025, 0.031, -0.013),
            (0.235, 0.003, 0.004, -0.013),
        ],
        SKIN,
        side=lat,
        n=64,
        sub=3,
        front=f,
        modifier=face,
        pow=0.94,
    )
    for s in (-1, 1):
        oval(
            o + 0.076 * s * lat - 0.016 * f + 0.102 * w,
            0.013,
            0.016,
            0.031,
            SKIN,
            w=w,
            side=lat,
            front=f,
            n=18,
            st=10,
        )


def torso(r):
    p, f, w = r["hip"], r["f"], r["w"]
    lat = r.get("lat", X)
    seam_ref = f if "lat" in r else Y
    lift = r["lift"]

    # Contoured shirt with a slight hollow at the spine, two pecs and an oblique panel.
    def chest(x, y, z, a):
        front = np.maximum(0, np.sin(a))
        back = np.maximum(0, -np.sin(a))
        pec = 0.019 * np.exp(-square((abs(x) - 0.091) / 0.078) - square((z - 0.46) / 0.059))
        backCut = 0.016 * np.exp(-square(x / 0.032)) * np.exp(-square((z - 0.37) / 0.22))
        y += front * pec + back * backCut
        if lift == "bench":
            y += 0.028 * np.exp(-square((z - 0.22) / 0.117))
        return x, y, z

    def shirtColor(i, j):
        a = 2 * pi * (j + 0.5) / 56
        if abs(sin(a)) < 0.32 and i < 28:
            return CORE
        if i in (1, 2):
            return CORE
        if i == 3:
            return SEAM
        return TEE

    shirt = loft(
        p,
        w,
        [
            (-0.009, 0.145, 0.109),
            (0.037, 0.166, 0.117),
            (0.09, 0.158, 0.115),
            (0.14, 0.147, 0.103),
            (0.195, 0.139, 0.099),
            (0.245, 0.147, 0.099),
            (0.306, 0.171, 0.109),
            (0.37, 0.194, 0.116),
            (0.429, 0.205, 0.119),
            (0.48, 0.213, 0.112),
            (0.511, 0.223, 0.1),
            (0.539, 0.219, 0.092),
            (0.556, 0.198, 0.08),
            (0.572, 0.147, 0.074),
            (0.599, 0.087, 0.066, 0.005),
            (0.602, 0.064, 0.054, 0.004),
        ],
        shirtColor,
        side=lat,
        front=f,
        n=56,
        sub=3,
        modifier=chest,
        pow=0.94,
    )
    for s in (-1, 1):
        path = shirt[3:31, 3 if s == 1 else 25] + s * 0.0007 * lat + 0.0008 * f
        pipe(path, 0.00155, SEAM, n=6, ref=seam_ref)
        path = shirt[6:28, -3 if s == 1 else 31] + s * 0.0007 * lat - 0.0006 * f
        pipe(path, 0.00135, SEAM, n=6, ref=seam_ref)
    loft(
        p + 0.005 * f,
        w,
        [(0.584, 0.105, 0.078), (0.599, 0.088, 0.07), (0.604, 0.076, 0.065), (0.606, 0.064, 0.061)],
        CORE,
        side=lat,
        front=f,
    )
    # Color insets along the trained muscle groups and an understated seam.
    if muscle(lift) in ("Chest", "Back", "Core"):
        from scipy.ndimage import map_coordinates

        primary_muscle = muscle(lift)
        # Round, skin-following zones on the shirt, sampled from its actual contours.
        for side in (-1, 1):
            if primary_muscle == "Chest":
                z0, rz = 26.5, 4.65
                uc, ru = 8.3, 5.21
                sign = 1
            elif primary_muscle == "Core":
                # Paired rectus abdominis + anterior oblique panels (z ≈ 0.085..0.35 m),
                # cleanly between waistband and pecs with a crisp center linea alba gap.
                z0, rz = 13.0, 7.2
                uc, ru = 10.2, 3.5
                sign = 1
            else:
                z0, rz = 25.2, 8.4
                uc, ru = 6.45, 5.41
                sign = -1
            a = np.linspace(-1.535, 1.535, 22)[:, None]
            b = np.linspace(-1, 1, 32)[None, :]
            h = np.sin(a)
            if primary_muscle == "Core":
                width = np.cos(a) ** 0.65
                cols = uc + ru * width * b
                rows = np.broadcast_to(z0 + rz * h, cols.shape)
            else:
                width = (np.cos(a) ** 0.7) * (1 if sign == 1 else (0.7 + 0.35 * h))
                cols = uc + ru * width * b + (0 if sign == 1 else 0.8 * h)
                rows = z0 + rz * h + (-1.05 * b + 0.58 * b * b if sign == 1 else 2.4 * b)
            if side < 0:
                cols = 28 - cols
            if sign < 0:
                cols = 56 - cols
            panel = np.stack(
                [map_coordinates(shirt[..., c], [rows, cols], order=3, mode="nearest") for c in range(3)],
                axis=-1,
            )
            panel += 0.0022 * side * lat + 0.0026 * f * sign
            mesh.rings(panel, ACTIVE, closed=False, cyclic=False, reverse=(side * sign < 0))

    # Shorts and waistband.
    def seat(i, j):
        # A narrow gap at the center seam, with fabric around the inset.
        highlighted = 24 <= j < 32 or 34 <= j < 42
        return ACTIVE if highlighted and 3 <= i < 9 else SHORT

    oval(
        p - 0.023 * w - 0.004 * f,
        0.176,
        0.132,
        0.132,
        seat if muscle(lift) == "Glutes" else SHORT,
        w=w,
        side=lat,
        n=44,
        front=f,
        expo=0.82,
    )
    loft(
        p,
        w,
        [(0.014, 0.18, 0.129), (0.023, 0.178, 0.13), (0.057, 0.17, 0.124), (0.064, 0.163, 0.122)],
        TIGHT,
        side=lat,
        front=f,
        pow=0.89,
    )
    # Heat transfer on the shirt. Three plate cuts echo the app's split mark.
    for i in range(3):
        x = -0.105 + i * 0.011
        col = MARK if i != 1 else HOT
        rect(
            p + x * lat + 0.505 * w + (0.111 + i * 0.002) * f,
            w,
            0.007,
            0.002,
            0.021 - (i == 1) * -0.007,
            col,
            side=lat,
            be=0.0007,
        )


def shoe(a, f, s, normal):
    # A local sole plane lets the heel rotate about the toes or leave the floor.
    lat = unit(np.cross(f, normal))

    def base(y, z=0):
        return a + f * y + normal * (z - 0.104)

    def sideShape(x, y, z, angle):
        return x - 0.005 * s * np.exp(-square((z - 0.17) / 0.065)), y, z

    def form(profile, m):
        return loft(base(0), f, profile, m, side=lat, front=normal, n=30, sub=3, pow=0.72, modifier=sideShape)

    form(
        [
            (-0.088, 0.032, 0.009, 0.02),
            (-0.07, 0.047, 0.014, 0.015),
            (-0.028, 0.052, 0.014, 0.014),
            (0.025, 0.052, 0.012, 0.014),
            (0.08, 0.052, 0.009, 0.017),
            (0.134, 0.059, 0.013, 0.014),
            (0.181, 0.058, 0.013, 0.015),
            (0.21, 0.043, 0.01, 0.024),
            (0.22, 0.016, 0.006, 0.033),
        ],
        TREAD,
    )
    form(
        [
            (-0.088, 0.033, 0.016, 0.034),
            (-0.072, 0.049, 0.023, 0.033),
            (-0.025, 0.053, 0.023, 0.032),
            (0.035, 0.052, 0.02, 0.035),
            (0.091, 0.055, 0.015, 0.032),
            (0.14, 0.061, 0.014, 0.029),
            (0.185, 0.058, 0.012, 0.03),
            (0.21, 0.044, 0.009, 0.037),
            (0.223, 0.017, 0.005, 0.042),
        ],
        SOLE,
    )
    form(
        [
            (-0.081, 0.028, 0.029, 0.071),
            (-0.064, 0.045, 0.043, 0.077),
            (-0.026, 0.049, 0.047, 0.082),
            (0.006, 0.05, 0.046, 0.083),
            (0.049, 0.05, 0.043, 0.082),
            (0.082, 0.05, 0.036, 0.072),
            (0.125, 0.056, 0.026, 0.065),
            (0.166, 0.057, 0.021, 0.057),
            (0.194, 0.049, 0.018, 0.054),
            (0.214, 0.026, 0.009, 0.05),
            (0.219, 0.009, 0.004, 0.048),
        ],
        SHOE,
    )
    for i in range(5):
        y = 0.035 + 0.0155 * i
        z = 0.127 - 0.0082 * i
        pipe(
            [
                base(y - 0.004, z - 0.013) - 0.031 * lat,
                base(y + 0.003, z + 0.002),
                base(y + 0.01, z - 0.014) + 0.031 * lat,
            ],
            0.0035,
            LACE,
            n=8,
            ref=normal,
        )
    for side in (-1, 1):
        q = lat * side
        pipe(
            [
                base(-0.061, 0.101) + 0.043 * q,
                base(-0.028, 0.077) + 0.05 * q,
                base(0.03, 0.06) + 0.052 * q,
                base(0.11, 0.06) + 0.055 * q,
            ],
            0.0037,
            CORE,
            ref=normal,
        )
        pipe(
            [base(-0.014, 0.048) + 0.051 * q, base(0.029, 0.077) + 0.052 * q, base(0.054, 0.092) + 0.05 * q],
            0.0045,
            ACTIVE,
            ref=normal,
        )
    band(base(-0.059, 0.097), normal, 0.014, 0.05, CORE, side=lat, rb=0.006, pow=0.55)


def leg(r, leg):
    s, h, k, a, direction = leg
    primary = muscle(r["lift"])
    normal = unit(r.get("soles", {}).get(s, Z))
    direction = across(normal, direction)
    u = unit(k - h)
    v = unit(a - k)
    up = -v
    # Orient each section toward the knee. The shin and shoe remain independently posed.
    # In kneeling positions foot direction changes independently of the thigh.
    pole = r.get("kneePoles", {}).get(s)
    if pole is not None:
        front = across(u, pole)
    else:
        front = across(u, unit(k - a) + 0.25 * direction)
        if np.dot(front, direction) < 0 and u[2] < -0.5:
            front = -front
    lat = unit(np.cross(u, front))
    lat2 = across(v, np.cross(direction, normal))
    shin_front = np.cross(lat2, v)
    # Soft anatomical volumes tucked beneath the hem.
    thigh = loft(
        k,
        -u,
        [
            (-0.036, 0.035, 0.036, 0.002),
            (-0.008, 0.051, 0.052, 0.007),
            (0.04, 0.057, 0.059, 0.002),
            (0.088, 0.063, 0.075, 0.004),
            (0.136, 0.071, 0.083, 0.007),
            (0.22, 0.082, 0.092, 0.004),
            (0.31, 0.085, 0.096, 0.003),
            (0.38, 0.077, 0.09),
            (0.446, 0.059, 0.065),
        ],
        SKIN,
        n=36,
        side=lat,
        front=front,
    )

    def calf(i, j):
        return ACTIVE if 12 <= i <= 21 and 21 <= j < 33 else SKIN

    loft(
        a,
        up,
        [
            (-0.033, 0.032, 0.032),
            (0.021, 0.034, 0.034),
            (0.077, 0.032, 0.033),
            (0.139, 0.034, 0.042, -0.004),
            (0.211, 0.043, 0.057, -0.008),
            (0.279, 0.057, 0.069, -0.01),
            (0.315, 0.059, 0.069, -0.009),
            (0.364, 0.052, 0.056),
            (0.4, 0.05, 0.054),
            (0.45, 0.051, 0.052),
            (0.48, 0.042, 0.047),
            (0.494, 0.023, 0.029),
        ],
        calf if primary == "Calves" else SKIN,
        n=36,
        side=lat2,
        front=shin_front,
    )
    oval(k + 0.004 * front, 0.056, 0.059, 0.064, SKIN, w=unit(-u - v), side=lat, n=28, st=14)

    def colors(i, j):
        if i < 2:
            return TIGHT
        if i == 2:
            return SEAM
        if primary == "Glutes" and 3 <= i < 8:
            inner = j if s == 1 else 59 - j
            if 33 + int(i == 7) <= inner < 39 - int(i == 3):
                return ACTIVE
        if (min(j, 40 - j) <= 2 and s == 1) or (abs(j - 20) <= 2 and s == -1):
            return CORE
        return SHORT

    shorts = loft(
        h,
        u,
        [
            (-0.066, 0.065, 0.075),
            (0.004, 0.084, 0.118, -0.005),
            (0.086, 0.098, 0.125, 0.001),
            (0.157, 0.099, 0.121, -0.008),
            (0.225, 0.094, 0.107),
            (0.246, 0.093, 0.106),
            (0.257, 0.092, 0.105),
            (0.266, 0.093, 0.104),
        ],
        colors,
        side=lat,
        front=front,
        n=40,
        sub=3,
        pow=0.91,
    )
    loft(
        h,
        u,
        [(0.259, 0.087, 0.1), (0.273, 0.086, 0.096), (0.296, 0.079, 0.093), (0.307, 0.078, 0.09)],
        LOW if primary in ("Quads", "Hamstrings") else TIGHT,
        side=lat,
        front=front,
        n=32,
    )
    if primary in ("Quads", "Hamstrings"):
        from scipy.ndimage import map_coordinates

        alpha = np.linspace(-1.52, 1.48, 16)[:, None]
        b = np.linspace(-1, 1, 25)[None, :]
        h = np.sin(alpha)
        cols = 7.41 + 7.02 * np.cos(alpha) ** 0.62 * b - 0.6 * h
        rows = 11.57 + 5.17 * h - 0.64 * b
        if s < 0:
            cols = 18 - cols
        front_side = 1 if primary == "Quads" else -1
        if front_side < 0:
            cols = 36 - cols
        panel = np.stack(
            [map_coordinates(thigh[..., i], [rows, cols], order=3, mode="nearest") for i in range(3)], axis=-1
        )
        mesh.rings(
            panel + 0.00155 * s * lat + 0.0022 * front * front_side,
            ACTIVE,
            closed=False,
            cyclic=False,
            reverse=(s * front_side < 0),
        )
    for j in [0, 2] if s == 1 else [20, 18]:
        pipe(shorts[5:21, j] + s * 0.002 * lat, 0.0021, SEAM if j % 20 == 0 else ACTIVE, n=7, ref=front)
    loft(
        a,
        up,
        [
            (-0.036, 0.036, 0.036),
            (0.01, 0.038, 0.041),
            (0.055, 0.035, 0.038),
            (0.093, 0.038, 0.039),
            (0.10, 0.037, 0.039),
        ],
        SOCK,
        side=lat2,
        n=26,
        front=shin_front,
    )
    for delta, ma in ((0.075, CORE), (0.085, MARK)):
        band(a + delta * up, up, 0.0385, 0.005, ma, side=lat2, rb=0.0405)
    shoe(a, direction, s, normal)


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


def fingers(o, axis, along, lift, s):
    x = unit(axis)
    z = across(x, -along)
    y = unit(np.cross(z, x))
    if lift == "squat":
        y = -s * y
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


def arm(r, arm):
    s, S, E, G, axis = arm
    L = r["lift"]
    primary = muscle(L)
    b = unit(E - S)
    c = unit(G - E)
    bicep = across(b, c)
    side = unit(np.cross(b, bicep))
    if s < 0:
        side = -side
    fore = across(c, -b)
    lat = r.get("lat", X)
    # Short raglan sleeve over the shoulder, fitted to the upper arm.
    oval(
        S - 0.006 * lat * s,
        0.084,
        0.09,
        0.091,
        ACTIVE if primary == "Shoulders" else TEE,
        w=r["w"],
        side=lat,
        front=r["f"],
        n=36,
        st=20,
    )
    loft(
        S,
        b,
        [
            (-0.075, 0.017, 0.019),
            (-0.06, 0.052, 0.055),
            (-0.032, 0.074, 0.082),
            (0.013, 0.082, 0.088),
            (0.065, 0.073, 0.074),
            (0.102, 0.065, 0.069),
            (0.132, 0.059, 0.067),
            (0.142, 0.059, 0.066),
        ],
        ACTIVE if primary == "Shoulders" else TEE,
        n=36,
        side=side,
        front=bicep,
    )
    loft(
        S,
        b,
        [(0.128, 0.061, 0.069), (0.137, 0.061, 0.068), (0.147, 0.059, 0.066), (0.149, 0.057, 0.065)],
        CORE,
        side=side,
        front=bicep,
        n=36,
    )
    loft(
        S,
        b,
        [(0.131, 0.0615, 0.0695), (0.136, 0.0615, 0.069), (0.138, 0.061, 0.0685)],
        MARK if primary == "Shoulders" else SEAM,
        side=side,
        front=bicep,
        n=36,
    )
    flex = 1 - (np.dot(b, c) + 1) / 2
    armshape = loft(
        S,
        b,
        [
            (0.094, 0.047, 0.05),
            (0.139, 0.055, 0.062, 0.002),
            (0.17, 0.056, 0.064 + flex * 0.004, 0.004),
            (0.213, 0.054, 0.066 + flex * 0.008, 0.007),
            (0.248, 0.048, 0.058 + flex * 0.007, 0.007),
            (0.29, 0.04, 0.043, 0.002),
            (0.315, 0.039, 0.039),
            (0.338, 0.035, 0.035),
            (0.35, 0.025, 0.03),
        ],
        SKIN,
        side=side,
        front=bicep,
    )
    if primary in ("Biceps", "Triceps"):
        rear = primary == "Triceps"
        start = 17 if rear else 1
        pts = armshape[2:18, start : start + 16].copy()
        pts += bicep * (-0.0018 if rear else 0.0018)
        mesh.rings(pts, ACTIVE, closed=False, cyclic=False)
    oval(E - 0.002 * bicep, 0.04, 0.042, 0.043, SKIN, side=side, w=b, n=26)
    loft(
        E,
        c,
        [
            (-0.022, 0.027, 0.029),
            (-0.002, 0.038, 0.04),
            (0.036, 0.047, 0.046, 0.001),
            (0.074, 0.05, 0.049, 0.003),
            (0.125, 0.043, 0.041, 0.003),
            (0.175, 0.033, 0.034),
            (0.22, 0.029, 0.027),
            (0.248, 0.031, 0.025),
            (0.273, 0.034, 0.03),
            (0.296, 0.039, 0.033),
            (0.314, 0.034, 0.028),
        ],
        SKIN,
        side=unit(np.cross(c, fore)),
        n=32,
        front=fore,
    )
    if s == 1:
        band(E + 0.219 * c, c, 0.0345, 0.023, TIGHT, side=axis, rb=0.0325, pow=0.9)
        band(E + 0.226 * c, c, 0.035, 0.003, ACTIVE, side=axis, rb=0.033, pow=0.9)
    palm = r.get("palms", {}).get(s)
    if palm is not None:
        hand(G, *palm, s)
    else:
        fingers(G, axis, c, L, s)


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


def actor(lift, t):
    mesh.begin()
    r = rig(lift, t)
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
        dumbbell(r["arms"][0][3] * V(0, 1, 1) - 0.046 * Z, Z, 0.091)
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


def scene_setup(lift, view, width, height, samples, engine="METAL"):
    global mesh
    bpy.ops.wm.read_factory_settings(use_empty=True)
    sc = bpy.context.scene
    sc.render.engine = "CYCLES"
    sc.cycles.samples = samples
    sc.cycles.use_denoising = True
    sc.cycles.max_bounces = 4
    sc.cycles.diffuse_bounces = 2
    sc.cycles.glossy_bounces = 2
    sc.cycles.use_adaptive_sampling = True
    sc.cycles.adaptive_threshold = 0.035
    sc.cycles.seed = 5
    sc.render.use_persistent_data = True
    if engine == "METAL":
        prefs = bpy.context.preferences.addons["cycles"].preferences
        prefs.compute_device_type = "METAL"
        prefs.get_devices()
        for dev in prefs.devices:
            dev.use = dev.type == "METAL"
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
    sc.view_settings.exposure = 0
    sc.world = bpy.data.worlds.new("Studio")
    sc.world.use_nodes = True
    sc.world.node_tree.nodes["Background"].inputs[0].default_value = (*rgb("6A83A5"), 1)
    sc.world.node_tree.nodes["Background"].inputs[1].default_value = 0.42
    pallet(lift)
    # Lens, elevation, orbit, the subject's center and the horizontal span.
    shots = {
        "bench": [(43, 19, V(0, 0.02, 0.634), 2.455), (0, 64, V(0, 0.105, 0.63), 2.545)],
        "squat": [(61, 12, V(0, 0.064, 0.89), 2.5), (-20, 10, V(0, 0.04, 0.89), 2.50)],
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
    # Large softboxes, a grazing light and a high strip across the opposite shoulder.
    light("Key", target + towards * 2.54 - right * 2.2 + Z * 2.56, target, "EBF6FF", 335, 2.1, 2.65)
    light("Fill", target + towards * 1.1 + right * 3 + Z * 1.36, target, "ADC7EB", 122, 1.37, 2.6)
    light("Edge", target - towards * 1.9 + right * 1.35 + Z * 1.33, target, "8DC7FF", 448, 0.6, 2.85)
    light("Top", target + Z * 3.28 - towards * 0.28, target, "F9FAFF", 164, 1.65)
    light("Trace", target - towards * 1.32 - right * 2.5 + Z * 0.36, target, "54AAFF", 105, 0.42, 2.45)
    # A matte, unmarked floor with an etched radial scale for the planted stance.
    floor = mat("Stage", "101A28", 0.81, 0.0, spec=0.045)
    bpy.ops.mesh.primitive_plane_add(size=140, location=(0, 0, -0.003))
    bpy.context.object.data.materials.append(floor)
    ring = mat("Inlaid steel", "324860", 0.56, 0.22, glow=0.14, spec=0.14)
    mesh = Sculpture()
    mesh.begin()
    radius = extensions()[lift].MOVES[lift].get("radius") if lift not in BASE_MUSCLES else None
    if radius is None:
        radius = (
            0.917
            if lift in ("bench", "chestFly", "pullover", "floorPress")
            else 0.678
            if lift in ("press", "overheadPress", "pullUp")
            else 0.58
        )
    for i in range(96):
        ang = i * 2 * pi / 96
        d = X * cos(ang) + Y * sin(ang)
        length = 0.046 if i % 24 == 0 else 0.025 if i % 4 == 0 else 0.012
        rect(
            d * (radius - 0.025 - length * 0.5) - 0.0025 * Z,
            d,
            0.004 if i % 4 == 0 else 0.002,
            0.0006,
            length,
            LOW if i % 24 == 0 else ring,
            side=np.cross(Z, d),
            be=0.0001,
        )
    for a1, a2, b, ma in [(0, 360, 0.0018, ring), (0, 360, 0.0009, ring)]:
        r = radius if b > 0.001 else radius - 0.083
        pipe(
            [r * (cos(rad(th)) * X + sin(rad(th)) * Y) - 0.0026 * Z for th in np.linspace(a1, a2, 193)],
            b,
            ma,
            ref=Z,
            n=5,
        )
    for shift in (0, 180):
        center = 90 - yaw + shift
        pipe(
            [
                radius * (cos(rad(th)) * X + sin(rad(th)) * Y) - 0.0028 * Z
                for th in np.linspace(center - 13, center + 13, 28)
            ],
            0.0035,
            ACTIVE,
            ref=Z,
            n=6,
        )
    mesh.finish()
    mesh = Sculpture()
    return sc


def render(lift, view, width, height, samples, engine, values, out):
    start = time.time()
    sc = scene_setup(lift, view, width, height, samples, engine)
    for name, t in values:
        output = out / f"{lift}-{view}-{name}.png"
        if output.exists():
            continue
        ts = time.time()
        actor(lift, t)
        # A partial render should never be mistaken for a complete pose on resume.
        temporary = output.with_suffix(".pending.png")
        sc.render.filepath = str(temporary.resolve())
        bpy.ops.render.render(write_still=True)
        temporary.replace(output)
        print(f"Frame {output} at {t:.3f} | {time.time() - ts:.2f}s | {time.time() - start:.2f}s", flush=True)


if __name__ == "__main__":
    args = argparse.ArgumentParser()
    args.add_argument("--lifts", default="squat", help="Comma-separated pose keys or all")
    args.add_argument("--view", default="0")
    args.add_argument("--width", type=int, default=720)
    args.add_argument("--height", type=int)
    args.add_argument("--samples", type=int, default=8)
    args.add_argument("--engine", default="METAL")
    args.add_argument("--poses", default="0,.5,1")
    args.add_argument("--out", default="draft")
    args.add_argument("--half", type=int, default=0)
    a = args.parse_args()
    path = Path(a.out)
    path.mkdir(exist_ok=True, parents=True)
    if a.half:
        frames = [(f"{i:03}", 0.5 - 0.5 * cos(pi * i / a.half)) for i in range(a.half + 1)]
    else:
        frames = [(f"{i:03}", float(t)) for i, t in enumerate(a.poses.split(","))]
    selected = list(BASE_MUSCLES) + list(extensions()) if a.lifts == "all" else a.lifts.split(",")
    for lift in selected:
        for vi in a.view.split(","):
            render(
                lift, int(vi), a.width, a.height or round(a.width * 5 / 6), a.samples, a.engine, frames, path
            )
