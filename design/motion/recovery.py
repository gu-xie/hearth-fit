"""Render the Muscles tab's standing anatomy and tintable layers with Blender 4.5."""

import argparse
from pathlib import Path
from types import SimpleNamespace

import anatomy
import bpy
import numpy as np
import studio as st
from anatomy import _band as band
from anatomy import _gauss as bell
from anatomy import _sstep as smooth
from scipy.interpolate import PchipInterpolator
from scipy.sparse import csr_matrix
from studio import X, Y, Z, unit

MODELS = ("neutral", "male", "female")
SHAPE = {"male": 0.0, "neutral": 0.52, "female": 1.0}

# These names are the muscle groups shown in the log. Leave untracked areas
# (for example forearms) neutral, even when all estimates are present.
FRONT = ("Chest", "Shoulders", "Biceps", "Core", "Quads")
BACK = ("Back", "Shoulders", "Triceps", "Glutes", "Hamstrings", "Calves")
REGIONS = {
    "Chest": ("pectorals",),
    "Shoulders": ("front_delts", "side_delts", "rear_delts"),
    "Back": ("traps", "upper_back", "lats", "lower_back"),
    "Core": ("abs", "obliques"),
    **{name: (name.lower(),) for name in ("Biceps", "Triceps", "Quads", "Hamstrings", "Glutes", "Calves")},
}


def stance(model):
    pose = {
        "lift": "recovery",
        "model": model,
        "hip": 0.999 * Z,
        "w": Z,
        "f": Y,
        "hw": Z,
        "hf": Y,
        "legs": [],
        "arms": [],
        "palms": {},
        "kneePoles": {},
    }
    for s in (-1, 1):
        outward = X * s
        ankle = 0.137 * outward + 0.104 * Z
        hip = pose["hip"] + 0.085 * outward
        forward = unit(Y + 0.31 * outward)
        knee = st.ik(hip, ankle, 0.451, 0.453, forward)
        pose["legs"].append((s, hip, knee, ankle, forward))
        pose["kneePoles"][s] = forward
        shoulder = pose["hip"] + 0.189 * outward + 0.506 * Z
        humerus = unit(0.335 * outward - 0.072 * Y - Z)
        forearm = unit(0.223 * outward + 0.135 * Y - Z)
        elbow = shoulder + 0.320 * humerus
        hand = elbow + 0.304 * forearm
        pose["arms"].append((s, shoulder, elbow, hand, outward))
        pose["palms"][s] = (forearm, unit(Y - 1.60 * outward))
    return pose


def relaxed_hand(center, along, facing, side):
    # Slightly curl each finger around the palm; keep the thumb apart.
    center -= 0.008 * X * side
    along = unit(along - 0.177 * X * side)
    thumb = unit(np.cross(along, facing)) * side
    palm = unit(np.cross(thumb, along)) * side
    st.loft(
        center,
        along,
        [
            (-0.076, 0.015, 0.012, 0.005),
            (-0.053, 0.024, 0.020, 0.002),
            (-0.026, 0.031, 0.021),
            (0.008, 0.039, 0.023),
            (0.026, 0.040, 0.019),
            (0.044, 0.038, 0.014),
            (0.053, 0.020, 0.007),
        ],
        st.SKIN,
        side=thumb,
        front=palm,
        pow=0.82,
    )
    for i, length in enumerate((0.055, 0.072, 0.080, 0.074)):
        start = center + (i - 1.5) * 0.019 * thumb + 0.037 * along
        d = unit(along + (i - 1.5) * 0.036 * thumb + (3 - i) * 0.077 * palm)
        st.loft(
            start,
            d,
            [
                (-0.006, 0.010, 0.010),
                (0.024, 0.009, 0.009),
                (0.50 * length, 0.009, 0.009, 0.002),
                (0.78 * length, 0.007, 0.008, 0.006),
                (0.94 * length, 0.006, 0.006, 0.010),
                (length, 0.001, 0.002, 0.013),
            ],
            st.SKIN,
            side=thumb,
            front=palm,
            n=16,
        )
    st.loft(
        center + 0.021 * thumb + 0.007 * palm,
        unit(0.56 * thumb + along),
        [
            (-0.02, 0.013, 0.014),
            (0.005, 0.017, 0.017, 0.005),
            (0.038, 0.013, 0.012, 0.010),
            (0.062, 0.010, 0.010, 0.017),
            (0.071, 0.006, 0.006, 0.019),
            (0.073, 0.001, 0.002, 0.019),
        ],
        st.SKIN,
        front=palm,
        side=thumb,
        n=18,
    )


def toes(foot):
    side, _, _, ankle, forward = foot
    lateral = unit(np.cross(forward, Z)) * side
    st.oval(
        ankle + 0.008 * forward - 0.022 * Z,
        0.029,
        0.040,
        0.055,
        st.SKIN,
        side=lateral,
        front=forward,
        n=26,
        st=14,
    )
    base = ankle + 0.151 * forward - 0.092 * Z
    for offset, length, width in [
        (-0.035, 0.068, 0.013),
        (-0.013, 0.067, 0.010),
        (0.005, 0.061, 0.009),
        (0.021, 0.053, 0.008),
        (0.035, 0.042, 0.007),
    ]:
        st.oval(
            base + lateral * offset + forward * (length * 0.39),
            width,
            width * 0.94,
            length / 2,
            st.SKIN,
            w=forward,
            side=lateral,
            n=16,
            st=9,
            expo=0.8,
        )


def pec_fold(u):
    return 0.349 + 4.0 * (u - 0.082) ** 2 + 0.019 * smooth(0.12, 0.177, u)


def collarbone(u):
    return 0.5 + 0.031 * np.sin(12.5 * u)


def torso_relief(x, y, z, theta, shape):
    """Study of a standing athlete. Coordinates are metres above the hip."""
    u = np.abs(x)
    front = np.maximum(0, np.sin(theta))
    back = np.maximum(0, -np.sin(theta))
    # Curved lower pectoral border and a gradual falloff over the sternum.
    width = 0.093 - 0.017 * shape
    center = 0.426 - 0.024 * shape + 1.22 * (u - 0.080) ** 2
    chest = bell(u, 0.085, width) * bell(z, center, 0.079 - 0.015 * shape)
    collar = collarbone(u)
    pec = (
        (0.052 + 0.027 * shape) * chest
        + (0.010 - 0.005 * shape) * band(z, pec_fold(u), collar, 0.024) * smooth(0, 0.036, u)
        - (0.010 - 0.006 * shape) * bell(z, pec_fold(u), 0.014) * bell(u, 0.083, 0.080)
        - (0.009 - 0.005 * shape) * bell(u, 0, 0.012) * band(z, 0.376, 0.49, 0.034)
        + 0.005 * bell(z, collar, 0.010) * smooth(0, 0.037, u)
        - 0.004 * bell(z, collar + 0.015, 0.019)
    )
    # Each pair follows the arc of the rib cage. The lower belly has a
    # longer taper and a shallow midline rather than a grid of straight cuts.
    rectus = sum(
        bell(u, x0, radius) * bell(z, h + slope * (u - x0), length)
        for h, x0, radius, length, slope in (
            (0.104, 0.028, 0.031, 0.067, 0.22),
            (0.186, 0.036, 0.039, 0.039, -0.10),
            (0.253, 0.039, 0.041, 0.039, -0.22),
            (0.311, 0.043, 0.045, 0.035, -0.30),
        )
    )
    alba = bell(x, 0, 0.009 + 0.006 * smooth(0.18, 0.07, z)) * band(z, 0.110, 0.362, 0.051)
    flank = 0.042 + 0.044 * smooth(0.041, 0.33, z)
    waist = (
        0.026 * rectus
        - 0.0054 * alba
        - 0.006 * bell(u, flank, 0.014) * band(z, 0.092, 0.333, 0.048)
        + 0.008 * bell(u, flank + 0.030, 0.021) * bell(z, 0.193, 0.090)
        + 0.005
        * bell(u, 0.117, 0.035)
        * sum(bell(z, rib + 0.65 * (u - 0.11), 0.014) for rib in (0.227, 0.268, 0.309))
        - 0.007 * bell(z, u - 0.050, 0.015) * smooth(0.028, 0.117, u)
    )
    y += front * (pec + (1 - 0.42 * shape) * waist - 0.007 * bell(x, 0, 0.009) * bell(z, 0.163, 0.009))
    # Scapulae, trapezius and latissimus sweep into the lumbar muscles.
    ridge = 0.024 + 0.089 * smooth(0.306, 0.585, z)
    back_relief = (
        0.021 * bell(u, ridge, 0.048) * band(z, 0.288, 0.58, 0.087)
        + 0.016 * bell(u, 0.119, 0.052) * bell(z, 0.386 + 0.32 * u, 0.046)
        - 0.006 * bell(z, 0.432 + 0.36 * u, 0.012) * bell(u, 0.127, 0.049)
        + 0.030 * bell(u, 0.100, 0.067) * bell(z, 0.215 + 0.88 * u, 0.119)
        - 0.005 * bell(z, 0.246 + 0.96 * u, 0.015) * bell(u, 0.116, 0.066)
        - 0.006 * bell(z, 0.126 + 1.50 * u, 0.017) * bell(u, 0.107, 0.044)
        + 0.016 * bell(u, 0.033, 0.023) * band(z, 0.078, 0.39, 0.065)
        - 0.008 * bell(x, 0, 0.014) * band(z, 0.051, 0.565, 0.06)
    )
    y -= back * (
        (1 - 0.25 * shape) * back_relief
        - 0.006 * bell(u, 0.050, 0.015) * bell(z, 0.055, 0.018)
        + (0.061 + 0.012 * shape) * bell(z, -0.026, 0.083) * bell(u, 0.083, 0.069)
        - 0.008 * bell(u, 0, 0.023) * band(z, -0.096, 0.015, 0.025)
    )
    x *= 1 + 0.073 * bell(z, 0.398, 0.10) - 0.045 * bell(z, 0.177, 0.085)
    x *= 1 + 0.052 * bell(z, -0.020, 0.112)
    z += 0.011 * smooth(0.128, 0.204, u) * bell(z, 0.37, 0.12)
    z += back * smooth(-0.015, -0.118, z) * (0.037 * bell(u, 0, 0.053) + 0.031 * smooth(0.072, 0.159, u))
    x *= 1 - 0.12 * back * smooth(-0.014, -0.100, z)
    z += 0.029 * smooth(-0.041, -0.132, z) * (0.27 + 0.73 * front)
    y -= 0.021 * front * smooth(-0.017, -0.116, z)
    return x, y, z


def face_relief(x, y, z, angle, shape):
    # Small, simplified features with a relaxed brow and curved lips.
    u = np.abs(x)
    lip = 0.059 + 3.7 * u**2 + 0.0015 * bell(u, 0.007, 0.004)
    brow = 0.136 + 0.004 * bell(u, 0.033, 0.017)
    eye = 0.116 + 0.010 * u + 0.003 * bell(u, 0.031, 0.015)
    y += (
        (0.835 - 0.068 * shape)
        * np.maximum(0, np.sin(angle)) ** 2
        * (
            0.006 * bell(u, 0.027, 0.034) * bell(z, brow, 0.011)
            - 0.006 * bell(u, 0.032, 0.024) * bell(z, 0.12, 0.015)
            + 0.006 * bell(u, 0.032, 0.018) * bell(z, eye + 0.003, 0.005)
            - 0.004 * bell(u, 0.032, 0.019) * bell(z, eye - 0.001, 0.0025)
            + 0.013 * bell(x, 0, 0.014) * bell(z, 0.108, 0.035)
            + 0.0059 * bell(x, 0, 0.013) * bell(z, 0.088, 0.012)
            + 0.0040 * bell(u, 0.013, 0.007) * bell(z, 0.083, 0.006)
            + 0.008 * bell(u, 0.046, 0.020) * bell(z, 0.094, 0.019)
            + 0.004 * bell(u, 0.009, 0.017) * bell(z, lip + 0.004, 0.005)
            + 0.006 * bell(u, 0.002, 0.018) * bell(z, lip - 0.005, 0.004)
            - 0.004 * bell(u, 0.007, 0.020) * bell(z, lip, 0.0025)
            + 0.006 * bell(x, 0, 0.024) * bell(z, 0.035, 0.013)
        )
    )
    return x, y, z


def contours(group, weights, x, z, angle):
    """Follow the visible folds of the standing pose as color falls away at each tendon."""
    u = np.abs(x)
    facing = np.sin(angle)
    if group == "Chest":
        return (
            band(z, pec_fold(u) + 0.006, collarbone(u) - 0.006, 0.010)
            * smooth(0.005, 0.015, u)
            * smooth(0.20, 0.43, facing)
        )
    if group == "Core":
        # Follow the inguinal fold below the obliques. Leave the tendinous
        # intersections and the groove between the two columns visible.
        intersections = sum(bell(z, h + 0.17 * (0.034 - u), 0.008) for h in (0.146, 0.218, 0.282))
        flank = 0.05 + 0.033 * smooth(0.05, 0.32, z)
        return (
            band(z, 0.041 + 0.088 * smooth(0.032, 0.154, u), pec_fold(u) - 0.011, 0.013)
            * smooth(0.02, 0.373, facing)
            * (1 - 0.46 * bell(x, 0, 0.009) - 0.29 * bell(u, flank, 0.008))
            * (1 - 0.32 * intersections * smooth(0.086, 0.063, u))
        )
    if group == "Back":
        # Narrow lumbar columns and a sloping lower border of the lats.
        lower = 0.061 + 0.020 * bell(u, 0, 0.035) + 0.099 * smooth(0.037, 0.147, u)
        return (
            weights * smooth(lower - 0.009, lower + 0.017, z) * (1 - 0.32 * bell(z, 0.155 + u * 1.49, 0.011))
        )
    if group == "Glutes":
        crest = 0.016 + 0.055 * smooth(0.010, 0.156, u)
        fold = -0.118 + 5.6 * (u - 0.077) ** 2
        return band(z, fold, crest, 0.018) * smooth(0.004, 0.018, u) * smooth(0.18, -0.15, facing)
    if group == "Quads":
        tendon = 0.043 + 0.023 * bell(x, 0, 0.028)
        return weights * smooth(tendon - 0.003, tendon + 0.018, z)
    if group == "Hamstrings":
        return weights * smooth(0.06, 0.09, z - 0.063 * bell(x, 0, 0.021))
    # The animated rig allows synergists to overlap. Here each highlight
    # carries its own recovery estimate. Use one shared, curved border at
    # the deltoid insertion so changing a shoulder leaves both arms alone.
    joint = 0.119 + 0.018 * (1 - np.abs(facing))
    arm = smooth(joint - 0.011, joint + 0.011, z)
    if group == "Shoulders":
        return weights * (1 - arm)
    if group == "Triceps":
        return arm * weights * smooth(0.292, 0.251, z + 0.05 * bell(x, 0, 0.014))
    if group == "Biceps":
        return arm * weights * smooth(0.301, 0.265, z + 20 * x**2)
    return weights


def shape_model(pose, parts):
    """Sculpt each 3D form before joining the joints and projecting the muscle layers.

    Keep the rig's vertex order so every model carries the original muscle fields.
    These are illustrative athletic builds, not individual measurements.
    """
    amount = SHAPE[pose["model"]]
    for part, meshes in parts.items():
        for vertices in meshes:
            x, y, z = vertices.T
            h = z - pose["hip"][2]
            u = np.abs(x)
            if part == "torso":
                # Rib cage, iliac crest, and a smooth transition from waist to hip.
                waist = bell(h, 0.19, 0.13)
                ribs = smooth(0.07, 0.38, h)
                hips = bell(h, -0.024, 0.133)
                front = smooth(0.0, 0.093, y)
                y *= 1 + amount * (0.08 * hips - 0.08 * waist - 0.12 * ribs)
                y += front * 0.004 * amount * bell(u, 0, 0.025) * band(h, 0.065, 0.35, 0.055)
                x *= 1 + amount * (0.127 * hips - 0.135 * waist - 0.19 * ribs)
                x *= 1 + (1 - amount) * 0.062 * bell(h, 0.395, 0.125) - 0.043 * waist
                z -= amount * 0.014 * bell(h, 0.521, 0.067) * smooth(0.07, 0.20, u)
            elif part == "head":
                # Taper the neck and mandible separately from the cranium.
                x *= 1.02 - amount * (0.146 * smooth(0.675, 0.60, h) + 0.128 * bell(h, 0.671, 0.040))
                y *= 1 - amount * (0.064 + 0.070 * smooth(0.680, 0.62, h))
            elif part == "arms":
                # Move the entire arm with its shoulder socket. Preserve a
                # natural elbow-to-wrist taper and a relaxed hand.
                mid = np.interp(h, [-0.11, -0.02, 0.204, 0.506], [0.360, 0.340, 0.290, 0.189])
                taper = (
                    amount * (0.090 + 0.164 * smooth(-0.065, 0.21, h))
                    - 0.046 * bell(h, 0.378, 0.138)
                    - (1 - amount) * 0.071 * bell(h, 0.42, 0.16)
                )
                x -= np.sign(x) * (
                    0.029 * amount - 0.014 * (1 - amount) * smooth(0.19, 0.43, h) + (u - mid) * taper
                )
                x -= np.sign(x) * (0.013 * amount * smooth(0.22, -0.02, h))
                y *= 1 - taper
                z -= amount * 0.010 * smooth(0.18, 0.53, h)
            elif part == "legs":
                # Blend a wider pelvic attachment into the thigh and knee.
                hip = smooth(-0.44, -0.058, h)
                shin = bell(h, -0.64, 0.17)
                x += amount * np.sign(x) * (hip * (0.011 + 0.036 * u) - shin * (u - 0.136) * 0.11)
                x += (
                    np.sign(x)
                    * smooth(0.098, 0.183, u)
                    * (0.007 * bell(h, -0.061, 0.062) - 0.006 * bell(h, -0.23, 0.102))
                )
                x -= np.sign(x) * amount * (u - 0.112) * (0.049 * bell(h, -0.272, 0.167) + 0.026 * shin)
                y *= 1 + amount * (0.038 * hip - 0.098 * shin)
            if part in ("legs", "torso"):
                # Continue the iliac crest through the lateral hip, then
                # let the vastus lateralis taper gradually into the knee.
                x += (
                    np.sign(x)
                    * smooth(0.112, 0.163, u)
                    * ((0.011 - 0.004 * amount) * bell(h, -0.004, 0.045) - 0.0075 * bell(h, -0.121, 0.102))
                )


def make_body(pose, group=None):
    # Reuse the demo rig's continuous anatomical weight fields. Sample the
    # same topology with one active group at a time, with no exercise load.
    muscles = REGIONS[group] if group else ()
    pose["active_muscles"] = {m: {"role": "primary", "intensity": 1.0, "sides": "both"} for m in muscles}
    st.mesh.begin()

    def detail(origin, axis, profile, material, *, modifier, n, sub, **options):
        head = origin[2] > 1.58
        foot = origin[2] < 0.01

        def relief(x, y, z, angle):
            if origin is pose["hip"]:
                return torso_relief(x, y, z, angle, SHAPE[pose["model"]])
            if head:
                return face_relief(x, y, z, angle, SHAPE[pose["model"]])
            base = y.copy()
            x, y, z = modifier(x, y, z, angle)
            y = 0.74 * y + 0.26 * base
            if origin[2] > 1.52:
                flare = bell(z, 0.042, 0.037)
                x *= 1 + 0.26 * flare
                y *= 1 + 0.16 * flare
            if foot:
                z -= 0.038 * smooth(0.13, 0.21, z)
                y += 0.003 * np.cos(305 * x) * bell(z, 0.125, 0.028) * np.maximum(0, np.sin(angle))
            if any(origin is a[1] for a in pose["arms"]):
                # Flatten the remaining tendon between the two heads of the
                # triceps, with a rounder anterior belly above the elbow.
                y += 0.008 * bell(z, 0.196, 0.058) * bell(x, 0, 0.034) * np.maximum(0, np.sin(angle))
                y += 0.007 * bell(z, 0.206, 0.063) * bell(x, 0, 0.015) * np.maximum(0, -np.sin(angle))
            if any(origin is a[2] for a in pose["arms"]):
                # A relaxed wrist narrows before it meets the hand.
                taper = 1.0 - 0.360 * smooth(0.225, 0.310, z)
                x *= taper
                y *= taper
            if any(origin is leg[3] for leg in pose["legs"]):
                y -= (
                    0.013
                    * bell(z, 0.30, 0.09)
                    * bell(np.abs(x), 0.022, 0.018)
                    * np.maximum(0, -np.sin(angle))
                )
                x *= 1 + 0.13 * bell(z, 0.302, 0.076) - 0.06 * bell(z, 0.082, 0.032)
            if any(origin is leg[2] for leg in pose["legs"]):
                outward = np.sign(origin[0]) * np.cos(angle)
                y -= (
                    0.009
                    * bell(z, 0.237, 0.13)
                    * bell(np.abs(x), 0.035, 0.024)
                    * np.maximum(0, -np.sin(angle))
                )
                y += 0.013 * bell(z, 0.242, 0.12) * bell(x, 0, 0.024) * np.maximum(0, np.sin(angle))
                x *= 1 + 0.083 * bell(z, 0.232 + 0.07 * outward, 0.133)
                y += (
                    0.009
                    * np.maximum(0, np.sin(angle))
                    * bell(z, 0.081, 0.052)
                    * smooth(-0.35, -0.78, outward)
                )
            return x, y, z

        attrs = options.get("attrs_fn")
        if attrs and group:

            def mapped(points, x, y, z, angle):
                muscle, fiber = attrs(points, x, y, z, angle)
                # Torso-only formulas must not project onto the limbs.
                if group == "Back" and origin is pose["hip"]:
                    # Continue the upper trapezius through the neck transition.
                    muscle[..., 0] = np.maximum(
                        muscle[..., 0],
                        smooth(0.515, 0.56, z)
                        * smooth(0.004, 0.018, np.abs(x))
                        * smooth(-0.02, -0.34, np.sin(angle)),
                    )
                if group not in ("Chest", "Glutes", "Core") or origin is pose["hip"]:
                    muscle[..., 0] = contours(group, muscle[..., 0], x, z, angle)
                return muscle, fiber

            options["attrs_fn"] = mapped
        return st.loft(
            origin, axis, profile, material, modifier=relief, n=n * 2, sub=sub * (4 if head else 2), **options
        )

    form = SimpleNamespace(
        X=X, Y=Y, Z=Z, unit=unit, across=st.across, oval=st.oval, loft=detail, hand=relaxed_hand
    )
    anatomy.build_torso(form, pose)
    neck = len(st.mesh.verts)
    anatomy.build_head(form, pose)
    hips = len(st.mesh.verts)
    for leg in pose["legs"]:
        anatomy.build_leg(form, pose, leg)
        toes(leg)
    shoulders = len(st.mesh.verts)
    for arm in pose["arms"]:
        anatomy.build_arm(form, pose, arm)
    if group is None:
        vertices = st.mesh.verts
        shape_model(
            pose,
            {
                "torso": vertices[:neck],
                "head": vertices[neck:hips],
                "legs": vertices[hips:shoulders],
                "arms": vertices[shoulders:],
            },
        )
        st.mesh.finish()
    else:
        return np.concatenate(st.mesh.m_attrs)[:, 0].copy()


def scene(back, height, samples):
    sc = st.scene_setup("curl", 0, height // 2, height, samples, "CPU")
    for obj in list(sc.objects):
        if obj.type != "CAMERA":
            bpy.data.objects.remove(obj, do_unlink=True)
    sc.render.film_transparent = True
    sc.render.image_settings.color_mode = "RGBA"
    sc.render.image_settings.compression = 95
    sc.render.dither_intensity = 0
    sc.render.use_persistent_data = False
    sc.cycles.max_bounces = 2
    sc.cycles.diffuse_bounces = 1
    sc.view_settings.exposure = 0.03

    # One porcelain surface across the whole silhouette. The same material
    # on joints and limbs removes seams caused by the animated rig's UVs.
    porcelain = st.mat("Porcelain", "646E7B", rough=0.52, spec=0.37)
    nodes = porcelain.node_tree.nodes
    links = porcelain.node_tree.links
    ao = nodes.new("ShaderNodeAmbientOcclusion")
    ao.samples = 6
    ao.inputs["Distance"].default_value = 0.075
    occlusion = anatomy._mix_float(nodes, links, ao.outputs["AO"], 0.25, 1.0)
    attr = nodes.new("ShaderNodeAttribute")
    attr.attribute_name = "MuscleAttr"
    detail = anatomy._mix_float(nodes, links, attr.outputs["Alpha"], 0.49, 1.0)
    amount = anatomy._math(nodes, links, "MULTIPLY", detail, occlusion)
    base = anatomy._mix_rgba(nodes, links, amount, st.rgb("212B39"), st.rgb("706F74"))
    edge = nodes.new("ShaderNodeLayerWeight").outputs["Facing"]
    glaze = anatomy._mix_rgba(nodes, links, edge, base, (0.50, 0.59, 0.69), blend="MULTIPLY")
    ink = nodes.new("ShaderNodeAttribute")
    ink.attribute_name = "Portrait"
    finish = anatomy._mix_rgba(nodes, links, 1, glaze, ink.outputs["Color"], blend="MULTIPLY")
    links.new(finish, nodes["Principled BSDF"].inputs["Base Color"])
    anatomy.ANAT_ECORCHE = anatomy.ANAT_HEAD = st.SKIN = porcelain
    sc.render.threads_mode = "FIXED"
    sc.render.threads = 6

    focus = Z * 0.94
    front, east = (-Y, -X) if back else (Y, X)
    st.light("Softbox", focus + 3.2 * east + 2.1 * front + 3.5 * Z, focus, "FFF0E6", 590, 1.38, 1.87)
    st.light("Fill", focus - 2.3 * east + 2.2 * front + 0.95 * Z, focus, "C1DFFF", 88, 2.2, 2.55)
    st.light("Rim", focus - 1.8 * east - 1.35 * front + 1.6 * Z, focus, "96D8FF", 554, 0.59, 3.3)
    st.light("Edge", focus + 1.65 * east - 1.35 * front + 0.5 * Z, focus, "E8F2FF", 178, 0.63, 3)
    st.light("Top", focus + 0.1 * front + 3.2 * Z, focus, "EDF7FF", 84, 1.5)
    cam = sc.camera
    cam.location = st.vec(focus + front * 6 + Z * 0.33)
    cam.data.ortho_scale = 1.94
    cam.rotation_euler = st.vec(focus - np.array(cam.location)).to_track_quat("-Z", "Y").to_euler()
    return sc


def relax_joints(obj, groups):
    # Bridge the separate sliding surfaces of the moving rig. Preserve
    # the muscle attributes and relax the union before lighting the pose.
    bpy.context.view_layer.objects.active = obj
    obj.select_set(True)
    mesh = obj.data
    mesh.remesh_voxel_size = 0.002
    mesh.use_remesh_preserve_attributes = True
    mesh.use_remesh_preserve_volume = True
    bpy.ops.object.voxel_remesh()
    mesh.polygons.foreach_set("use_smooth", np.ones(len(mesh.polygons), dtype=bool))
    smoothing = obj.modifiers.new(name="Relax joints", type="SMOOTH")
    smoothing.factor = 0.75
    smoothing.iterations = 15

    # Blend hip, neck and knee transitions without rounding fingertips or
    # softening the landmarks of the abdominal wall.
    xyz = np.empty((len(mesh.vertices), 3), "f")
    mesh.vertices.foreach_get("co", xyz.ravel())
    u, _, z = xyz.T
    join = obj.vertex_groups.new(name="Joint transitions")
    weight = np.maximum.reduce(
        [
            bell(z, 0.925, 0.079) * smooth(0.22, 0.19, np.abs(u)),
            bell(z, 0.557, 0.058),
            bell(z, 0.090, 0.039),
            bell(z, 1.585, 0.041),
            bell(z, 1.208, 0.041) * smooth(0.18, 0.25, np.abs(u)),
        ]
    )
    for step in range(1, 21):
        indices = np.flatnonzero((weight * 20).round() == step)
        if len(indices):
            join.add(indices.tolist(), step / 20, "REPLACE")
    union = obj.modifiers.new(name="Blend joints", type="SMOOTH")
    union.vertex_group, union.factor, union.iterations = join.name, 0.8, 98

    # The voxel conversion copies weights from the closest source vertices.
    # Diffuse them over the new surface to avoid steps along the mask edges.
    n = len(mesh.vertices)
    edges = np.empty((len(mesh.edges), 2), "i")
    mesh.edges.foreach_get("vertices", edges.ravel())
    links = csr_matrix((np.ones(len(edges), "f"), edges.T), shape=(n, n))
    links += links.T
    degree = np.asarray(links.sum(axis=1)).clip(1)
    for name in (*groups, "MuscleAttr", "FiberAttr"):
        field, width = ("value", 1) if name in groups else ("color", 4)
        values = np.empty((n, width), "f")
        mesh.attributes[name].data.foreach_get(field, values.ravel())
        for _ in range(12):
            values = 0.25 * values + 0.75 * (links @ values) / degree
        mesh.attributes[name].data.foreach_set(field, values.ravel())


def poise(mesh, pose):
    """Set the adult figures in a relaxed stance, keeping the
    chest and back square to the viewer and the feet planted. Apply the same
    transformation to the hair as the colored body.
    """
    if pose["model"] == "neutral":
        return
    points = np.empty((len(mesh.vertices), 3), "f")
    mesh.vertices.foreach_get("co", points.ravel())
    x, y, z = points.T
    woman = pose["model"] == "female"
    # One knee is slightly forward, with opposite slopes in the pelvis and
    # the shoulder girdle. Preserve separate arm silhouettes at the waist.
    weight = 0.88 if woman else -0.52
    h = z - 1.0
    hip = bell(h, 0.0, 0.316)
    shoulder = bell(h, 0.51, 0.176)
    z += x * weight * (0.067 * hip - 0.049 * shoulder)
    x += weight * (0.020 * hip - 0.004 * shoulder) + np.sign(x) * (0.013 if not woman else -0.004) * smooth(
        0.8, 0, z
    )
    y += np.tanh(x * 18) * weight * 0.042 * smooth(0.94, 0.34, z)
    # Turn the head slightly, then lift the chin. The recovery map stays
    # orthographic so the position of an arm is still easy to predict.
    head = smooth(1.553, 1.658, z)
    yaw = (0.30 if woman else -0.29) * head
    chin = (0.061 if woman else 0.034) * head
    y[:], z[:] = (
        0.017 + (y - 0.017) * np.cos(chin) - (z - 1.72) * np.sin(chin),
        1.72 + (z - 1.72) * np.cos(chin) + (y - 0.017) * np.sin(chin),
    )
    x[:], y[:] = (
        x * np.cos(yaw) - (y - 0.017) * np.sin(yaw),
        0.017 + (y - 0.017) * np.cos(yaw) + x * np.sin(yaw),
    )
    mesh.vertices.foreach_set("co", points.ravel())
    mesh.update()


def portrait(mesh, pose):
    """Graphic brow, lash and lip lines in the same cool slate as the figure."""
    field = mesh.color_attributes.new(name="Portrait", type="FLOAT_COLOR", domain="POINT")
    # Skip leaves the neutral sculpture without stylized facial features.
    if pose["model"] == "neutral":
        field.data.foreach_set("color", np.ones(len(mesh.vertices) * 4, "f"))
        return
    coords = np.empty((len(mesh.vertices), 3), "f")
    mesh.vertices.foreach_get("co", coords.ravel())
    face = (coords[:, 2] > 1.63) & (coords[:, 1] > 0.048)
    x, y, z = coords[face].T
    h = z - 1.618
    u = np.abs(x)
    s = SHAPE[pose["model"]]
    # Follow the curvature of the sculpted lids. Narrow the line at each
    # end and leave a small highlight clear of the iris.
    eye = 0.114 + (0.067 + 0.082 * s) * (u - 0.029)
    brow = 0.131 + s * 0.003 + (0.006 + 0.003 * s) * bell(u, 0.037, 0.018)
    lens = band(u, 0.016, 0.051, 0.004)
    arc = eye + (0.0056 + 0.0022 * s) * bell(u, 0.032, 0.013)
    pale = band(h, eye - 0.0045, arc, 0.0019) * lens
    iris = bell(u, 0.032, 0.0067) * bell(h, 0.115, 0.0069) * lens
    lid = bell(h, arc, 0.0022 + 0.0007 * s) * band(u, 0.014, 0.055, 0.006)
    brows = bell(h, brow, 0.0050 - 0.00125 * s) * band(u, 0.014, 0.056, 0.006)
    mouth = 0.059 + 4.8 * u**2 + 0.0015 * bell(u, 0.007, 0.004)
    lips = bell(h, mouth, 0.0027) * smooth(0.028, 0.017, u)
    nostril = bell(u, 0.009, 0.005) * bell(h, 0.079, 0.0028)
    bevel = 0.94 * brows + 0.94 * lid + 1.96 * iris + 0.69 * lips + 0.17 * nostril - 0.90 * pale
    if pose["model"] == "male":
        beard = smooth(0.056 + u * 0.53, 0.037 + u * 0.41, h) * smooth(0.0, 0.021, u) + smooth(
            0.052, 0.034, h
        )
        bevel += 0.36 * beard * smooth(0.076, 0.101, y) + 0.21 * bell(h, 0.069, 0.004) * bell(u, 0.016, 0.017)
    else:
        bevel += 0.19 * bell(h, mouth - 0.001, 0.006) * smooth(0.025, 0.016, u)
    color = np.ones((len(coords), 4), "f")
    color[face, :3] = (1 - 0.96 * np.clip(bevel, -0.95, 1))[:, None]
    if pose["model"] == "female":
        color[face, 1:3] *= 1 - 0.35 * (bell(h, mouth - 0.001, 0.008) * smooth(0.024, 0.016, u))[:, None]
    color[face, :3] += (0.81 * bell(u, 0.029, 0.0022) * bell(h, 0.117, 0.0019))[:, None]
    field.data.foreach_set("color", color.ravel())


def hairstyle(pose):
    """A close crop and a tied bun keep the shoulders and upper back visible."""
    model = pose["model"]
    if model == "neutral":
        return
    pulled_back = model == "female"
    hair = st.mat("Graphite", "20283A", rough=0.57, spec=0.15, sheen=0.002)
    form = st.Sculpture()
    form.begin()
    angle = np.linspace(0, 2 * np.pi, 192, endpoint=False)[None, :]
    c, s = np.cos(angle), np.sin(angle)
    t = np.linspace(0, 1, 70)[:, None]
    # Trace the temples, leave room above the ears, follow the nape.
    line = 0.128 + 0.046 * smooth(0.24, 0.75, s) - 0.073 * smooth(-0.07, -0.83, s)
    line -= 0.030 * bell(s, 0.22, 0.101) + 0.002 * bell(s, 1, 0.084)
    line += 0.0028 * np.sin(8 * angle) + 0.016 * bell(s, -0.155, 0.154)
    if not pulled_back:
        line += 0.009 * s * bell(c, -0.51, 0.10) - 0.019 * s * bell(c, 0.30, 0.32)
    h = line + (0.236 - line) * np.sin(t * np.pi / 2)
    at = [0.025, 0.055, 0.084, 0.11, 0.138, 0.168, 0.199, 0.221, 0.232, 0.236]
    width = PchipInterpolator(at, [0.035, 0.064, 0.074, 0.078, 0.077, 0.078, 0.069, 0.048, 0.024, 0.001])(h)
    depth = PchipInterpolator(at, [0.04, 0.08, 0.096, 0.100, 0.099, 0.095, 0.085, 0.061, 0.03, 0.001])(h)
    center = PchipInterpolator(
        at, [0.035, 0.011, -0.001, -0.006, -0.006, -0.007, -0.012, -0.013, -0.013, -0.013]
    )(h)
    flow = angle + 1.08 * t * (c if pulled_back else 1) + 0.046 * np.sin(angle * 7 + 3 * t)
    sweep = np.maximum(0, s) * (0.87 + 0.13 * c)
    ridges = 0.0025 * np.sin(12 * flow) + 0.00083 * np.sin(27 * flow)
    rise = smooth(0, 0.065, t) * smooth(1, 0.74, t)
    volume = (0.006 + ridges + (0.009 if pulled_back else 0.026) * sweep) * rise
    x = (width * 1.026 + volume) * c
    y = (depth + volume) * s + center + 0.021
    x *= 1 - 0.11 * smooth(0.13, 0.04, h)
    if pulled_back:
        y *= 0.936
        y -= t**2 * 0.045
        h += 0.013 * t
    else:
        x += 0.016 * t**2
        y += 0.004 * t
        h += 0.019 * t + 0.022 * sweep * np.sin(t * np.pi)
        h += sweep * rise * (0.002 * np.sin(19 * flow) + 0.007 * np.sin(4 * flow))
    form.rings(np.stack([x, y, h + 1.618], axis=-1), hair, closed=True)
    if pulled_back:
        lat = (t - 0.5) * (np.pi - 0.001)
        radius = np.cos(lat) * (1 + 0.045 * np.sin(10 * angle + lat * 3) + 0.014 * np.sin(24 * angle - lat))
        x = radius * 0.054 * c
        y = -0.087 + radius * 0.043 * s
        z = 1.844 + 0.046 * np.sin(lat) - 0.007 * radius * s + 0.003 * radius * c
        form.rings(np.stack([x, y, z], axis=-1), hair, closed=True)
    form.finish()
    poise(form.obj.data, pose)
    form.obj.name = "Hairstyle"
    mod = form.obj.modifiers.new(name="Soft waves", type="SMOOTH")
    mod.factor, mod.iterations = 0.55, 5


def training_kit(mesh, pose):
    """Seamless training kit. Evaluate on the welded body so it follows each pose."""
    coords = np.empty((len(mesh.vertices), 3), "f")
    mesh.vertices.foreach_get("co", coords.ravel())
    x, y, z = coords.T
    u, h = np.abs(x), z - pose["hip"][2]
    shape = SHAPE[pose["model"]]
    rise = 0.047 + 0.004 * shape + (0.018 + shape * 0.029) * smooth(0.002, 0.18, u)
    hem = -0.175 + 0.028 * shape + 0.044 * smooth(0.075, 0.192, u)
    waist = band(h, hem, rise, 0.0025) * smooth(0.229, 0.212, u)
    piping = bell(h, rise - 0.033, 0.0028) + 0.7 * bell(h, hem + 0.009, 0.003)
    shorts = waist * (0.918 - 0.298 * piping + 0.037 * smooth(rise - 0.033, rise - 0.028, h))
    if pose["model"] != "female":
        return shorts

    # A curved neckline and narrow straps leave the deltoids, traps and
    # abdominal wall readable. Keep the band below the pectoral muscles.
    bottom = 0.313 + 0.015 * smooth(0.06, 0.15, u)
    neckline = 0.417 + 0.192 * smooth(0.0, 0.107, u)
    outside = 0.161 - 0.051 * smooth(0.364, 0.485, h)
    chest = smooth(outside + 0.002, outside - 0.002, u) * smooth(0.002, -0.002, h - neckline)
    racer = 0.162 - 0.13 * smooth(0.345, 0.442, h) + 0.082 * smooth(0.428, 0.543, h)
    edge = 0.469 + 0.118 * smooth(0.001, 0.106, u)
    back = smooth(racer + 0.002, racer - 0.002, u) * smooth(-0.002, 0.002, edge - h)
    front = smooth(-0.012, 0.034, y)
    top = band(h, bottom, 0.588, 0.0025) * (front * chest + (1 - front) * back)
    banding = smooth(bottom + 0.031, bottom + 0.026, h)
    top *= smooth(0.16, 0.14, u) * smooth(0.249, 0.299, h)
    trim = bell(h, bottom + 0.025, 0.003) + front * bell(h, neckline - 0.008, 0.004)
    return shorts + top * (0.90 + 0.054 * banding - 0.26 * trim)


def layers(sc, pose, side, folder, groups):
    # A shader AOV is a separate render pass. All masks see exactly the same
    # occlusion, camera projection and anti-aliasing as the neutral sculpture.
    mesh = st.mesh.obj.data
    shader = anatomy.ANAT_ECORCHE.node_tree

    def pass_for(name, weights):
        assert len(weights) == len(mesh.vertices), name
        assert (0.90 if name == "Kit" else 0.95) < weights.max() <= 1.001, name
        attr = mesh.attributes.new(name, "FLOAT", "POINT")
        attr.data.foreach_set("value", weights)
        channel = sc.view_layers[0].aovs.add()
        channel.name, channel.type = name, "VALUE"
        source = shader.nodes.new("ShaderNodeAttribute")
        source.attribute_name = name
        output = shader.nodes.new("ShaderNodeOutputAOV")
        output.aov_name = name
        shader.links.new(source.outputs["Fac"], output.inputs["Value"])

    for name in groups:
        pass_for(name, make_body(pose, name))
    relax_joints(st.mesh.obj, groups)
    mesh = st.mesh.obj.data
    pass_for("Kit", training_kit(mesh, pose))
    portrait(mesh, pose)
    poise(mesh, pose)
    hairstyle(pose)
    sc.use_nodes = True
    compositor = sc.node_tree
    nodes, links = compositor.nodes, compositor.links
    nodes.clear()
    passes = nodes.new("CompositorNodeRLayers").outputs
    composite = nodes.new("CompositorNodeComposite")
    clothing = nodes.new("CompositorNodeMixRGB")
    clothing.blend_type = "MULTIPLY"
    links.new(passes["Kit"], clothing.inputs[0])
    links.new(passes["Image"], clothing.inputs[1])
    clothing.inputs[2].default_value = (0.045, 0.068, 0.138, 1)
    links.new(clothing.outputs[0], composite.inputs["Image"])
    # These layers receive their final color in SwiftUI. Give them more light
    # than the neutral base so multiplication retains both highlights and shade.
    lit = nodes.new("CompositorNodeExposure")
    shading = nodes.new("CompositorNodeMixRGB")
    shading.blend_type = "MIX"
    shading.inputs[0].default_value = 0.38
    links.new(passes["Image"], shading.inputs[1])
    links.new(clothing.outputs[0], shading.inputs[2])
    links.new(shading.outputs[0], lit.inputs["Image"])
    lit.inputs["Exposure"].default_value = 1.05
    files = nodes.new("CompositorNodeOutputFile")
    files.base_path = str(folder)
    files.format.file_format = "PNG"
    files.format.color_mode = "RGBA"
    files.format.compression = 95
    for index, group in enumerate(groups):
        cutout = nodes.new("CompositorNodeSetAlpha")
        cutout.mode = "APPLY"
        links.new(lit.outputs["Image"], cutout.inputs["Image"])
        links.new(passes[group], cutout.inputs["Alpha"])
        filename = f"recovery-{side}-{group}"
        if index == 0:
            files.file_slots[0].path = filename
            slot = files.inputs[0]
        else:
            slot = files.file_slots.new(filename)
        links.new(cutout.outputs["Image"], slot)


def remove_render_metadata(path):
    """Keep the PNG pixels intact, dropping Blender's timestamps and render timings."""
    data = path.read_bytes()
    result = bytearray(data[:8])
    start = 8
    while start < len(data):
        size = int.from_bytes(data[start : start + 4], "big")
        end = start + 12 + size  # Length, type, payload and CRC.
        if data[start + 4 : start + 8] not in (b"tEXt", b"eXIf"):
            result.extend(data[start:end])
        start = end
    path.write_bytes(result)


def render(model, back, folder, height, samples):
    sc = scene(back, height, samples)
    pose = stance(model)
    make_body(pose)
    side = model + ("-back" if back else "-front")
    groups = BACK if back else FRONT
    layers(sc, pose, side, folder, groups)
    sc.render.filepath = str(folder / f"recovery-{side}.png")
    bpy.ops.render.render(write_still=True)
    remove_render_metadata(Path(sc.render.filepath))
    for group in groups:
        name = f"recovery-{side}-{group}"
        layer = (folder / f"{name}0001.png").replace(folder / f"{name}.png")
        remove_render_metadata(layer)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path)
    parser.add_argument("--height", type=int, default=1200)
    parser.add_argument("--samples", type=int, default=32)
    parser.add_argument("--models", nargs="+", choices=MODELS, default=MODELS)
    args = parser.parse_args()
    args.folder.mkdir(parents=True, exist_ok=True)
    for model in args.models:
        for rear in (False, True):
            render(model, rear, args.folder.resolve(), args.height, args.samples)
    bpy.ops.wm.read_factory_settings(use_empty=True)
