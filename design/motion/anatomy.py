"""MoveKit-inspired continuous sculpted anatomical écorché figure, activation API, and fiber shader."""

from math import cos, pi, sin

import bpy
import numpy as np

# Canonical 18 anatomical muscle IDs shared across studio.py and all 5 exercise modules.
MUSCLE_IDS = (
    # Anterior & lateral torso
    "pectorals",
    "abs",
    "obliques",
    # Posterior torso
    "traps",
    "upper_back",
    "lats",
    "lower_back",
    # Shoulders
    "front_delts",
    "side_delts",
    "rear_delts",
    # Arms
    "biceps",
    "triceps",
    "forearms",
    # Lower body
    "glutes",
    "quads",
    "hamstrings",
    "adductors",
    "calves",
)

MUSCLE_ID_SET = frozenset(MUSCLE_IDS)

# Primary/secondary muscle activations for the 5 base scenes defined in studio.py.
BASE_ACTIVATION = {
    "bench": {
        "primary": ("pectorals",),
        "secondary": ("front_delts", "triceps"),
        "peak_t": 1.0,
    },
    "row": {
        "primary": ("lats", "upper_back"),
        "secondary": ("rear_delts", "biceps", "lower_back", "forearms"),
        "peak_t": 1.0,
    },
    "squat": {
        "primary": ("quads", "glutes"),
        "secondary": ("hamstrings", "adductors", "abs"),
        "peak_t": 1.0,
    },
    "press": {
        "primary": ("front_delts", "side_delts"),
        "secondary": ("triceps", "traps"),
        "peak_t": 1.0,
    },
    "curl": {
        "primary": ("biceps",),
        "secondary": ("forearms",),
        "peak_t": 1.0,
    },
}

# Fallback mapping from legacy single-group "muscle" strings when an extension has not set "primary" yet.
LEGACY_MUSCLE_MAP = {
    "Chest": (("pectorals",), ("front_delts", "triceps")),
    "Shoulders": (("front_delts", "side_delts"), ("triceps", "traps")),
    "Triceps": (("triceps",), ("front_delts",)),
    "Back": (("lats", "upper_back"), ("rear_delts", "biceps", "lower_back")),
    "Biceps": (("biceps",), ("forearms",)),
    "Quads": (("quads",), ("glutes", "hamstrings")),
    "Glutes": (("glutes",), ("hamstrings", "lower_back")),
    "Hamstrings": (("hamstrings",), ("glutes", "lower_back")),
    "Calves": (("calves",), ()),
    "Core": (("abs",), ("obliques",)),
}


def _validate_muscle_list(lift, field, items):
    out = tuple(items)
    for mid in out:
        if mid not in MUSCLE_ID_SET:
            raise ValueError(f"Unknown muscle ID '{mid}' in {lift}.{field}; valid: {MUSCLE_IDS}")
    return out


def _normalize_side(lift, val):
    if val in (None, "both"):
        return "both"
    if val in ("left", "right"):
        return val
    raise ValueError(f"Invalid side '{val}' in {lift}.sides; expected 'both', 'left', or 'right'")


def muscle_activation(st, lift, t=0.5):
    """Return validated per-muscle activation map for `lift` at phase `t` in [0, 1].

    Each entry maps muscle_id -> {"role": "primary"|"secondary", "intensity": float, "sides": str}.
    Primary muscles stay clearly readable at pose 0 / cover (~0.84) and peak cleanly (~1.00) at peak_t.
    Secondary muscles stay clearly subordinate (~0.52..0.68) in a softer warm rose/salmon tone.
    """
    if lift in BASE_ACTIVATION:
        spec = BASE_ACTIVATION[lift]
    else:
        spec = st.extensions()[lift].MOVES[lift]

    if "primary" in spec:
        primary = _validate_muscle_list(lift, "primary", spec["primary"])
        if not primary:
            raise ValueError(f"{lift}.primary must be non-empty")
        secondary = _validate_muscle_list(lift, "secondary", spec.get("secondary", ()))
        overlap = set(primary) & set(secondary)
        if overlap:
            raise ValueError(f"{lift} primary/secondary muscle overlap: {sorted(overlap)}")
    else:
        legacy = st.muscle(lift)
        primary, secondary = LEGACY_MUSCLE_MAP.get(legacy, (("pectorals",), ()))

    peak_t = float(spec.get("peak_t", 1.0))
    if not (0.0 <= peak_t <= 1.0):
        raise ValueError(f"{lift}.peak_t must be in [0, 1], got {peak_t}")

    sides_spec = spec.get("sides", "both")
    if isinstance(sides_spec, dict):
        for k, v in sides_spec.items():
            if k not in MUSCLE_ID_SET:
                raise ValueError(f"Unknown muscle ID '{k}' in {lift}.sides")
            _normalize_side(lift, v)
        side_lookup = lambda m: _normalize_side(lift, sides_spec.get(m, "both"))
    else:
        default_side = _normalize_side(lift, sides_spec)
        side_lookup = lambda _m: default_side

    dt = st.cap(t - peak_t, -1.0, 1.0)
    phase = 0.5 + 0.5 * cos(pi * dt)
    primary_intensity = 0.84 + 0.16 * phase
    secondary_intensity = 0.52 + 0.16 * phase

    active = {}
    for mid in primary:
        active[mid] = {"role": "primary", "intensity": primary_intensity, "sides": side_lookup(mid)}
    for mid in secondary:
        active[mid] = {"role": "secondary", "intensity": secondary_intensity, "sides": side_lookup(mid)}
    return active


def _eval_activation_channels(active, weights, side_mask=None):
    """Combine per-vertex anatomical muscle weight fields into (primary_w, secondary_w) in [0, 1].

    `weights`: dict[muscle_id -> ndarray (H, W) in [0, 1]].
    `side_mask`: optional (right_mask, left_mask) tuple of ndarrays in [0, 1], or int side (-1/+1).
    """
    sample = next(iter(weights.values()))
    pri = np.zeros_like(sample, dtype=float)
    sec = np.zeros_like(sample, dtype=float)

    for mid, w_arr in weights.items():
        info = active.get(mid)
        if info is None:
            continue
        smode = info["sides"]
        if isinstance(side_mask, (int, float)):
            if smode == "right" and side_mask < 0:
                continue
            if smode == "left" and side_mask > 0:
                continue
            eff = w_arr * info["intensity"]
        elif side_mask is not None:
            r_mask, l_mask = side_mask
            if smode == "right":
                eff = w_arr * r_mask * info["intensity"]
            elif smode == "left":
                eff = w_arr * l_mask * info["intensity"]
            else:
                eff = w_arr * info["intensity"]
        else:
            eff = w_arr * info["intensity"]

        if info["role"] == "primary":
            pri = np.maximum(pri, eff)
        else:
            sec = np.maximum(sec, eff)

    # Primary takes precedence cleanly over overlapping secondary borders.
    sec = np.clip(sec * (1.0 - 0.85 * pri), 0.0, 1.0)
    return np.clip(pri, 0.0, 1.0), sec


# ---------------------------------------------------------------------------
# Smooth Mathematical Anatomical Helpers
# ---------------------------------------------------------------------------


def _sstep(lo, hi, x):
    t = np.clip((x - lo) / (hi - lo), 0.0, 1.0)
    return t * t * (3.0 - 2.0 * t)


def _band(x, lo, hi, s_lo=0.02, s_hi=None):
    if s_hi is None:
        s_hi = s_lo
    return _sstep(lo - s_lo, lo + s_lo, x) * (1.0 - _sstep(hi - s_hi, hi + s_hi, x))


def _gauss(x, c, w):
    d = (x - c) / w
    return np.exp(-(d * d))


def _ang_dist(a, target):
    """Shortest signed angular distance in [-pi, pi]."""
    return np.arctan2(np.sin(a - target), np.cos(a - target))


# ---------------------------------------------------------------------------
# Unified Procedural MoveKit Écorché Shader (Vertex-Attribute Driven)
# ---------------------------------------------------------------------------


def _srgb(hex_str):
    vals = [int(hex_str.strip("#")[k : k + 2], 16) / 255.0 for k in (0, 2, 4)]
    return tuple(v / 12.92 if v <= 0.04045 else ((v + 0.055) / 1.055) ** 2.4 for v in vals)


def _mix_float(nodes, links, fac, a, b, clamp=True):
    n = nodes.new("ShaderNodeMix")
    n.data_type = "FLOAT"
    n.clamp_factor = clamp
    if isinstance(fac, (int, float)):
        n.inputs[0].default_value = float(fac)
    else:
        links.new(fac, n.inputs[0])
    if isinstance(a, (int, float)):
        n.inputs[2].default_value = float(a)
    else:
        links.new(a, n.inputs[2])
    if isinstance(b, (int, float)):
        n.inputs[3].default_value = float(b)
    else:
        links.new(b, n.inputs[3])
    return n.outputs[0]


def _mix_rgba(nodes, links, fac, a, b, blend="MIX", clamp=True):
    n = nodes.new("ShaderNodeMix")
    n.data_type = "RGBA"
    n.blend_type = blend
    n.clamp_factor = clamp
    if isinstance(fac, (int, float)):
        n.inputs[0].default_value = float(fac)
    else:
        links.new(fac, n.inputs[0])
    if isinstance(a, tuple):
        n.inputs[6].default_value = (*a, 1.0) if len(a) == 3 else a
    else:
        links.new(a, n.inputs[6])
    if isinstance(b, tuple):
        n.inputs[7].default_value = (*b, 1.0) if len(b) == 3 else b
    else:
        links.new(b, n.inputs[7])
    return n.outputs[2]


def _math(nodes, links, op, a, b=None, clamp=False):
    n = nodes.new("ShaderNodeMath")
    n.operation = op
    n.use_clamp = clamp
    if isinstance(a, (int, float)):
        n.inputs[0].default_value = float(a)
    else:
        links.new(a, n.inputs[0])
    if b is not None:
        if isinstance(b, (int, float)):
            n.inputs[1].default_value = float(b)
        else:
            links.new(b, n.inputs[1])
    return n.outputs[0]


def _make_directional_striation(nodes, links, uv_out, angle_rad, freq_across=76.0, freq_along=6.5):
    """Build fine, organic procedural muscle-fiber striations: rotate UV FIRST, then stretch across fibers!"""
    # Rotate in UV space BEFORE non-uniform scaling (ShaderNodeMapping POINT scales before rotating!).
    rot = nodes.new("ShaderNodeVectorRotate")
    rot.rotation_type = "Z_AXIS"
    rot.inputs["Center"].default_value = (0.5, 0.5, 0.0)
    rot.inputs["Angle"].default_value = angle_rad
    links.new(uv_out, rot.inputs["Vector"])

    mapping = nodes.new("ShaderNodeMapping")
    mapping.vector_type = "POINT"
    mapping.inputs["Scale"].default_value = (freq_across, freq_along, 1.0)
    links.new(rot.outputs["Vector"], mapping.inputs["Vector"])

    noise = nodes.new("ShaderNodeTexNoise")
    noise.inputs["Scale"].default_value = 1.0
    noise.inputs["Detail"].default_value = 6.0
    noise.inputs["Roughness"].default_value = 0.62
    noise.inputs["Distortion"].default_value = 0.14
    links.new(mapping.outputs["Vector"], noise.inputs["Vector"])

    wave = nodes.new("ShaderNodeTexWave")
    wave.wave_type = "BANDS"
    wave.bands_direction = "X"
    wave.wave_profile = "SIN"
    wave.inputs["Scale"].default_value = 0.52
    wave.inputs["Distortion"].default_value = 2.8
    wave.inputs["Detail"].default_value = 2.8
    wave.inputs["Detail Scale"].default_value = 1.3
    links.new(mapping.outputs["Vector"], wave.inputs["Vector"])

    raw = _mix_float(nodes, links, 0.34, noise.outputs["Fac"], wave.outputs["Fac"])
    crisp = nodes.new("ShaderNodeMapRange")
    crisp.clamp = True
    crisp.interpolation_type = "SMOOTHSTEP"
    crisp.inputs["From Min"].default_value = 0.28
    crisp.inputs["From Max"].default_value = 0.74
    crisp.inputs["To Min"].default_value = 0.0
    crisp.inputs["To Max"].default_value = 1.0
    links.new(raw, crisp.inputs["Value"])
    return crisp.outputs["Result"]


def _shade_silhouette(nodes, links, color):
    """Keep the silver silhouette legible where it meets the gray floor."""
    facing = nodes.new("ShaderNodeLayerWeight").outputs["Facing"]
    return _mix_rgba(nodes, links, facing, color, (0.20, 0.20, 0.20), blend="MULTIPLY")


def _build_ecorche_shader():
    """Unified MoveKit écorché shader reading per-vertex MuscleAttr, FiberAttr, FiberUV, and Cycles AO."""
    m = bpy.data.materials.new("MoveKitEcorche")
    m.use_nodes = True
    nt = m.node_tree
    nodes = nt.nodes
    links = nt.links
    nodes.clear()

    out = nodes.new("ShaderNodeOutputMaterial")
    bsdf = nodes.new("ShaderNodeBsdfPrincipled")
    links.new(bsdf.outputs["BSDF"], out.inputs["Surface"])

    # Vertex attributes: MuscleAttr=(R:primary, G:secondary, B:muscle_vs_tendon, A:crevice)
    m_attr = nodes.new("ShaderNodeAttribute")
    m_attr.attribute_name = "MuscleAttr"
    m_sep = nodes.new("ShaderNodeSeparateColor")
    links.new(m_attr.outputs["Color"], m_sep.inputs["Color"])
    pri_w = m_sep.outputs["Red"]
    sec_w = m_sep.outputs["Green"]
    muscle_mask = m_sep.outputs["Blue"]
    crevice_w = m_attr.outputs["Alpha"]

    # FiberAttr=(R:oblique_pos, G:oblique_neg, B:horizontal, A:extra)
    f_attr = nodes.new("ShaderNodeAttribute")
    f_attr.attribute_name = "FiberAttr"
    f_sep = nodes.new("ShaderNodeSeparateColor")
    links.new(f_attr.outputs["Color"], f_sep.inputs["Color"])
    ob_pos = f_sep.outputs["Red"]
    ob_neg = f_sep.outputs["Green"]
    horiz = f_sep.outputs["Blue"]

    # 4 directional procedural fiber striation layers on FiberUV -> fine, organic, direction-true!
    uv = nodes.new("ShaderNodeUVMap")
    uv.uv_map = "FiberUV"
    st_vert = _make_directional_striation(nodes, links, uv.outputs["UV"], 0.0, 74.0, 6.2)
    st_obp = _make_directional_striation(nodes, links, uv.outputs["UV"], 0.70, 70.0, 6.0)
    st_obn = _make_directional_striation(nodes, links, uv.outputs["UV"], -0.70, 70.0, 6.0)
    st_hor = _make_directional_striation(nodes, links, uv.outputs["UV"], 1.44, 68.0, 5.8)

    s1 = _mix_float(nodes, links, ob_pos, st_vert, st_obp)
    s2 = _mix_float(nodes, links, ob_neg, s1, st_obn)
    striation = _mix_float(nodes, links, horiz, s2, st_hor)

    # Rich MoveKit cool stone-gray neutral muscle colors (~140-165 sRGB midtone, refined fine fiber grooves!).
    neu_col = _mix_rgba(nodes, links, striation, _srgb("434952"), _srgb("707680"))
    # Silvery cool-gray tendon / aponeurosis / fascia (linea alba, IT band, patella, Achilles, wrists).
    ten_col = _mix_rgba(nodes, links, striation, _srgb("6E747E"), _srgb("8A9099"))
    base_neu = _mix_rgba(nodes, links, muscle_mask, ten_col, neu_col)

    # Primary vivid anatomical coral-red / vermilion with crisp fine fiber striations preserved underneath!
    pri_col = _mix_rgba(nodes, links, striation, _srgb("5C0D08"), _srgb("D12A1E"))
    # Secondary softer warm rose / terracotta with striations preserved!
    sec_col = _mix_rgba(nodes, links, striation, _srgb("642925"), _srgb("B85C54"))

    # Blend neutral -> secondary -> primary smoothly modulated by muscle_mask so tendons stay pale silver!
    eff_sec = _math(nodes, links, "MULTIPLY", sec_w, muscle_mask, clamp=True)
    eff_pri = _math(nodes, links, "MULTIPLY", pri_w, muscle_mask, clamp=True)
    col_with_sec = _mix_rgba(nodes, links, eff_sec, base_neu, sec_col)
    col_with_pri = _mix_rgba(nodes, links, eff_pri, col_with_sec, pri_col)

    # Cycles Ambient Occlusion combined with sculpted anatomical crevice factor (`crevice_w`).
    ao = nodes.new("ShaderNodeAmbientOcclusion")
    ao.samples = 8
    ao.inside = False
    ao.inputs["Distance"].default_value = 0.10
    ao_pow = _math(nodes, links, "POWER", ao.outputs["AO"], 1.65, clamp=True)
    combined_occ = _math(nodes, links, "MULTIPLY", ao_pow, crevice_w, clamp=True)
    occ_fac = _mix_float(nodes, links, combined_occ, 0.34, 1.0)

    # Deepen crevices naturally (dark charcoal on neutral muscles, deep crimson-maroon on active red muscles!).
    any_act = _math(nodes, links, "MAXIMUM", eff_pri, _math(nodes, links, "MULTIPLY", eff_sec, 0.55), clamp=True)
    crev_col = _mix_rgba(nodes, links, any_act, _srgb("20242A"), _srgb("380805"))
    final_col = _mix_rgba(nodes, links, occ_fac, crev_col, col_with_pri)
    links.new(_shade_silhouette(nodes, links, final_col), bsdf.inputs["Base Color"])

    # Tactile sculptural roughness + subtle anatomical satin sheen.
    rough_val = _mix_float(nodes, links, striation, 0.58, 0.45)
    links.new(rough_val, bsdf.inputs["Roughness"])
    bsdf.inputs["Metallic"].default_value = 0.02
    bsdf.inputs["Specular IOR Level"].default_value = 0.39
    bsdf.inputs["Coat Weight"].default_value = 0.06
    bsdf.inputs["Coat Roughness"].default_value = 0.36

    # Refined 3D bump combining fine longitudinal muscle fibers + sculpted sulcus grooves!
    fiber_bump = _math(nodes, links, "MULTIPLY", striation, _mix_float(nodes, links, muscle_mask, 0.20, 1.0))
    total_height = _mix_float(nodes, links, 0.45, fiber_bump, crevice_w)
    bump = nodes.new("ShaderNodeBump")
    bump.inputs["Strength"].default_value = 0.34
    bump.inputs["Distance"].default_value = 0.0024
    links.new(total_height, bump.inputs["Height"])
    links.new(bump.outputs["Normal"], bsdf.inputs["Normal"])
    return m


def _build_head_shader():
    """Smooth matte cool stone-gray shader for mannequin head, hands, and bare feet."""
    m = bpy.data.materials.new("MoveKitHead")
    m.use_nodes = True
    nt = m.node_tree
    nodes = nt.nodes
    links = nt.links
    nodes.clear()

    out = nodes.new("ShaderNodeOutputMaterial")
    bsdf = nodes.new("ShaderNodeBsdfPrincipled")
    links.new(bsdf.outputs["BSDF"], out.inputs["Surface"])

    ao = nodes.new("ShaderNodeAmbientOcclusion")
    ao.samples = 8
    ao.inside = False
    ao.inputs["Distance"].default_value = 0.075
    ao_pow = _math(nodes, links, "POWER", ao.outputs["AO"], 1.35, clamp=True)
    ao_fac = _mix_float(nodes, links, ao_pow, 0.50, 1.0)
    col = _mix_rgba(nodes, links, ao_fac, _srgb("32373E"), _srgb("7D838C"))
    links.new(_shade_silhouette(nodes, links, col), bsdf.inputs["Base Color"])

    bsdf.inputs["Roughness"].default_value = 0.48
    bsdf.inputs["Metallic"].default_value = 0.02
    bsdf.inputs["Specular IOR Level"].default_value = 0.36
    bsdf.inputs["Coat Weight"].default_value = 0.04
    bsdf.inputs["Coat Roughness"].default_value = 0.38
    return m


ANAT_HEAD = None
ANAT_ECORCHE = None


def init_materials():
    """Create the MoveKit continuous écorché material set for the active Blender scene."""
    global ANAT_HEAD, ANAT_ECORCHE
    ANAT_HEAD = _build_head_shader()
    ANAT_ECORCHE = _build_ecorche_shader()


# ---------------------------------------------------------------------------
# Continuous Sculpted Body Builders: Head, Torso+Pelvis, Legs, Bare Feet, Arms
# ---------------------------------------------------------------------------


def build_head(st, r):
    """Sculpted neutral mannequin head + anatomical neck with sternocleidomastoid ridges."""
    p = r["hip"]
    fw = r["f"]
    up = r["w"]
    f = r["hf"]
    w = r["hw"]
    lat = r.get("hlat", r.get("lat", st.X))
    base = r.get("headBase", p + 0.619 * up + 0.025 * fw)
    active = r["active_muscles"]

    a = p + 0.525 * up + 0.002 * fw
    b = base + 0.088 * w

    def neck_mod(x, y, z, ang):
        front = np.maximum(0.0, np.sin(ang))
        back = np.maximum(0.0, -np.sin(ang))
        t_z = np.clip(z / 0.19, 0.0, 1.0)
        scm_x = 0.014 + 0.035 * t_z
        scm = 0.0065 * _gauss(np.abs(x), scm_x, 0.015) * (np.sin(pi * t_z) ** 0.7)
        throat = -0.005 * _gauss(x, 0.0, 0.015) * _gauss(z, 0.045, 0.035)
        nape = -0.004 * _gauss(x, 0.0, 0.018) * np.sin(pi * t_z)
        y = y + front * (scm + throat) + back * nape
        return x, y, z

    def neck_attrs(pts, x, y, z, ang):
        back = _sstep(-0.15, -0.55, np.sin(ang))
        r_mask = _sstep(-0.008, 0.012, x)
        l_mask = _sstep(-0.008, 0.012, -x)
        traps_w = back * _band(z, 0.00, 0.14, 0.02, 0.04) * _sstep(0.006, 0.022, np.abs(x))
        pri, sec = _eval_activation_channels(active, {"traps": traps_w}, (r_mask, l_mask))
        muscle_b = np.clip(0.55 * _band(z, 0.00, 0.15, 0.02, 0.04) + 0.45 * traps_w, 0.15, 0.90)
        crev = 1.0 - 0.35 * _gauss(x, 0.0, 0.012) * back
        m_attr = np.stack([pri, sec, muscle_b, crev], axis=-1)
        f_attr = np.zeros_like(m_attr)
        return m_attr, f_attr

    st.loft(
        a,
        b - a,
        [
            (0.000, 0.084, 0.064),
            (0.048, 0.066, 0.060),
            (0.098, 0.056, 0.054),
            (0.148, 0.053, 0.054),
            (0.184, 0.058, 0.058),
            (0.205, 0.046, 0.050),
        ],
        ANAT_ECORCHE,
        side=lat,
        front=f,
        n=32,
        sub=2,
        modifier=neck_mod,
        attrs_fn=neck_attrs,
    )

    def face_mod(x, y, z, ang):
        mask = np.maximum(0.0, np.sin(ang)) ** 5
        brow = 0.0048 * _gauss(x, 0.0, 0.048) * _gauss(z, 0.136, 0.013)
        ridge = 0.0125 * _gauss(x, 0.0, 0.015) * _gauss(z, 0.107, 0.032)
        nose = 0.0135 * _gauss(x, 0.0, 0.014) * _gauss(z, 0.087, 0.012)
        cheek = 0.0040 * _gauss(np.abs(x), 0.040, 0.022) * _gauss(z, 0.092, 0.018)
        eye = 0.0055 * _gauss(np.abs(x), 0.033, 0.021) * _gauss(z, 0.121, 0.012)
        chin = 0.0042 * _gauss(x, 0.0, 0.020) * _gauss(z, 0.038, 0.015)
        y = y + (brow + ridge + nose + cheek + chin - eye) * mask
        return x, y, z

    o = base - 0.004 * f
    st.loft(
        o,
        w,
        [
            (0.016, 0.017, 0.025, 0.053),
            (0.022, 0.032, 0.043, 0.041),
            (0.034, 0.049, 0.059, 0.032),
            (0.054, 0.064, 0.080, 0.011),
            (0.084, 0.074, 0.096, -0.001),
            (0.110, 0.078, 0.100, -0.006),
            (0.138, 0.077, 0.099, -0.006),
            (0.168, 0.078, 0.095, -0.007),
            (0.199, 0.069, 0.085, -0.012),
            (0.221, 0.048, 0.061, -0.013),
            (0.232, 0.024, 0.030, -0.013),
            (0.236, 0.003, 0.004, -0.013),
        ],
        ANAT_HEAD,
        side=lat,
        n=56,
        sub=3,
        front=f,
        modifier=face_mod,
        pow=0.94,
    )
    for s in (-1, 1):
        st.oval(
            o + 0.075 * s * lat - 0.015 * f + 0.102 * w,
            0.012,
            0.015,
            0.030,
            ANAT_HEAD,
            w=w,
            side=lat,
            front=f,
            n=16,
            st=10,
        )


def build_torso(st, r):
    """ONE continuous sculpted écorché torso + pelvis + glutes mesh (zero shorts seam, zero stickers!)."""
    p, f, w = r["hip"], r["f"], r["w"]
    lat = r.get("lat", st.X)
    lift = r["lift"]
    active = r["active_muscles"]

    def torso_mod(x, y, z, ang):
        sa = np.sin(ang)[None, :]
        ca = np.cos(ang)[None, :]
        ax = np.abs(x)
        front = np.maximum(0.0, sa)
        back = np.maximum(0.0, -sa)
        side_w = np.abs(ca)

        # --- ANTERIOR: Pectorals, sculpted 6-pack Abs, Obliques & Serratus ---
        # Broad athletic pectoralis major with thick lower shelf & crisp sternal cleavage.
        pec_zone = _band(z, 0.352, 0.530, 0.024, 0.022) * _sstep(0.008, 0.032, ax) * _sstep(0.08, 0.45, sa)
        pec_shelf = 0.025 * pec_zone * (0.72 + 0.28 * _gauss(z, 0.415, 0.055))
        sternal_cleave = -0.009 * _gauss(ax, 0.0, 0.015) * _band(z, 0.34, 0.54, 0.02, 0.02)
        pec_under_groove = -0.0065 * _gauss(z, 0.346, 0.014) * _sstep(0.020, 0.055, ax) * _sstep(0.25, 0.65, sa)
        clavicle_ridge = 0.0075 * _gauss(z, 0.548, 0.011) * _sstep(0.015, 0.040, ax) * _sstep(0.15, 0.55, sa)

        # Full athletic rectus abdominis sculpted as continuous columns with tendinous intersections.
        ab_width = 0.068 * (0.68 + 0.32 * _sstep(0.04, 0.16, z))
        ab_col = _band(z, 0.045, 0.338, 0.022, 0.018) * _sstep(0.008, 0.022, ax) * (1.0 - _sstep(ab_width - 0.012, ab_width + 0.012, ax))
        # 3 crisp horizontal tendinous intersections (carving a realistic 6-pack + lower ab!).
        tendon_cuts = (
            _gauss(z, 0.282, 0.011) + _gauss(z, 0.214, 0.011) + _gauss(z, 0.146, 0.011)
        )
        ab_relief = 0.0170 * ab_col * (1.0 - 0.62 * tendon_cuts)
        linea_alba = -0.0075 * _gauss(ax, 0.0, 0.011) * _band(z, 0.04, 0.34, 0.02, 0.02)
        linea_semi = -0.0065 * _gauss(ax, ab_width + 0.008, 0.012) * _band(z, 0.05, 0.33, 0.02, 0.02)

        # Lateral obliques + serratus rib digitations.
        ob_zone = _band(z, 0.045, 0.355, 0.025, 0.030) * _sstep(0.50, 0.85, side_w) * _sstep(-0.35, 0.15, sa)
        serr = 0.0028 * np.sin(3.5 * pi * np.clip((z - 0.24) / 0.13, 0.0, 1.0)) ** 2 * _band(z, 0.24, 0.37, 0.02, 0.02)
        ob_lat_bulge = (0.0125 + serr) * ob_zone

        # --- POSTERIOR: Cohesive Back Tapestry (Traps, Upper Back, Lats, Erectors) & Sculpted Glutes ---
        # Deep continuous spinal furrow from sacrum up to C7.
        spine_furrow = -0.017 * _gauss(ax, 0.0, 0.020) * _band(z, 0.04, 0.56, 0.03, 0.03)
        # Trapezius diamond + heroic upper shoulder slope.
        trap_w = 0.042 + 0.115 * _gauss(z, 0.51, 0.085) + 0.030 * _sstep(0.28, 0.45, z)
        trap_zone = _band(z, 0.26, 0.60, 0.035, 0.020) * _sstep(0.012, 0.032, ax) * (1.0 - _sstep(trap_w - 0.022, trap_w + 0.022, ax))
        trap_relief = 0.014 * trap_zone
        # Upper back (infraspinatus, teres, rhomboids over shoulder blades).
        ub_zone = _band(z, 0.35, 0.525, 0.028, 0.024) * _sstep(0.055, 0.088, ax) * _sstep(-0.10, -0.45, sa)
        ub_relief = 0.0165 * ub_zone
        # Broad V-tapered Latissimus Dorsi sweeping smoothly across mid/lateral back!
        lat_zone = _band(z, 0.135, 0.435, 0.035, 0.032) * _sstep(0.035, 0.075, ax) * _sstep(0.20, -0.30, sa)
        lat_back = 0.017 * lat_zone
        lat_wing_x = 0.021 * lat_zone * side_w * (0.45 + 0.55 * _sstep(0.18, 0.38, z))
        # Lumbar erector spinae columns smoothly flanking lower spine.
        er_zone = _band(z, 0.045, 0.245, 0.026, 0.035) * _sstep(0.014, 0.030, ax) * (1.0 - _sstep(0.064, 0.090, ax))
        er_relief = 0.0135 * er_zone

        # Sculpted continuous gluteus maximus + gluteus medius (ZERO horizontal seam!).
        glute_post = _band(z, -0.118, 0.052, 0.024, 0.038) * _sstep(0.010, 0.038, ax) * _sstep(-0.08, -0.45, sa)
        glute_full = 0.032 * glute_post * (0.65 + 0.35 * _gauss(z, -0.042, 0.055))
        glute_cleft = -0.022 * _gauss(ax, 0.0, 0.018) * _band(z, -0.115, 0.020, 0.02, 0.03)
        glute_med_x = 0.016 * _band(z, -0.085, 0.065, 0.028, 0.032) * side_w * _sstep(0.30, -0.25, sa)

        # Apply front & back displacements along Y and lateral flare along X.
        y_front = front * (pec_shelf + sternal_cleave + pec_under_groove + clavicle_ridge + ab_relief + linea_alba + linea_semi)
        y_back = -back * (spine_furrow + trap_relief + ub_relief + lat_back + er_relief + glute_full + glute_cleft)
        arch = 0.024 * _gauss(z, 0.22, 0.115) if lift == "bench" else 0.0
        y = y + y_front + y_back + arch
        x = x + np.sign(x) * (ob_lat_bulge + lat_wing_x + glute_med_x)
        return x, y, z

    def torso_attrs(pts, x, y, z, ang):
        sa = np.sin(ang)[None, :]
        ca = np.cos(ang)[None, :]
        ax = np.abs(x)
        r_mask = _sstep(-0.008, 0.012, x)
        l_mask = _sstep(-0.008, 0.012, -x)

        # Clean, continuous anatomical muscle weights (no gaps, soft organic tendon transitions!).
        # 1. Pectorals: full anterior chest from sternum to deltopectoral groove.
        w_pec = (
            _band(z, 0.355, 0.528, 0.020, 0.020)
            * _sstep(0.010, 0.028, ax)
            * _sstep(0.02, 0.38, sa)
        )
        # 2. Rectus abdominis: full central abdominal columns.
        ab_width = 0.072 * (0.66 + 0.34 * _sstep(0.04, 0.16, z))
        w_abs = (
            _band(z, 0.042, 0.338, 0.020, 0.018)
            * _sstep(0.008, 0.022, ax)
            * (1.0 - _sstep(ab_width - 0.014, ab_width + 0.014, ax))
            * _sstep(0.45, 0.78, sa)
        )
        # 3. Obliques & serratus: lateral waist & lower ribcage cleanly meeting abs & lats.
        w_obl = (
            _band(z, 0.048, 0.360, 0.024, 0.028)
            * _sstep(ab_width - 0.006, ab_width + 0.022, ax)
            * _sstep(-0.28, 0.14, sa)
            * (1.0 - 0.85 * w_pec)
        )
        # 4. Trapezius: upper shoulder/neck crest + clean mid/lower thoracic diamond.
        trap_halfw = 0.036 + 0.105 * _gauss(z, 0.525, 0.072) + 0.028 * _sstep(0.28, 0.45, z)
        w_trap = (
            _band(z, 0.265, 0.598, 0.032, 0.018)
            * _sstep(0.008, 0.026, ax)
            * (1.0 - _sstep(trap_halfw - 0.020, trap_halfw + 0.020, ax))
            * _sstep(0.08, -0.28, sa)
        )
        # 5. Upper back (rhomboids / infraspinatus / teres): fills entire scapular zone seamlessly beside traps!
        w_ub = (
            _band(z, 0.352, 0.528, 0.024, 0.022)
            * _sstep(trap_halfw - 0.022, trap_halfw + 0.014, ax)
            * _sstep(-0.04, -0.35, sa)
        )
        # 6. Latissimus dorsi: broad V-taper wings flowing smoothly from lumbar fascia up to upper back & axilla!
        lat_med = 0.042 + 0.032 * _sstep(0.22, 0.11, z)
        w_lat = (
            _band(z, 0.140, 0.415, 0.032, 0.030)
            * _sstep(lat_med - 0.018, lat_med + 0.022, ax)
            * _sstep(0.18, -0.24, sa)
            * (1.0 - 0.75 * w_ub)
            * (1.0 - 0.70 * w_trap)
        )
        # 7. Lower back (erectors): paired lumbar columns smoothly blending into thoracolumbar fascia.
        w_lb = (
            _band(z, 0.055, 0.255, 0.024, 0.032)
            * _sstep(0.012, 0.028, ax)
            * (1.0 - _sstep(0.062, 0.088, ax))
            * _sstep(-0.45, -0.78, sa)
        )
        # 8. Glutes (gluteus maximus + medius): continuous smooth curve from iliac crest to gluteal fold!
        w_glu = (
            _band(z, -0.115, 0.056, 0.020, 0.030)
            * _sstep(0.010, 0.032, ax)
            * _sstep(0.20, -0.22, sa)
        )

        weights = {
            "pectorals": w_pec,
            "abs": w_abs,
            "obliques": w_obl,
            "traps": w_trap,
            "upper_back": w_ub,
            "lats": w_lat,
            "lower_back": w_lb,
            "glutes": w_glu,
        }
        pri, sec = _eval_activation_channels(active, weights, (r_mask, l_mask))

        # Muscle-vs-tendon mask (B): 1.0 across muscle bellies, smoothly dipping to silvery fascia at
        # sternum, linea alba, thoracolumbar diamond, iliac crest, and anterior groin/pelvis!
        total_muscle = np.clip(
            w_pec + w_abs + w_obl + w_trap + w_ub + w_lat + w_lb + w_glu,
            0.0,
            1.0,
        )
        # Tendinous intersections on abs reduce muscle_b slightly for realistic pale fascia bands!
        ab_bands = (
            _gauss(z, 0.282, 0.008) + _gauss(z, 0.214, 0.008) + _gauss(z, 0.146, 0.008)
        ) * w_abs
        muscle_b = np.clip(total_muscle * (1.0 - 0.55 * ab_bands), 0.10, 1.0)

        # Anatomical crevice/sulcus darkening (A) along crisp natural grooves!
        groove = (
            0.70 * _gauss(ax, 0.0, 0.013) * _sstep(0.2, 0.7, sa) * _band(z, 0.04, 0.53, 0.02, 0.02)  # Sternum + linea alba
            + 0.65 * _gauss(z, 0.346, 0.012) * _sstep(0.2, 0.7, sa) * _sstep(0.015, 0.05, ax)       # Lower pec shelf
            + 0.58 * ab_bands                                                                         # Ab intersections
            + 0.56 * _gauss(ax, ab_width + 0.008, 0.011) * _sstep(0.3, 0.7, sa) * _band(z, 0.05, 0.33, 0.02, 0.02)
            + 0.72 * _gauss(ax, 0.0, 0.017) * _sstep(-0.2, -0.7, sa) * _band(z, -0.11, 0.55, 0.02, 0.02)  # Spine + gluteal cleft
            + 0.38 * _gauss(z, 0.355, 0.015) * _sstep(-0.1, -0.5, sa) * _sstep(0.06, 0.11, ax)       # Lat / scapular border
        )
        crev = np.clip(1.0 - groove, 0.24, 1.0)

        # Directional muscle-fiber orientations (FiberAttr: R=+42deg, G=-42deg, B=horiz-fan).
        ob_pos = np.clip(w_lat * r_mask + w_obl * l_mask + w_glu * r_mask, 0.0, 1.0)
        ob_neg = np.clip(w_lat * l_mask + w_obl * r_mask + w_glu * l_mask, 0.0, 1.0)
        horiz = np.clip(0.90 * w_pec + 0.72 * w_ub + 0.55 * w_trap * _band(z, 0.36, 0.52, 0.04, 0.04), 0.0, 1.0)

        m_attr = np.stack([pri, sec, muscle_b, crev], axis=-1)
        f_attr = np.stack([ob_pos, ob_neg, horiz, np.full_like(pri, 0.5)], axis=-1)
        return m_attr, f_attr

    # Continuous athletic torso + pelvis + glutes profile from z=-0.132 up to z=+0.606 (zero seam!).
    st.loft(
        p,
        w,
        [
            (-0.132, 0.062, 0.056, 0.002),
            (-0.102, 0.124, 0.094, 0.000),
            (-0.058, 0.156, 0.108, -0.003),
            (-0.012, 0.162, 0.110, -0.002),
            (0.036, 0.156, 0.108, 0.000),
            (0.088, 0.148, 0.104, 0.000),
            (0.142, 0.139, 0.098, 0.000),
            (0.198, 0.136, 0.097, 0.000),
            (0.254, 0.147, 0.102, 0.000),
            (0.314, 0.168, 0.110, 0.000),
            (0.376, 0.186, 0.115, 0.000),
            (0.434, 0.197, 0.116, 0.000),
            (0.484, 0.202, 0.109, 0.000),
            (0.516, 0.205, 0.099, 0.000),
            (0.542, 0.192, 0.089, 0.000),
            (0.560, 0.164, 0.080, 0.000),
            (0.578, 0.120, 0.072, 0.002),
            (0.598, 0.082, 0.064, 0.004),
            (0.606, 0.061, 0.052, 0.003),
        ],
        ANAT_ECORCHE,
        side=lat,
        front=f,
        n=72,
        sub=3,
        modifier=torso_mod,
        attrs_fn=torso_attrs,
        pow=0.94,
    )


def bare_foot(st, a, f, s, normal):
    """Smooth MoveKit bare anatomical foot seamlessly joined with distal shin/ankle (zero ledge!)."""
    lat = st.unit(np.cross(f, normal))

    def base(y, z=0.0):
        return a + f * y + normal * (z - 0.104)

    def foot_mod(x, y, z, angle):
        medial = -s * np.tanh(x / 0.025)
        arch = 0.0085 * _gauss(z, 0.055, 0.045) * np.maximum(0.0, -np.sin(angle)) * np.maximum(0.0, medial)
        toe_shift = -0.006 * s * _gauss(z, 0.165, 0.055)
        return x + toe_shift, y + arch, z

    # Smooth contoured bare foot resting cleanly on z=0.0, arching naturally up into the ankle/shin.
    st.loft(
        base(0.0),
        f,
        [
            (-0.068, 0.019, 0.013, 0.020),
            (-0.055, 0.031, 0.024, 0.026),
            (-0.024, 0.035, 0.036, 0.038),
            (0.014, 0.036, 0.042, 0.044),
            (0.058, 0.037, 0.033, 0.034),
            (0.104, 0.043, 0.024, 0.025),
            (0.148, 0.047, 0.017, 0.018),
            (0.180, 0.042, 0.013, 0.013),
            (0.198, 0.028, 0.010, 0.011),
            (0.206, 0.010, 0.005, 0.009),
        ],
        ANAT_HEAD,
        side=lat,
        front=normal,
        n=28,
        sub=3,
        pow=0.76,
        modifier=foot_mod,
    )


def build_leg(st, r, leg_info):
    """Continuous sculpted écorché thigh, knee, shin/calves/Achilles, and seamless bare foot."""
    s, h, k, a, direction = leg_info
    active = r["active_muscles"]
    normal = st.unit(r.get("soles", {}).get(s, st.Z))
    direction = st.across(normal, direction)
    u = st.unit(k - h)
    v = st.unit(a - k)
    up = -v

    pole = r.get("kneePoles", {}).get(s)
    if pole is not None:
        front = st.across(u, pole)
    else:
        front = st.across(u, st.unit(k - a) + 0.25 * direction)
        if np.dot(front, direction) < 0 and u[2] < -0.5:
            front = -front
    lat = st.unit(np.cross(u, front))
    lat2 = st.across(v, np.cross(direction, normal))
    shin_front = np.cross(lat2, v)
    if np.dot(lat2, lat) < 0:
        lat2 = -lat2
        shin_front = np.cross(lat2, v)

    # --- 1. CONTINUOUS SCULPTED THIGH (quads 3-head relief, hamstrings, adductors, IT band) ---
    # In loft(k, -u, side=lat, front=front):
    #   ang=pi/2 is front (+front), ang=-pi/2 is back (-front).
    #   s=+1 (right leg): ang=0 is OUTER/lateral (+lat), ang=pi is INNER/medial (-lat).
    #   s=-1 (left leg):  ang=pi is OUTER/lateral (-lat), ang=0 is INNER/medial (+lat).
    out_ang = 0.0 if s > 0 else pi
    in_ang = pi if s > 0 else 0.0

    def thigh_mod(x, y, z, ang):
        a_front = _ang_dist(ang, pi / 2.0)[None, :]
        a_back = _ang_dist(ang, -pi / 2.0)[None, :]
        a_out = _ang_dist(ang, out_ang)[None, :]
        a_in = _ang_dist(ang, in_ang)[None, :]
        # Signed lateral coordinate: positive = OUTER (vastus lateralis / biceps femoris), negative = INNER (VMO / adductors).
        lat_s = s * np.cos(ang)[None, :]
        fwd = np.sin(ang)[None, :]

        # Rectus femoris (central front teardrop) + Vastus lateralis (outer sweep) + VMO (inner-knee teardrop!).
        rf = 0.0155 * _band(z, 0.055, 0.425, 0.032, 0.035) * _gauss(a_front, 0.0, 0.34)
        vl = 0.0165 * _band(z, 0.075, 0.420, 0.035, 0.038) * _gauss(a_front * s, -0.78, 0.46)
        vmo = 0.0150 * _band(z, 0.035, 0.215, 0.025, 0.040) * _gauss(a_front * s, 0.68, 0.38)
        # Subtle grooves carving the 3 quad heads cleanly on ONE continuous thigh!
        q_groove_out = -0.0050 * _band(z, 0.07, 0.38, 0.03, 0.03) * _gauss(a_front * s, -0.38, 0.13)
        q_groove_in = -0.0050 * _band(z, 0.06, 0.28, 0.025, 0.035) * _gauss(a_front * s, 0.36, 0.13)
        it_groove = -0.0040 * _band(z, 0.06, 0.40, 0.03, 0.03) * _gauss(a_out, 0.0, 0.15)

        # Dual hamstrings (biceps femoris outer-back + semitendinosus inner-back) + center posterior sulcus.
        ham_bf = 0.0145 * _band(z, 0.075, 0.420, 0.035, 0.035) * _gauss(a_back * s, 0.42, 0.38)
        ham_st = 0.0140 * _band(z, 0.075, 0.420, 0.035, 0.035) * _gauss(a_back * s, -0.42, 0.38)
        ham_sulcus = -0.0055 * _band(z, 0.08, 0.39, 0.03, 0.03) * _gauss(a_back, 0.0, 0.14)

        # Adductors (full inner thigh).
        add = 0.0125 * _band(z, 0.14, 0.44, 0.045, 0.030) * _gauss(a_in, 0.0, 0.42)

        rad_disp = rf + vl + vmo + q_groove_out + q_groove_in + it_groove + ham_bf + ham_st + ham_sulcus + add
        x = x + rad_disp * np.cos(ang)[None, :]
        y = y + rad_disp * fwd
        return x, y, z

    def thigh_attrs(pts, x, y, z, ang):
        a_front = _ang_dist(ang, pi / 2.0)[None, :]
        a_back = _ang_dist(ang, -pi / 2.0)[None, :]
        a_out = _ang_dist(ang, out_ang)[None, :]
        a_in = _ang_dist(ang, in_ang)[None, :]
        fwd = np.sin(ang)[None, :]

        # Continuous anatomical thigh muscle envelopes with organic tendon fade above the knee!
        # Quads cover the FULL anterior/antero-lateral thigh (rectus femoris + vastus lateralis + VMO).
        it_strip = _gauss(a_out, 0.0, 0.16) * _band(z, 0.04, 0.40, 0.03, 0.03)
        w_quad = (
            _band(z, 0.052, 0.430, 0.026, 0.032)
            * _sstep(-0.08, 0.25, fwd + 0.25 * (s * np.cos(ang)[None, :]))
            * (1.0 - 0.85 * it_strip)
        )
        # Hamstrings cover the full posterior thigh cleanly.
        w_ham = (
            _band(z, 0.072, 0.425, 0.030, 0.032)
            * _sstep(0.05, -0.32, fwd)
            * (1.0 - 0.70 * it_strip)
        )
        # Adductors cover inner-medial thigh.
        w_add = (
            _band(z, 0.130, 0.440, 0.040, 0.028)
            * _gauss(a_in, 0.0, 0.46)
            * (1.0 - 0.75 * w_quad)
            * (1.0 - 0.70 * w_ham)
        )

        pri, sec = _eval_activation_channels(active, {"quads": w_quad, "hamstrings": w_ham, "adductors": w_add}, s)
        # Silvery tendon fade at suprapatellar knee (z < 0.055) and IT band!
        muscle_b = np.clip((w_quad + w_ham + w_add) * (1.0 - 0.82 * it_strip), 0.10, 1.0)
        groove = (
            0.55 * _band(z, 0.06, 0.38, 0.025, 0.03) * _gauss(a_front * s, -0.38, 0.11)
            + 0.55 * _band(z, 0.05, 0.28, 0.025, 0.03) * _gauss(a_front * s, 0.36, 0.11)
            + 0.45 * it_strip
            + 0.52 * _band(z, 0.08, 0.39, 0.03, 0.03) * _gauss(a_back, 0.0, 0.12)
        )
        crev = np.clip(1.0 - groove, 0.32, 1.0)

        m_attr = np.stack([pri, sec, muscle_b, crev], axis=-1)
        f_attr = np.zeros_like(m_attr)
        return m_attr, f_attr

    st.loft(
        k,
        -u,
        [
            (-0.032, 0.038, 0.038, 0.002),
            (-0.004, 0.050, 0.051, 0.005),
            (0.042, 0.054, 0.056, 0.002),
            (0.095, 0.062, 0.070, 0.003),
            (0.165, 0.072, 0.080, 0.004),
            (0.255, 0.082, 0.090, 0.003),
            (0.345, 0.086, 0.096, 0.002),
            (0.415, 0.080, 0.090, 0.000),
            (0.468, 0.064, 0.072, 0.000),
        ],
        ANAT_ECORCHE,
        n=56,
        sub=3,
        side=lat,
        front=front,
        modifier=thigh_mod,
        attrs_fn=thigh_attrs,
    )

    # Smooth anatomical knee joint + sculpted patella kneecap (pale silvery tendon).
    st.oval(k + 0.003 * front, 0.051, 0.053, 0.057, ANAT_ECORCHE, w=st.unit(-u - v), side=lat, n=26, st=12)
    st.oval(k + 0.044 * front + 0.006 * (-u), 0.023, 0.014, 0.027, ANAT_ECORCHE, w=st.unit(-u - v), side=lat, front=front, n=18, st=10)

    # --- 2. CONTINUOUS SCULPTED SHIN + SEAMLESS ANKLE (NO ledge, NO detached Achilles rod!) ---
    def shin_mod(x, y, z, ang):
        a_front = _ang_dist(ang, pi / 2.0)[None, :]
        a_back = _ang_dist(ang, -pi / 2.0)[None, :]
        fwd = np.sin(ang)[None, :]

        # Medial gastrocnemius (fuller, slightly lower) + Lateral gastrocnemius (slightly higher) + Soleus!
        g_med = 0.0175 * _band(z, 0.195, 0.405, 0.032, 0.032) * _gauss(a_back * s, -0.46, 0.40)
        g_lat = 0.0155 * _band(z, 0.215, 0.415, 0.032, 0.030) * _gauss(a_back * s, 0.46, 0.40)
        g_split = -0.0055 * _band(z, 0.21, 0.39, 0.03, 0.03) * _gauss(a_back, 0.0, 0.13)
        soleus = 0.0095 * _band(z, 0.105, 0.255, 0.032, 0.038) * _sstep(0.15, -0.25, fwd)
        # Integrated smooth Achilles tendon cord flowing flush into the heel!
        achilles = 0.0055 * _band(z, -0.045, 0.200, 0.025, 0.035) * _gauss(a_back, 0.0, 0.26)
        # Sculpted tibialis anterior on outer-front shin!
        tib_ant = 0.0095 * _band(z, 0.11, 0.39, 0.035, 0.035) * _gauss(a_front * s, -0.45, 0.36)
        # Subtle medial & lateral ankle malleoli sculpted right into the continuous shin mesh!
        mal_in = 0.0055 * _gauss(z, 0.008, 0.016) * _gauss(_ang_dist(ang, in_ang)[None, :], 0.0, 0.35)
        mal_out = 0.0055 * _gauss(z, -0.002, 0.016) * _gauss(_ang_dist(ang, out_ang)[None, :], 0.0, 0.35)

        rad_disp = g_med + g_lat + g_split + soleus + achilles + tib_ant + mal_in + mal_out
        x = x + rad_disp * np.cos(ang)[None, :]
        y = y + rad_disp * fwd
        return x, y, z

    def shin_attrs(pts, x, y, z, ang):
        a_front = _ang_dist(ang, pi / 2.0)[None, :]
        a_back = _ang_dist(ang, -pi / 2.0)[None, :]
        fwd = np.sin(ang)[None, :]

        # Gastrocnemius + soleus activation mask tapering organically into the silvery Achilles tendon!
        w_gast = _band(z, 0.195, 0.412, 0.028, 0.028) * _sstep(0.12, -0.25, fwd)
        w_sol = _band(z, 0.105, 0.240, 0.028, 0.032) * _sstep(0.05, -0.35, fwd) * (1.0 - 0.55 * _gauss(a_back, 0.0, 0.25))
        w_calf = np.clip(np.maximum(w_gast, 0.85 * w_sol), 0.0, 1.0)
        # Neutral anterior tibialis muscle strip.
        w_tib = _band(z, 0.11, 0.39, 0.03, 0.03) * _gauss(a_front * s, -0.45, 0.42)

        pri, sec = _eval_activation_channels(active, {"calves": w_calf}, s)
        # Smooth silvery tendon at ankle/Achilles (z < 0.11) and tibial crest!
        shin_crest = _gauss(a_front, 0.0, 0.15)
        muscle_b = np.clip(np.maximum(w_calf, w_tib) * (1.0 - 0.80 * shin_crest), 0.08, 1.0)
        groove = (
            0.55 * _band(z, 0.21, 0.39, 0.025, 0.025) * _gauss(a_back, 0.0, 0.12)
            + 0.35 * _band(z, 0.14, 0.38, 0.03, 0.03) * _gauss(a_front * s, -0.10, 0.12)
        )
        crev = np.clip(1.0 - groove, 0.34, 1.0)

        m_attr = np.stack([pri, sec, muscle_b, crev], axis=-1)
        f_attr = np.zeros_like(m_attr)
        return m_attr, f_attr

    # Continuous shin extending cleanly down to z=-0.068 inside the heel/foot (ZERO ankle step!).
    st.loft(
        a,
        up,
        [
            (-0.068, 0.028, 0.035, 0.006),
            (-0.038, 0.031, 0.038, 0.008),
            (-0.006, 0.030, 0.035, 0.003),
            (0.032, 0.029, 0.033, 0.000),
            (0.086, 0.030, 0.034, -0.001),
            (0.150, 0.035, 0.042, -0.003),
            (0.218, 0.043, 0.052, -0.005),
            (0.282, 0.051, 0.059, -0.006),
            (0.324, 0.053, 0.059, -0.005),
            (0.370, 0.049, 0.053, 0.000),
            (0.410, 0.048, 0.051, 0.000),
            (0.452, 0.049, 0.051, 0.000),
            (0.480, 0.041, 0.045, 0.000),
            (0.494, 0.022, 0.027, 0.000),
        ],
        ANAT_ECORCHE,
        n=48,
        sub=3,
        side=lat2,
        front=shin_front,
        modifier=shin_mod,
        attrs_fn=shin_attrs,
    )

    bare_foot(st, a, direction, s, normal)


def build_arm(st, r, arm_info):
    """Continuous sculpted shoulder-to-elbow arm (zero deltoid detachment 0°-180°!) + sculpted forearm + hand."""
    s, S, E, G, axis = arm_info
    L = r["lift"]
    active = r["active_muscles"]
    b = st.unit(E - S)
    c = st.unit(G - E)
    # The overhead extension has a two-handed grip. Projecting that inward
    # reach onto the humerus near lockout would spin the triceps around it.
    bicep = st.across(b, -r["f"] if L == "tricepsExtension" else c)
    side = np.cross(b, bicep)
    if s < 0:
        side = -side
    side = st.unit(side)
    fore = st.across(c, -b)
    lat = r.get("lat", st.X)
    f = r["f"]
    w = r["w"]

    flex = 1.0 - (np.dot(b, c) + 1.0) / 2.0

    # --- 1. CONTINUOUS SHOULDER + DELTOID CAP + BICEPS + TRICEPS (ONE watertight mesh!) ---
    # Wraps seamlessly from -0.072 (acromion/shoulder cap) through 0.0 (S), 0.14 (deltoid V),
    # 0.21 (biceps/triceps) down to 0.348 (elbow E) — NEVER detaches at ANY elevation 0°-180°!
    def uarm_mod(x, y, z, ang):
        a_bi = _ang_dist(ang, pi / 2.0)[None, :]
        a_tri = _ang_dist(ang, -pi / 2.0)[None, :]
        fwd = np.sin(ang)[None, :]
        ca = np.cos(ang)[None, :]

        # Sleek athletic deltoid cap fullness (no puffy shoulder-pad bulge above collarbone!).
        delt_bulge = 0.0050 * _band(z, -0.032, 0.135, 0.022, 0.030)
        delt_v_groove = -0.0040 * _gauss(z, 0.140, 0.015)

        # Sculpted biceps brachii swelling dynamically with elbow flexion!
        bi_peak = (0.0155 + 0.0085 * flex) * _band(z, 0.115, 0.285, 0.032, 0.032) * _gauss(a_bi, 0.0, 0.62)
        # Bicipital sulci separating biceps cleanly from triceps on both sides.
        bi_sulcus = -0.0045 * _band(z, 0.12, 0.27, 0.03, 0.03) * (_gauss(ang[None, :], 0.0, 0.16) + _gauss(_ang_dist(ang, pi)[None, :], 0.0, 0.16))

        # Sculpted horseshoe triceps (lateral head + long head) above flat triceps aponeurosis tendon!
        tri_lat = 0.0140 * _band(z, 0.105, 0.255, 0.030, 0.030) * _gauss(a_tri, 0.52, 0.42)
        tri_long = 0.0155 * _band(z, 0.085, 0.270, 0.030, 0.030) * _gauss(a_tri, -0.52, 0.42)
        tri_split = -0.0045 * _band(z, 0.11, 0.25, 0.025, 0.025) * _gauss(a_tri, 0.0, 0.14)

        rad_disp = delt_bulge + delt_v_groove + bi_peak + bi_sulcus + tri_lat + tri_long + tri_split
        x = x + rad_disp * ca
        y = y + rad_disp * fwd
        return x, y, z

    def uarm_attrs(pts, x, y, z, ang):
        # Compute each vertex's TRUE 3D outward direction relative to the shoulder joint S
        # in torso anatomical axes (s*lat, f, w) -> 100% accurate front/side/rear deltoid mapping from 0° to 180°!
        rel = pts - (S - 0.012 * s * lat)
        rlen = np.maximum(1e-6, np.linalg.norm(rel, axis=-1, keepdims=True))
        d = rel / rlen
        df = np.sum(d * f, axis=-1)          # +1 = anterior (front_delts), -1 = posterior (rear_delts)
        dl = np.sum(d * (s * lat), axis=-1)  # +1 = lateral outer crown (side_delts)
        du = np.sum(d * w, axis=-1)          # +1 = superior acromion

        # Deltoid cap envelope: wraps smoothly over shoulder dome down to deltoid tuberosity (z≈0.145),
        # excluding the hidden inner armpit crease!
        delt_env = _band(z, -0.072, 0.138, 0.015, 0.026)
        outer_cap = _sstep(-0.42, 0.18, dl + 0.55 * du + 0.35 * np.abs(df))
        # Classic deltoid inverted-V tip reaching slightly lower on the lateral side.
        side_tip = _band(z, -0.070, 0.155, 0.016, 0.024)

        w_front_d = delt_env * outer_cap * _sstep(0.12, 0.52, df)
        w_rear_d = delt_env * outer_cap * _sstep(0.12, 0.52, -df)
        w_side_d = side_tip * outer_cap * _sstep(0.50, 0.14, np.abs(df))

        # Biceps (anterior +bicep) & Triceps (posterior -bicep) cleanly below deltoid tuberosity!
        fwd = np.sin(ang)[None, :]
        a_tri = _ang_dist(ang, -pi / 2.0)[None, :]
        below_delt = _sstep(0.100, 0.145, z)
        w_bi = below_delt * (1.0 - _sstep(0.265, 0.305, z)) * _sstep(-0.05, 0.32, fwd)
        w_tri = below_delt * (1.0 - _sstep(0.245, 0.290, z)) * _sstep(0.05, -0.32, fwd)

        weights = {
            "front_delts": w_front_d,
            "side_delts": w_side_d,
            "rear_delts": w_rear_d,
            "biceps": w_bi,
            "triceps": w_tri,
        }
        pri, sec = _eval_activation_channels(active, weights, s)

        # Silvery tendon fade at elbow joint (z > 0.27) and triceps aponeurosis!
        muscle_b = np.clip(w_front_d + w_side_d + w_rear_d + w_bi + w_tri, 0.10, 1.0)
        # Subtle grooves between deltoid heads, at deltoid-bicep V-junction, and bicep/tricep sulci!
        groove = (
            0.42 * delt_env * outer_cap * (_gauss(df, 0.34, 0.10) + _gauss(df, -0.34, 0.10))
            + 0.45 * _gauss(z, 0.138, 0.014)
            + 0.45 * below_delt * (1.0 - _sstep(0.26, 0.30, z)) * (_gauss(ang[None, :], 0.0, 0.14) + _gauss(_ang_dist(ang, pi)[None, :], 0.0, 0.14))
            + 0.42 * below_delt * (1.0 - _sstep(0.24, 0.28, z)) * _gauss(a_tri, 0.0, 0.13)
        )
        crev = np.clip(1.0 - groove, 0.34, 1.0)

        m_attr = np.stack([pri, sec, muscle_b, crev], axis=-1)
        f_attr = np.zeros_like(m_attr)
        return m_attr, f_attr

    st.loft(
        S,
        b,
        [
            (-0.060, 0.020, 0.022),
            (-0.042, 0.050, 0.053),
            (-0.016, 0.066, 0.070),
            (0.018, 0.071, 0.075),
            (0.062, 0.064, 0.068),
            (0.106, 0.057, 0.061),
            (0.145, 0.052, 0.056, 0.001),
            (0.195, 0.050, 0.056 + flex * 0.004, 0.003),
            (0.245, 0.045, 0.051 + flex * 0.004, 0.003),
            (0.290, 0.038, 0.041, 0.001),
            (0.316, 0.037, 0.037),
            (0.338, 0.032, 0.032),
            (0.348, 0.020, 0.025),
        ],
        ANAT_ECORCHE,
        n=48,
        sub=3,
        side=side,
        front=bicep,
        modifier=uarm_mod,
        attrs_fn=uarm_attrs,
    )

    # Smooth anatomical elbow joint (olecranon & epicondyles).
    st.oval(E - 0.002 * bicep, 0.037, 0.039, 0.040, ANAT_ECORCHE, side=side, w=b, n=24, st=12)

    # --- 2. CONTINUOUS SCULPTED FOREARM (brachioradialis, flexors, extensors + wrist tendons) ---
    fore_side = st.unit(np.cross(c, fore))
    if np.dot(fore_side, side) < 0:
        fore_side = -fore_side

    def forearm_mod(x, y, z, ang):
        a_flex = _ang_dist(ang, pi / 2.0)[None, :]
        a_ext = _ang_dist(ang, -pi / 2.0)[None, :]
        a_brach = _ang_dist(ang, 0.35)[None, :]  # Outer-anterior brachioradialis crest!
        taper = 1.0 - 0.55 * _sstep(0.08, 0.23, z)

        brach = 0.0095 * _band(z, 0.005, 0.215, 0.024, 0.032) * _gauss(a_brach, 0.0, 0.42) * taper
        flex_b = 0.0080 * _band(z, 0.015, 0.210, 0.024, 0.032) * _gauss(a_flex, -0.35, 0.48) * taper
        ext_b = 0.0085 * _band(z, 0.010, 0.215, 0.024, 0.032) * _gauss(a_ext, 0.10, 0.52) * taper
        sulcus = -0.0035 * _band(z, 0.02, 0.20, 0.02, 0.03) * (_gauss(a_flex, 0.28, 0.14) + _gauss(a_ext, -0.55, 0.14))

        rad_disp = brach + flex_b + ext_b + sulcus
        x = x + rad_disp * np.cos(ang)[None, :]
        y = y + rad_disp * np.sin(ang)[None, :]
        return x, y, z

    def forearm_attrs(pts, x, y, z, ang):
        a_flex = _ang_dist(ang, pi / 2.0)[None, :]
        a_ext = _ang_dist(ang, -pi / 2.0)[None, :]
        # Proximal 70% muscular belly tapering organically into slender silvery wrist tendons!
        w_fa = _band(z, 0.008, 0.215, 0.022, 0.038)
        pri, sec = _eval_activation_channels(active, {"forearms": w_fa}, s)
        muscle_b = np.clip(w_fa, 0.08, 1.0)
        groove = 0.44 * _band(z, 0.02, 0.20, 0.02, 0.03) * (_gauss(a_flex, 0.28, 0.13) + _gauss(a_ext, -0.55, 0.13))
        crev = np.clip(1.0 - groove, 0.38, 1.0)
        m_attr = np.stack([pri, sec, muscle_b, crev], axis=-1)
        f_attr = np.zeros_like(m_attr)
        return m_attr, f_attr

    st.loft(
        E,
        c,
        [
            (-0.020, 0.025, 0.027),
            (0.000, 0.036, 0.037),
            (0.038, 0.043, 0.042, 0.001),
            (0.078, 0.046, 0.045, 0.002),
            (0.132, 0.040, 0.038, 0.002),
            (0.184, 0.032, 0.032),
            (0.228, 0.028, 0.026),
            (0.258, 0.030, 0.024),
            (0.284, 0.032, 0.027),
            (0.304, 0.036, 0.030),
            (0.316, 0.031, 0.025),
        ],
        ANAT_ECORCHE,
        side=fore_side,
        n=40,
        sub=3,
        front=fore,
        modifier=forearm_mod,
        attrs_fn=forearm_attrs,
    )

    # Neutral matte-gray sculpted hand (open palm or closed bar grip, matching exact rig contact).
    palm = r.get("palms", {}).get(s)
    if L in ("tricepsExtension", "squat"):
        cupped_grip(st, r["single"], axis, s, 0.091 if L == "squat" else 0.078)
    elif palm is not None:
        st.hand(G, *palm, s)
    else:
        st.fingers(G, axis, c, s)


def cupped_grip(st, center, up, side, radius):
    """One hand supporting the underside and curling around the upper disc."""
    out = side * st.X
    forward = st.across(up, st.Y)
    palm = center + (radius - 0.017) * out + 0.059 * up
    st.oval(palm, 0.042, 0.046, 0.024, st.SKIN, w=up, side=out, expo=0.8)
    for i in range(4):
        angle = (i - 1.5) * 0.25
        radial = np.cos(angle) * out + np.sin(angle) * forward
        base = center + (radius + 0.009) * radial + 0.071 * up
        st.oval(base, 0.011, 0.011, 0.022, st.SKIN, w=up, side=radial, n=16, st=10)
        st.oval(base + 0.031 * up - 0.001 * radial, 0.010, 0.010, 0.021,
                st.SKIN, w=up - 0.12 * radial, side=radial, n=16, st=10)
    st.oval(palm - 0.026 * out + 0.035 * forward, 0.014, 0.014, 0.036,
            st.SKIN, w=out - 0.35 * forward, side=up, n=18, st=12)
