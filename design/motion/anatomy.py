"""MoveKit-inspired anatomical écorché figure, muscle-activation API, and procedural fiber shaders."""

import math
from math import cos, pi, sin

import bpy
import numpy as np
from scipy.ndimage import map_coordinates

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
    Primary muscles stay clearly readable at pose 0 / cover (~0.82) and peak cleanly (~1.00) at peak_t.
    Secondary muscles stay clearly subordinate (~0.50..0.68) in a softer warm rose/salmon tone.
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

    # Smooth contraction phase factor in [0, 1], peaking cleanly at peak_t.
    dt = st.cap(t - peak_t, -1.0, 1.0)
    phase = 0.5 + 0.5 * cos(pi * dt)
    primary_intensity = 0.82 + 0.18 * phase
    secondary_intensity = 0.50 + 0.18 * phase

    active = {}
    for mid in primary:
        active[mid] = {"role": "primary", "intensity": primary_intensity, "sides": side_lookup(mid)}
    for mid in secondary:
        active[mid] = {"role": "secondary", "intensity": secondary_intensity, "sides": side_lookup(mid)}
    return active


# ---------------------------------------------------------------------------
# Procedural MoveKit Muscle-Fiber Shader System (Cycles + AgX)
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


def _smoothstep(nodes, links, val, lo, hi, to_lo=0.0, to_hi=1.0):
    n = nodes.new("ShaderNodeMapRange")
    n.clamp = True
    n.interpolation_type = "SMOOTHSTEP"
    links.new(val, n.inputs["Value"])
    n.inputs["From Min"].default_value = lo
    n.inputs["From Max"].default_value = hi
    n.inputs["To Min"].default_value = to_lo
    n.inputs["To Max"].default_value = to_hi
    return n.outputs["Result"]


def _build_muscle_material(
    name,
    fiber_freq_u=34.0,
    fiber_freq_v=2.8,
    belly_fade=1.0,
    bump_strength=0.34,
    mode="muscle",  # "muscle" | "core" | "tendon" | "head"
):
    """Build a Cycles Principled BSDF with UV-aligned muscle striations, tendon falloff, and AO crevices."""
    m = bpy.data.materials.new(name)
    m.use_nodes = True
    nt = m.node_tree
    nodes = nt.nodes
    links = nt.links
    nodes.clear()

    out = nodes.new("ShaderNodeOutputMaterial")
    bsdf = nodes.new("ShaderNodeBsdfPrincipled")
    links.new(bsdf.outputs["BSDF"], out.inputs["Surface"])

    # Ambient occlusion for crisp 3D anatomical sulcus/crevice definition.
    ao = nodes.new("ShaderNodeAmbientOcclusion")
    ao.samples = 8
    ao.inside = False
    ao.inputs["Distance"].default_value = 0.095 if mode != "head" else 0.070
    ao_pow = _math(nodes, links, "POWER", ao.outputs["AO"], 1.55 if mode != "head" else 1.25, clamp=True)
    ao_shade = _mix_float(nodes, links, ao_pow, 0.36 if mode != "head" else 0.62, 1.0)

    if mode == "head":
        # Smooth matte sculpted mid-light cool-gray mannequin head, hands, and bare feet.
        base_col = _srgb("8D939C")
        shaded = _mix_rgba(nodes, links, ao_shade, _srgb("434850"), base_col)
        links.new(shaded, bsdf.inputs["Base Color"])
        bsdf.inputs["Roughness"].default_value = 0.48
        bsdf.inputs["Metallic"].default_value = 0.02
        bsdf.inputs["Specular IOR Level"].default_value = 0.36
        bsdf.inputs["Coat Weight"].default_value = 0.04
        bsdf.inputs["Coat Roughness"].default_value = 0.38
        return m, None, None

    if mode == "core":
        # Seamless smooth underlying fascia/connective core (NO horizontal ring stripes, NO thick pinstripes).
        tex_coord = nodes.new("ShaderNodeTexCoord")
        fine = nodes.new("ShaderNodeTexNoise")
        fine.inputs["Scale"].default_value = 65.0
        fine.inputs["Detail"].default_value = 4.0
        fine.inputs["Roughness"].default_value = 0.60
        links.new(tex_coord.outputs["Object"], fine.inputs["Vector"])
        c_col = _mix_rgba(nodes, links, fine.outputs["Fac"], _srgb("70767F"), _srgb("8B919A"))
        c_ao = _mix_rgba(nodes, links, ao_shade, _srgb("383D45"), c_col)
        links.new(c_ao, bsdf.inputs["Base Color"])
        bsdf.inputs["Roughness"].default_value = 0.50
        bsdf.inputs["Metallic"].default_value = 0.02
        bsdf.inputs["Specular IOR Level"].default_value = 0.38
        bsdf.inputs["Coat Weight"].default_value = 0.05
        bsdf.inputs["Coat Roughness"].default_value = 0.36
        bump = nodes.new("ShaderNodeBump")
        bump.inputs["Strength"].default_value = 0.06
        bump.inputs["Distance"].default_value = 0.0012
        links.new(fine.outputs["Fac"], bump.inputs["Height"])
        links.new(bump.outputs["Normal"], bsdf.inputs["Normal"])
        return m, None, None

    # UV coordinates: u = across fibers [0..1], v = along fibers [0..1].
    uv = nodes.new("ShaderNodeUVMap")
    uv.uv_map = "FiberUV"
    sep = nodes.new("ShaderNodeSeparateXYZ")
    links.new(uv.outputs["UV"], sep.inputs["Vector"])

    # Longitudinal fiber striations stretched strongly along v.
    mapping = nodes.new("ShaderNodeMapping")
    mapping.vector_type = "POINT"
    mapping.inputs["Scale"].default_value = (fiber_freq_u, fiber_freq_v, 1.0)
    links.new(uv.outputs["UV"], mapping.inputs["Vector"])

    # Layered anatomical fiber bundles (stretched noise) + organic fine wave striations.
    noise_bundle = nodes.new("ShaderNodeTexNoise")
    noise_bundle.inputs["Scale"].default_value = 1.0
    noise_bundle.inputs["Detail"].default_value = 6.0
    noise_bundle.inputs["Roughness"].default_value = 0.62
    noise_bundle.inputs["Distortion"].default_value = 0.16
    links.new(mapping.outputs["Vector"], noise_bundle.inputs["Vector"])

    wave = nodes.new("ShaderNodeTexWave")
    wave.wave_type = "BANDS"
    wave.bands_direction = "X"
    wave.wave_profile = "SIN"
    wave.inputs["Scale"].default_value = 0.55
    wave.inputs["Distortion"].default_value = 3.2
    wave.inputs["Detail"].default_value = 3.0
    wave.inputs["Detail Scale"].default_value = 1.4
    links.new(mapping.outputs["Vector"], wave.inputs["Vector"])

    striation = _mix_float(nodes, links, 0.45, noise_bundle.outputs["Fac"], wave.outputs["Fac"])

    if mode == "tendon":
        # Silvery cool-gray aponeurosis / tendon / fascia (patella, Achilles, clavicles, joints).
        t_col = _mix_rgba(nodes, links, striation, _srgb("7D838C"), _srgb("9FA5AE"))
        t_ao = _mix_rgba(nodes, links, ao_shade, _srgb("3E434B"), t_col)
        links.new(t_ao, bsdf.inputs["Base Color"])
        bsdf.inputs["Roughness"].default_value = 0.46
        bsdf.inputs["Metallic"].default_value = 0.03
        bsdf.inputs["Specular IOR Level"].default_value = 0.42
        bsdf.inputs["Coat Weight"].default_value = 0.07
        bsdf.inputs["Coat Roughness"].default_value = 0.34
        bump = nodes.new("ShaderNodeBump")
        bump.inputs["Strength"].default_value = 0.10
        bump.inputs["Distance"].default_value = 0.0015
        links.new(striation, bump.inputs["Height"])
        links.new(bump.outputs["Normal"], bsdf.inputs["Normal"])
        return m, None, None

    # Organic tendon/edge fade mask in UV space (richest belly in middle, silvery tendon at origin/insertion).
    v_lo = _smoothstep(nodes, links, sep.outputs["Y"], 0.00, 0.13)
    v_hi = _smoothstep(nodes, links, sep.outputs["Y"], 1.00, 0.87)
    u_lo = _smoothstep(nodes, links, sep.outputs["X"], 0.00, 0.09)
    u_hi = _smoothstep(nodes, links, sep.outputs["X"], 1.00, 0.91)
    v_mask = _math(nodes, links, "MULTIPLY", v_lo, v_hi, clamp=True)
    u_mask = _math(nodes, links, "MULTIPLY", u_lo, u_hi, clamp=True)
    raw_belly = _math(nodes, links, "MULTIPLY", v_mask, u_mask, clamp=True)
    belly_mask = _mix_float(nodes, links, belly_fade, 1.0, raw_belly)

    # Frame-updated control nodes for per-exercise activation & contraction pulse.
    act_node = nodes.new("ShaderNodeValue")
    act_node.name = "Activation"
    act_node.outputs[0].default_value = 0.0

    role_node = nodes.new("ShaderNodeValue")
    role_node.name = "IsPrimary"
    role_node.outputs[0].default_value = 1.0

    # Neutral cool mid-gray MoveKit muscle fiber colors (rich sculptural contrast against #F2F2F0).
    neu_valley = _srgb("4A5059")
    neu_ridge = _srgb("848B94")
    neu_col = _mix_rgba(nodes, links, striation, neu_valley, neu_ridge)

    # Primary vivid anatomical coral-red / vermilion (striations & crevices preserved crisply underneath!).
    pri_valley = _srgb("6E110B")
    pri_ridge = _srgb("DB2E21")
    pri_col = _mix_rgba(nodes, links, striation, pri_valley, pri_ridge)

    # Secondary softer warm rose / salmon-red (clearly subordinate to primary!).
    sec_valley = _srgb("703430")
    sec_ridge = _srgb("C46C65")
    sec_col = _mix_rgba(nodes, links, striation, sec_valley, sec_ridge)

    # Select active palette by role (primary vs secondary).
    active_col = _mix_rgba(nodes, links, role_node.outputs[0], sec_col, pri_col)

    # Blend neutral -> active modulated by Activation * belly_mask (tendon ends stay silvery-gray!).
    eff_act = _math(nodes, links, "MULTIPLY", act_node.outputs[0], belly_mask, clamp=True)
    muscle_col = _mix_rgba(nodes, links, eff_act, neu_col, active_col)

    # Softly blend origin/insertion tips toward pale silvery tendon color for real écorché realism.
    tendon_end_col = _srgb("949AA3")
    end_fade = _math(nodes, links, "SUBTRACT", 1.0, v_mask, clamp=True)
    end_blend = _math(nodes, links, "MULTIPLY", end_fade, 0.36 * belly_fade, clamp=True)
    with_tendon = _mix_rgba(nodes, links, end_blend, muscle_col, tendon_end_col)

    # Multiply deep Ambient Occlusion crevices cleanly into final Base Color.
    crevice_tint = _mix_rgba(nodes, links, eff_act, _srgb("2B3038"), _srgb("3D0A07"))
    final_col = _mix_rgba(nodes, links, ao_shade, crevice_tint, with_tendon)
    links.new(final_col, bsdf.inputs["Base Color"])

    # Tactile sculptural clay/écorché roughness + subtle satin coat.
    rough_val = _mix_float(nodes, links, striation, 0.58, 0.44)
    links.new(rough_val, bsdf.inputs["Roughness"])
    bsdf.inputs["Metallic"].default_value = 0.02
    bsdf.inputs["Specular IOR Level"].default_value = 0.40
    bsdf.inputs["Coat Weight"].default_value = 0.06
    bsdf.inputs["Coat Roughness"].default_value = 0.36

    # 3D striation bump relief (softened slightly near tendinous ends).
    bump_h = _math(nodes, links, "MULTIPLY", striation, _mix_float(nodes, links, belly_mask, 0.40, 1.0))
    bump = nodes.new("ShaderNodeBump")
    bump.inputs["Strength"].default_value = bump_strength
    bump.inputs["Distance"].default_value = 0.0028
    links.new(bump_h, bump.inputs["Height"])
    links.new(bump.outputs["Normal"], bsdf.inputs["Normal"])

    return m, act_node, role_node


# Module-level material table populated per scene by init_materials().
ANAT_HEAD = None
ANAT_CORE = None
ANAT_TENDON = None
ANAT_NEUTRAL = None
MUSCLE_MATS = {}  # (muscle_id, side_sign) -> (material, act_node, role_node)


def init_materials():
    """Create the MoveKit écorché material set for the active Blender scene."""
    global ANAT_HEAD, ANAT_CORE, ANAT_TENDON, ANAT_NEUTRAL, MUSCLE_MATS
    ANAT_HEAD, _, _ = _build_muscle_material("AnatHead", mode="head")
    ANAT_CORE, _, _ = _build_muscle_material("AnatCore", mode="core")
    ANAT_TENDON, _, _ = _build_muscle_material("AnatTendon", fiber_freq_u=28.0, fiber_freq_v=2.2, mode="tendon")
    ANAT_NEUTRAL, _, _ = _build_muscle_material(
        "AnatNeutral", fiber_freq_u=30.0, fiber_freq_v=2.6, belly_fade=0.85, bump_strength=0.30, mode="muscle"
    )

    # Tuned fiber frequencies per anatomical group for crisp MoveKit muscle striations at 360px & 960px.
    freqs = {
        "pectorals": (34.0, 2.4, 0.92, 0.36),
        "abs": (24.0, 3.0, 0.88, 0.28),
        "obliques": (30.0, 2.6, 0.90, 0.32),
        "traps": (32.0, 2.6, 0.90, 0.32),
        "upper_back": (28.0, 2.6, 0.90, 0.32),
        "lats": (38.0, 2.4, 0.92, 0.36),
        "lower_back": (24.0, 2.8, 0.88, 0.30),
        "front_delts": (28.0, 2.4, 0.90, 0.34),
        "side_delts": (30.0, 2.4, 0.90, 0.34),
        "rear_delts": (28.0, 2.4, 0.90, 0.34),
        "biceps": (28.0, 2.4, 0.92, 0.34),
        "triceps": (28.0, 2.6, 0.92, 0.34),
        "forearms": (28.0, 2.6, 0.92, 0.30),
        "glutes": (36.0, 2.6, 0.90, 0.34),
        "quads": (34.0, 2.4, 0.94, 0.36),
        "hamstrings": (32.0, 2.4, 0.92, 0.34),
        "adductors": (26.0, 2.6, 0.90, 0.30),
        "calves": (30.0, 2.6, 0.92, 0.34),
    }
    MUSCLE_MATS = {}
    for mid in MUSCLE_IDS:
        fu, fv, bf, bs = freqs[mid]
        for s in (-1, 1):
            tag = "L" if s < 0 else "R"
            MUSCLE_MATS[(mid, s)] = _build_muscle_material(
                f"Muscle_{mid}_{tag}", fiber_freq_u=fu, fiber_freq_v=fv, belly_fade=bf, bump_strength=bs
            )


def update_activation_materials(st, lift, t):
    """Update shader activation inputs for the current pose `t` without altering mesh topology."""
    active = muscle_activation(st, lift, t)
    for (mid, s), (_mat, act_node, role_node) in MUSCLE_MATS.items():
        info = active.get(mid)
        if info is None:
            act_node.outputs[0].default_value = 0.0
            role_node.outputs[0].default_value = 1.0
            continue
        side_mode = info["sides"]
        side_ok = (
            side_mode == "both"
            or (side_mode == "right" and s > 0)
            or (side_mode == "left" and s < 0)
        )
        if not side_ok:
            act_node.outputs[0].default_value = 0.0
            role_node.outputs[0].default_value = 1.0
            continue
        act_node.outputs[0].default_value = float(info["intensity"])
        role_node.outputs[0].default_value = 1.0 if info["role"] == "primary" else 0.0


def mmat(mid, side=1):
    """Return the Blender material for anatomical muscle `mid` on side `side` (-1=left, +1=right)."""
    return MUSCLE_MATS[(mid, 1 if side >= 0 else -1)][0]


# ---------------------------------------------------------------------------
# Conformal Sculpted Muscle Geometry Primitives
# ---------------------------------------------------------------------------


def _pad_periodic(surf):
    """Pad a (R, C, 3) closed-ring loft surface along col axis for seamless cubic wrap sampling."""
    return np.concatenate([surf[:, -3:], surf, surf[:, :3]], axis=1)


def muscle_patch(
    st,
    surf,
    rows,
    cols,
    thick,
    material,
    tuck=0.003,
    uv_u=None,
    uv_v=None,
    surf_padded=None,
    ring_centers=None,
):
    """Build a thick, 3D sculpted anatomical muscle belly conforming to a lofted base surface.

    - `rows`, `cols`: (nv, nu) arrays in surface index coordinates (cols wraps periodically).
    - `thick`: (nv, nu) nonnegative outward thickness in metres; boundary tapers cleanly to `-tuck`
      so the belly tucks seamlessly into the underlying fascia core with crisp AO crevices.
    - `uv_u`, `uv_v`: optional (nv, nu) arrays in [0, 1] giving fiber coordinates (v = along fibers).
    """
    rows, cols, thick = np.broadcast_arrays(
        np.asarray(rows, dtype=float),
        np.asarray(cols, dtype=float),
        np.asarray(thick, dtype=float),
    )
    n_rows, n_cols = surf.shape[:2]
    pad = _pad_periodic(surf) if surf_padded is None else surf_padded
    centers = surf.mean(axis=1) if ring_centers is None else ring_centers

    r_clamped = np.clip(rows, 0.0, n_rows - 1.0)
    c_wrapped = np.mod(cols, float(n_cols)) + 3.0

    pts = np.stack(
        [map_coordinates(pad[..., k], [r_clamped, c_wrapped], order=3, mode="nearest") for k in range(3)],
        axis=-1,
    )
    ctr = np.stack(
        [map_coordinates(centers[:, k], [r_clamped], order=1, mode="nearest") for k in range(3)],
        axis=-1,
    )

    tu = np.gradient(pts, axis=1)
    tv = np.gradient(pts, axis=0)
    nrm = np.cross(tu, tv)
    nlen = np.linalg.norm(nrm, axis=-1, keepdims=True)
    nrm = nrm / np.maximum(1e-7, nlen)

    # Guarantee outward normal & consistent face winding for every muscle belly on both sides.
    outward = float(np.mean(np.sum(nrm * (pts - ctr), axis=-1)))
    reverse = outward < 0.0
    if reverse:
        nrm = -nrm

    nv, nu = rows.shape
    u_lin = np.linspace(0.0, 1.0, nu)[None, :] if uv_u is None else uv_u
    v_lin = np.linspace(0.0, 1.0, nv)[:, None] if uv_v is None else uv_v
    if u_lin.shape != rows.shape:
        u_lin = np.broadcast_to(u_lin, rows.shape)
    if v_lin.shape != rows.shape:
        v_lin = np.broadcast_to(v_lin, rows.shape)

    # Smooth pillow tuck: full height across the belly, dipping cleanly into -tuck at boundary.
    u_grid = np.linspace(0.0, 1.0, nu)[None, :]
    v_grid = np.linspace(0.0, 1.0, nv)[:, None]
    env = (np.sin(pi * u_grid) ** 0.56) * (np.sin(pi * v_grid) ** 0.56)
    disp = -tuck + (thick + tuck) * env

    pts_out = pts + disp[..., None] * nrm
    uvs = np.stack([u_lin, v_lin], axis=-1)
    st.mesh.rings(pts_out, material, closed=False, cyclic=False, reverse=reverse, uvs=uvs)
    return pts_out


def bezier_belly(st, p0, p1, p2, rx_fn, ry_fn, out_hint, material, nv=14, nu=14, squash=1.0):
    """Build a closed, 3D teardrop muscle belly along a quadratic Bezier arch using parallel transport.

    Singularity-free across all joint orientations (ideal for the 3 deltoid heads & trapezius bridge).
    """
    vs = np.linspace(0.0, 1.0, nv)
    centers = ((1.0 - vs) ** 2)[:, None] * p0 + (2.0 * (1.0 - vs) * vs)[:, None] * p1 + (vs ** 2)[:, None] * p2
    tangents = (2.0 * (1.0 - vs))[:, None] * (p1 - p0) + (2.0 * vs)[:, None] * (p2 - p1)
    tangents = tangents / np.maximum(1e-7, np.linalg.norm(tangents, axis=-1, keepdims=True))

    # Parallel-transport (Bishop) frame starting from out_hint at v=0 -> zero twist or gimbal flips.
    n_vecs = np.zeros((nv, 3))
    b_vecs = np.zeros((nv, 3))
    n0 = out_hint - tangents[0] * np.dot(out_hint, tangents[0])
    if np.linalg.norm(n0) < 1e-6:
        n0 = st.across(tangents[0], st.Z)
    else:
        n0 = st.unit(n0)
    n_vecs[0] = n0
    b_vecs[0] = np.cross(tangents[0], n0)
    for i in range(1, nv):
        ti = tangents[i]
        ni = n_vecs[i - 1] - ti * np.dot(n_vecs[i - 1], ti)
        nlen = np.linalg.norm(ni)
        ni = ni / nlen if nlen > 1e-6 else st.across(ti, n_vecs[0])
        n_vecs[i] = ni
        b_vecs[i] = np.cross(ti, ni)

    ang = np.linspace(0.0, 2.0 * pi, nu, endpoint=False)
    ca = np.cos(ang)
    sa = np.sin(ang)
    if squash != 1.0:
        ca = np.sign(ca) * (np.abs(ca) ** squash)
        sa = np.sign(sa) * (np.abs(sa) ** squash)

    rx = np.array([rx_fn(v) for v in vs])[:, None]
    ry = np.array([ry_fn(v) for v in vs])[:, None]
    pts = (
        centers[:, None, :]
        + (rx * ca)[..., None] * b_vecs[:, None, :]
        + (ry * sa)[..., None] * n_vecs[:, None, :]
    )

    u_coord = np.broadcast_to(np.linspace(0.0, 1.0, nu, endpoint=False)[None, :], (nv, nu))
    v_coord = np.broadcast_to(vs[:, None], (nv, nu))
    uvs = np.stack([u_coord, v_coord], axis=-1)
    st.mesh.rings(pts, material, closed=True, cyclic=True, reverse=True, uvs=uvs)
    return pts


# ---------------------------------------------------------------------------
# Anatomical Body Builders: Head, Torso, Legs, Bare Feet, Arms, Hands
# ---------------------------------------------------------------------------


def build_head(st, r):
    """Sculpted neutral mannequin head + anatomical neck (sternocleidomastoid & cervical taper)."""
    p = r["hip"]
    fw = r["f"]
    up = r["w"]
    f = r["hf"]
    w = r["hw"]
    lat = r.get("hlat", r.get("lat", st.X))
    base = r.get("headBase", p + 0.619 * up + 0.025 * fw)

    a = p + 0.525 * up + 0.002 * fw
    b = base + 0.088 * w

    def neck_mod(x, y, z, ang):
        front = np.maximum(0.0, np.sin(ang))
        back = np.maximum(0.0, -np.sin(ang))
        t_z = np.clip(z / 0.19, 0.0, 1.0)
        scm_x = 0.014 + 0.036 * t_z
        scm = 0.0065 * np.exp(-st.square((np.abs(x) - scm_x) / 0.015)) * np.sin(pi * t_z) ** 0.7
        throat_hollow = -0.005 * np.exp(-st.square(x / 0.015)) * np.exp(-st.square((z - 0.045) / 0.035))
        nape = -0.004 * np.exp(-st.square(x / 0.018)) * np.sin(pi * t_z)
        y = y + front * (scm + throat_hollow) + back * nape
        return x, y, z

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
        ANAT_CORE,
        side=lat,
        front=f,
        n=32,
        sub=2,
        modifier=neck_mod,
    )

    # Smooth MoveKit mannequin head with sculpted brow, nose bridge, cheekbones, jaw, and ears.
    def face_mod(x, y, z, ang):
        mask = np.maximum(0.0, np.sin(ang)) ** 5
        brow = 0.0048 * np.exp(-st.square(x / 0.048)) * np.exp(-st.square((z - 0.136) / 0.013))
        ridge = 0.0125 * np.exp(-st.square(x / 0.015)) * np.exp(-st.square((z - 0.107) / 0.032))
        nose = 0.0135 * np.exp(-st.square(x / 0.014)) * np.exp(-st.square((z - 0.087) / 0.012))
        cheek = 0.0040 * np.exp(-st.square((np.abs(x) - 0.040) / 0.022)) * np.exp(-st.square((z - 0.092) / 0.018))
        eye = 0.0055 * np.exp(-st.square((np.abs(x) - 0.033) / 0.021)) * np.exp(-st.square((z - 0.121) / 0.012))
        chin = 0.0042 * np.exp(-st.square(x / 0.020)) * np.exp(-st.square((z - 0.038) / 0.015))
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
    """Full anatomical écorché torso & pelvis with sculpted muscle bellies and smooth fascia core."""
    p, f, w = r["hip"], r["f"], r["w"]
    lat = r.get("lat", st.X)
    lift = r["lift"]

    def torso_mod(x, y, z, a):
        front = np.maximum(0.0, np.sin(a))
        back = np.maximum(0.0, -np.sin(a))
        sternum = -0.006 * np.exp(-st.square(x / 0.022)) * np.exp(-st.square((z - 0.45) / 0.09))
        linea = -0.004 * np.exp(-st.square(x / 0.016)) * np.exp(-st.square((z - 0.22) / 0.14))
        spine_furrow = 0.018 * np.exp(-st.square(x / 0.026)) * np.exp(-st.square((z - 0.31) / 0.24))
        arch = 0.024 * np.exp(-st.square((z - 0.22) / 0.115)) if lift == "bench" else 0.0
        y = y + front * (sternum + linea) + back * spine_furrow + arch
        return x, y, z

    # Unified smooth fascia core (NO horizontal ring stripes!) — all anatomical contours come from 3D bellies!
    torso_core = st.loft(
        p,
        w,
        [
            (-0.014, 0.140, 0.100),
            (0.035, 0.152, 0.105),
            (0.088, 0.145, 0.103),
            (0.142, 0.136, 0.096),
            (0.198, 0.132, 0.094),
            (0.252, 0.142, 0.098),
            (0.312, 0.163, 0.106),
            (0.374, 0.182, 0.111),
            (0.432, 0.192, 0.112),
            (0.482, 0.196, 0.105),
            (0.514, 0.200, 0.095),
            (0.540, 0.190, 0.087),
            (0.558, 0.164, 0.079),
            (0.576, 0.122, 0.071),
            (0.598, 0.082, 0.063, 0.004),
            (0.606, 0.061, 0.052, 0.003),
        ],
        ANAT_CORE,
        side=lat,
        front=f,
        n=56,
        sub=3,
        modifier=torso_mod,
        pow=0.94,
    )
    pad = _pad_periodic(torso_core)
    ctrs = torso_core.mean(axis=1)

    # Subtle clavicles (collarbones) bridging suprasternal notch to each acromion.
    for s in (-1, 1):
        c0 = p + 0.548 * w + 0.070 * f + 0.015 * s * lat
        c1 = p + 0.559 * w + 0.060 * f + 0.105 * s * lat
        c2 = p + 0.552 * w + 0.016 * f + 0.180 * s * lat
        bezier_belly(
            st,
            c0,
            c1,
            c2,
            lambda v: 0.0090 * (0.75 + 0.25 * sin(pi * v)),
            lambda v: 0.0070 * (0.75 + 0.25 * sin(pi * v)),
            f + 0.35 * w,
            ANAT_TENDON,
            nv=9,
            nu=10,
        )

    # loft(n=56): col 0 = +lat (right), col 14 = +f (front), col 28 = -lat (left), col 42 = -f (back).
    def mirror_col(col_r, s):
        return col_r if s > 0 else (28.0 - col_r)

    for s in (-1, 1):
        # 1. PECTORALS — broad, full heroic pectoralis major sweeping from sternum/clavicle into front delt!
        v_p = np.linspace(0.0, 1.0, 16)[:, None]  # 0=sternum/clavicle, 1=humeral insertion
        u_p = np.linspace(0.0, 1.0, 14)[None, :]  # 0=inferior border, 1=clavicular border
        # Full chest coverage: rows 19.2..33.0 at sternum (z=0.34..0.54) converging cleanly into anterior shoulder (25.5..31.5).
        r_pec = 26.2 + 2.3 * v_p + (13.8 - 7.8 * v_p) * (u_p - 0.5) - 0.9 * (1.0 - u_p) * np.sin(pi * v_p)
        c_pec = 13.70 - 12.6 * v_p - 1.4 * (u_p - 0.5) * (1.0 - v_p)
        t_pec = 0.025 * (0.68 + 0.32 * np.sin(pi * np.clip(u_p * 1.12, 0.0, 1.0))) * (0.72 + 0.28 * np.sin(pi * v_p))
        muscle_patch(
            st,
            torso_core,
            r_pec,
            mirror_col(c_pec, s),
            t_pec,
            mmat("pectorals", s),
            tuck=0.004,
            surf_padded=pad,
            ring_centers=ctrs,
        )

        # 2. RECTUS ABDOMINIS (4 sculpted segments per side — crisp 6-pack + tapered lower pyramid).
        ab_bands = [
            (15.6, 19.2, 13.55, 10.2, 0.0125),  # Upper segment
            (11.8, 15.2, 13.55, 10.2, 0.0135),  # Upper-mid segment
            (8.0, 11.4, 13.55, 10.4, 0.0130),   # Lower-mid segment
            (2.8, 7.6, 13.60, 11.0, 0.0115),    # Tapered lower pyramid
        ]
        v_a = np.linspace(0.0, 1.0, 9)[:, None]
        u_a = np.linspace(0.0, 1.0, 9)[None, :]
        for idx, (r0, r1, c_in, c_out, pk) in enumerate(ab_bands):
            taper = (1.0 - 0.44 * (1.0 - v_a)) if idx == 3 else (0.86 + 0.14 * np.sin(pi * v_a))
            r_ab = r0 + (r1 - r0) * v_a + 0.25 * (1.0 - u_a)
            c_ab = c_in - (c_in - c_out) * taper * u_a
            t_ab = np.full_like(r_ab, pk)
            muscle_patch(
                st,
                torso_core,
                r_ab,
                mirror_col(c_ab, s),
                t_ab,
                mmat("abs", s),
                tuck=0.003,
                surf_padded=pad,
                ring_centers=ctrs,
            )

        # 3. OBLIQUES & SERRATUS — lateral torso wall & ribcage (diagonal fiber sweep).
        v_o = np.linspace(0.0, 1.0, 15)[:, None]  # 0=lower ribs (postero-lat), 1=iliac/anterior
        u_o = np.linspace(0.0, 1.0, 13)[None, :]  # 0=inferior/iliac, 1=superior/serratus
        r_ob = 4.2 + 16.8 * u_o - 2.2 * v_o + 1.8 * u_o * (1.0 - v_o)
        c_ob = 0.2 + 10.2 * v_o - 1.2 * u_o * (1.0 - v_o)
        serr = 0.0024 * np.sin(3.0 * pi * u_o) ** 2 * np.clip((u_o - 0.45) * 2.0, 0.0, 1.0)
        t_ob = 0.0125 + 0.0032 * np.exp(-st.square((u_o - 0.25) / 0.28)) + serr
        muscle_patch(
            st,
            torso_core,
            r_ob,
            mirror_col(c_ob, s),
            t_ob,
            mmat("obliques", s),
            tuck=0.003,
            surf_padded=pad,
            ring_centers=ctrs,
        )

        # 4. TRAPEZIUS — narrow medial diamond on mid/lower back so upper_back & lats stay 100% unobstructed!
        v_tr = np.linspace(0.0, 1.0, 15)[:, None]  # 0=spine/neck midline, 1=outer trap border
        u_tr = np.linspace(0.0, 1.0, 15)[None, :]  # 0=lower thoracic apex, 1=upper neck
        # Broad across upper neck/shoulders (u>0.65), narrow clean medial V down mid-back (u<0.65).
        upper_flare = 6.2 * np.exp(-st.square((u_tr - 0.78) / 0.22))
        lat_reach = 1.6 + 3.4 * np.sin(pi * np.clip(u_tr, 0.0, 1.0)) ** 0.7 + upper_flare
        r_tr = 17.5 + 24.5 * u_tr - 2.2 * v_tr * (1.0 - 0.70 * u_tr)
        c_tr = 42.25 + lat_reach * v_tr
        t_tr = 0.0145 * (0.65 + 0.35 * np.sin(pi * u_tr))
        muscle_patch(
            st,
            torso_core,
            r_tr,
            mirror_col(c_tr, s),
            t_tr,
            mmat("traps", s),
            tuck=0.003,
            surf_padded=pad,
            ring_centers=ctrs,
        )
        # Sculpted upper trapezius neck-to-acromion slope (visible from front AND rear!).
        t0 = p + 0.618 * w - 0.022 * f + 0.044 * s * lat
        t1 = p + 0.585 * w - 0.026 * f + 0.112 * s * lat
        t2 = p + 0.542 * w - 0.012 * f + 0.180 * s * lat
        bezier_belly(
            st,
            t0,
            t1,
            t2,
            lambda v: 0.024 * (0.45 + 0.55 * sin(pi * v) ** 0.65),
            lambda v: 0.018 * (0.40 + 0.60 * sin(pi * v) ** 0.65),
            w - 0.4 * f,
            mmat("traps", s),
            nv=11,
            nu=12,
        )

        # 5. UPPER BACK (infraspinatus, teres major/minor, rhomboids — fills scapular zone cleanly beside traps).
        v_ub = np.linspace(0.0, 1.0, 13)[:, None]  # 0=medial scapula border, 1=posterior shoulder
        u_ub = np.linspace(0.0, 1.0, 12)[None, :]  # 0=teres major (lower), 1=infraspinatus (upper)
        r_ub = 21.8 + 9.6 * u_ub + 2.0 * v_ub
        c_ub = 45.2 + 10.6 * v_ub - 0.8 * u_ub
        t_ub = 0.0190 * (0.72 + 0.28 * np.sin(pi * u_ub))
        muscle_patch(
            st,
            torso_core,
            r_ub,
            mirror_col(c_ub, s),
            t_ub,
            mmat("upper_back", s),
            tuck=0.0035,
            surf_padded=pad,
            ring_centers=ctrs,
        )

        # 6. LATISSIMUS DORSI — broad, dramatic MoveKit V-taper wings meeting upper_back & wrapping into axilla!
        v_la = np.linspace(0.0, 1.0, 16)[:, None]  # 0=thoracolumbar/lower thoracic origin, 1=axilla insertion
        u_la = np.linspace(0.0, 1.0, 14)[None, :]  # 0=inferior-lateral wing edge, 1=superior-medial edge
        r_la = 9.8 + 12.2 * v_la + 10.2 * u_la * (1.0 - 0.30 * v_la) + 3.0 * v_la * (1.0 - u_la)
        c_la = 43.3 + 14.6 * v_la + 2.2 * (1.0 - u_la) * (1.0 - 0.4 * v_la)
        t_la = 0.0215 * (0.72 + 0.28 * np.exp(-st.square((v_la - 0.62) / 0.34)))
        muscle_patch(
            st,
            torso_core,
            r_la,
            mirror_col(c_la, s),
            t_la,
            mmat("lats", s),
            tuck=0.004,
            surf_padded=pad,
            ring_centers=ctrs,
        )

        # 7. LOWER BACK (erector spinae — paired tapered columns flanking lumbar spine).
        v_lb = np.linspace(0.0, 1.0, 13)[:, None]  # 0=sacrum, 1=lower thoracic
        u_lb = np.linspace(0.0, 1.0, 10)[None, :]  # 0=medial (spine), 1=lateral
        sp_lb = 0.55 + 0.45 * np.sin(pi * v_lb) ** 0.7
        r_lb = 3.5 + 14.5 * v_lb
        c_lb = 42.60 + 4.4 * sp_lb * u_lb
        t_lb = 0.0155 * (0.68 + 0.32 * np.sin(pi * v_lb))
        muscle_patch(
            st,
            torso_core,
            r_lb,
            mirror_col(c_lb, s),
            t_lb,
            mmat("lower_back", s),
            tuck=0.003,
            surf_padded=pad,
            ring_centers=ctrs,
        )

    # Slimmer anatomical pelvis core so sculpted glutes define the entire posterior hip silhouette cleanly!
    pelvis = st.loft(
        p,
        w,
        [
            (-0.125, 0.062, 0.056, 0.004),
            (-0.092, 0.122, 0.088, 0.004),
            (-0.046, 0.150, 0.098, 0.004),
            (-0.004, 0.156, 0.100, 0.004),
            (0.032, 0.152, 0.102, 0.002),
            (0.056, 0.142, 0.100, 0.001),
        ],
        ANAT_CORE,
        side=lat,
        front=f,
        n=44,
        sub=3,
        pow=0.90,
    )
    ppad = _pad_periodic(pelvis)
    pctrs = pelvis.mean(axis=1)

    # 8. GLUTES (gluteus maximus + gluteus medius — full sculpted rounded bellies with clean cleft).
    for s in (-1, 1):
        v_g = np.linspace(0.0, 1.0, 16)[:, None]  # 0=sacrum/midline, 1=greater trochanter/lateral
        u_g = np.linspace(0.0, 1.0, 15)[None, :]  # 0=inferior gluteal fold, 1=iliac crest (glute med)
        r_g = 1.2 + 13.4 * u_g + 1.2 * v_g * (0.55 - u_g)
        c_g = 33.15 + 13.4 * v_g - 1.1 * (1.0 - u_g) * v_g
        col_g = c_g if s > 0 else (22.0 - c_g)
        t_g = 0.030 * (0.72 + 0.28 * np.exp(-st.square((u_g - 0.44) / 0.34)))
        muscle_patch(
            st,
            pelvis,
            r_g,
            col_g,
            t_g,
            mmat("glutes", s),
            tuck=0.0032,
            surf_padded=ppad,
            ring_centers=pctrs,
        )


def bare_foot(st, a, f, s, normal):
    """Smooth MoveKit anatomical bare foot resting cleanly on z=0 (ankle at height 0.104 m)."""
    lat = st.unit(np.cross(f, normal))

    def base(y, z=0.0):
        return a + f * y + normal * (z - 0.104)

    def foot_mod(x, y, z, angle):
        medial = -s * np.tanh(x / 0.025)
        arch = 0.009 * np.exp(-st.square((z - 0.055) / 0.045)) * np.maximum(0.0, -np.sin(angle)) * np.maximum(0.0, medial)
        toe_shift = -0.006 * s * np.exp(-st.square((z - 0.165) / 0.055))
        return x + toe_shift, y + arch, z

    st.loft(
        base(0.0),
        f,
        [
            (-0.068, 0.018, 0.012, 0.020),
            (-0.056, 0.030, 0.022, 0.023),
            (-0.026, 0.035, 0.032, 0.032),
            (0.012, 0.036, 0.038, 0.038),
            (0.056, 0.037, 0.032, 0.033),
            (0.102, 0.043, 0.024, 0.025),
            (0.146, 0.047, 0.017, 0.018),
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
    # Smooth seamless ankle transition tapering inside shin_core (no collar/step!).
    st.loft(
        a,
        normal,
        [
            (-0.072, 0.033, 0.043, 0.010),
            (-0.046, 0.033, 0.041, 0.012),
            (-0.012, 0.031, 0.034, 0.003),
            (0.022, 0.028, 0.029, 0.000),
        ],
        ANAT_CORE,
        side=lat,
        front=f,
        n=24,
        sub=2,
    )
    for side_m, dz in ((-1, 0.005), (1, -0.004)):
        st.oval(
            a + side_m * s * 0.027 * lat + dz * normal - 0.004 * f,
            0.0085,
            0.010,
            0.011,
            ANAT_CORE,
            w=normal,
            side=lat,
            front=f,
            n=14,
            st=8,
        )


def build_leg(st, r, leg_info):
    """Full anatomical écorché leg with spindle-shaped quads, hamstrings, adductors, calves, tibialis, & bare foot."""
    s, h, k, a, direction = leg_info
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

    # Smooth unified thigh fascia core (NO horizontal ring stripes!).
    thigh_core = st.loft(
        k,
        -u,
        [
            (-0.032, 0.036, 0.036, 0.002),
            (-0.004, 0.048, 0.049, 0.004),
            (0.042, 0.052, 0.054, 0.002),
            (0.095, 0.059, 0.066, 0.003),
            (0.165, 0.068, 0.075, 0.004),
            (0.255, 0.076, 0.084, 0.003),
            (0.345, 0.081, 0.091, 0.002),
            (0.415, 0.075, 0.086, 0.000),
            (0.465, 0.058, 0.066, 0.000),
        ],
        ANAT_CORE,
        n=36,
        sub=3,
        side=lat,
        front=front,
    )
    tpad = _pad_periodic(thigh_core)
    tctrs = thigh_core.mean(axis=1)

    def tcol(c_right):
        return c_right if s > 0 else (18.0 - c_right)

    # Sculpted lateral IT band strip (smooth tendon ribbon along outer thigh).
    v_it = np.linspace(0.0, 1.0, 12)[:, None]
    u_it = np.linspace(0.0, 1.0, 7)[None, :]
    r_it = 21.5 - 17.5 * v_it
    c_it = -1.2 + 2.4 * u_it * (0.7 + 0.3 * np.sin(pi * v_it))
    muscle_patch(st, thigh_core, r_it, tcol(c_it), np.full_like(r_it, 0.0055), ANAT_TENDON, tuck=0.002, surf_padded=tpad, ring_centers=tctrs)

    # QUADS (3 tapered anatomical spindle heads: rectus femoris, vastus lateralis, VMO!).
    v_q = np.linspace(0.0, 1.0, 16)[:, None]
    u_q = np.linspace(0.0, 1.0, 11)[None, :]
    sp_q = 0.28 + 0.72 * (np.sin(pi * v_q) ** 0.65)

    # Rectus femoris — central spindle teardrop running cleanly to suprapatellar tendon.
    r_rf = 23.0 - 18.2 * v_q
    c_rf = 9.0 + 4.4 * sp_q * (u_q - 0.5)
    t_rf = 0.020 * (0.58 + 0.42 * np.sin(pi * v_q))
    muscle_patch(st, thigh_core, r_rf, tcol(c_rf), t_rf, mmat("quads", s), tuck=0.0035, surf_padded=tpad, ring_centers=tctrs)

    # Vastus lateralis — broad sweeping outer-front quad belly.
    r_vl = 22.0 - 16.8 * v_q
    c_vl = 4.5 + 7.2 * sp_q * (u_q - 0.5) - 0.5 * v_q
    t_vl = 0.019 * (0.56 + 0.44 * np.sin(pi * v_q))
    muscle_patch(st, thigh_core, r_vl, tcol(c_vl), t_vl, mmat("quads", s), tuck=0.0035, surf_padded=tpad, ring_centers=tctrs)

    # Vastus medialis oblique (VMO) — iconic teardrop bulge just above inner knee!
    v_vm = np.linspace(0.0, 1.0, 14)[:, None]
    u_vm = np.linspace(0.0, 1.0, 10)[None, :]
    sp_vm = 0.25 + 0.75 * (np.sin(pi * v_vm) ** 0.65)
    r_vm = 16.5 - 12.7 * v_vm
    c_vm = 12.8 + 5.2 * sp_vm * (u_vm - 0.5)
    t_vm = 0.0185 * (0.50 + 0.50 * np.exp(-st.square((v_vm - 0.66) / 0.28)))
    muscle_patch(st, thigh_core, r_vm, tcol(c_vm), t_vm, mmat("quads", s), tuck=0.0035, surf_padded=tpad, ring_centers=tctrs)

    # HAMSTRINGS (2 tapered posterior spindles: biceps femoris laterally + semitendinosus medially).
    v_h = np.linspace(0.0, 1.0, 15)[:, None]
    u_h = np.linspace(0.0, 1.0, 10)[None, :]
    sp_h = 0.28 + 0.72 * (np.sin(pi * v_h) ** 0.65)

    r_bf = 22.6 - 17.4 * v_h
    c_bf = 30.6 + 6.4 * sp_h * (u_h - 0.5)
    t_bf = 0.018 * (0.60 + 0.40 * np.sin(pi * v_h))
    muscle_patch(st, thigh_core, r_bf, tcol(c_bf), t_bf, mmat("hamstrings", s), tuck=0.0035, surf_padded=tpad, ring_centers=tctrs)

    r_st = 22.6 - 17.2 * v_h
    c_st = 23.8 + 6.4 * sp_h * (u_h - 0.5)
    t_st = 0.0175 * (0.60 + 0.40 * np.sin(pi * v_h))
    muscle_patch(st, thigh_core, r_st, tcol(c_st), t_st, mmat("hamstrings", s), tuck=0.0035, surf_padded=tpad, ring_centers=tctrs)

    # ADDUCTORS — inner thigh tapered belly filling medial thigh cleanly.
    v_ad = np.linspace(0.0, 1.0, 13)[:, None]
    u_ad = np.linspace(0.0, 1.0, 10)[None, :]
    sp_ad = 0.30 + 0.70 * (np.sin(pi * v_ad) ** 0.65)
    r_ad = 23.2 - 14.5 * v_ad
    c_ad = 18.0 + 7.2 * sp_ad * (u_ad - 0.5) * (1.0 - 0.25 * v_ad)
    t_ad = 0.0165 * (0.85 - 0.35 * v_ad)
    muscle_patch(st, thigh_core, r_ad, tcol(c_ad), t_ad, mmat("adductors", s), tuck=0.003, surf_padded=tpad, ring_centers=tctrs)

    # Sculpted anatomical knee joint + patella kneecap.
    st.oval(k + 0.003 * front, 0.050, 0.052, 0.056, ANAT_CORE, w=st.unit(-u - v), side=lat, n=26, st=12)
    st.oval(k + 0.043 * front + 0.006 * (-u), 0.023, 0.014, 0.027, ANAT_TENDON, w=st.unit(-u - v), side=lat, front=front, n=18, st=10)

    # Lower leg core (smooth unified ANAT_CORE — zero horizontal sock lines!).
    shin_core = st.loft(
        a,
        up,
        [
            (-0.026, 0.030, 0.031),
            (0.022, 0.031, 0.033),
            (0.082, 0.030, 0.033),
            (0.146, 0.033, 0.040, -0.003),
            (0.214, 0.041, 0.049, -0.005),
            (0.278, 0.049, 0.056, -0.006),
            (0.320, 0.051, 0.056, -0.005),
            (0.366, 0.048, 0.052),
            (0.404, 0.047, 0.051),
            (0.448, 0.048, 0.050),
            (0.478, 0.040, 0.044),
            (0.492, 0.022, 0.026),
        ],
        ANAT_CORE,
        n=36,
        sub=3,
        side=lat2,
        front=shin_front,
    )
    spad = _pad_periodic(shin_core)
    sctrs = shin_core.mean(axis=1)

    # Tibialis anterior (sculpted neutral outer-front shin muscle spindle for MoveKit écorché realism!).
    v_ta = np.linspace(0.0, 1.0, 13)[:, None]
    u_ta = np.linspace(0.0, 1.0, 9)[None, :]
    sp_ta = 0.28 + 0.72 * (np.sin(pi * v_ta) ** 0.65)
    r_ta = 25.0 - 17.5 * v_ta
    c_ta = 4.6 + 6.4 * sp_ta * (u_ta - 0.5)
    t_ta = 0.0115 * (0.55 + 0.45 * np.sin(pi * v_ta))
    muscle_patch(st, shin_core, r_ta, tcol(c_ta), t_ta, ANAT_NEUTRAL, tuck=0.0025, surf_padded=spad, ring_centers=sctrs)

    # CALVES — sculpted teardrop medial & lateral gastrocnemius heads + soleus tapering into Achilles!
    v_c = np.linspace(0.0, 1.0, 15)[:, None]
    u_c = np.linspace(0.0, 1.0, 10)[None, :]
    sp_c = 0.28 + 0.72 * (np.sin(pi * v_c) ** 0.62)

    # Medial gastrocnemius (slightly fuller & lower — iconic MoveKit calf diamond!).
    r_gm = 24.0 - 13.0 * v_c
    c_gm = 23.6 + 6.8 * sp_c * (u_c - 0.5)
    t_gm = 0.0195 * (0.58 + 0.42 * np.sin(pi * v_c))
    muscle_patch(st, shin_core, r_gm, tcol(c_gm), t_gm, mmat("calves", s), tuck=0.0035, surf_padded=spad, ring_centers=sctrs)

    # Lateral gastrocnemius (slightly higher than medial head).
    r_gl = 24.8 - 12.2 * v_c
    c_gl = 30.6 + 6.6 * sp_c * (u_c - 0.5)
    t_gl = 0.0180 * (0.58 + 0.42 * np.sin(pi * v_c))
    muscle_patch(st, shin_core, r_gl, tcol(c_gl), t_gl, mmat("calves", s), tuck=0.0035, surf_padded=spad, ring_centers=sctrs)

    # Lower soleus belly peeking cleanly below gastrocnemius down toward ankle.
    v_so = np.linspace(0.0, 1.0, 12)[:, None]
    u_so = np.linspace(0.0, 1.0, 10)[None, :]
    sp_so = 0.35 + 0.65 * (np.sin(pi * v_so) ** 0.65)
    r_so = 15.2 - 9.5 * v_so
    c_so = 27.0 + 11.2 * sp_so * (u_so - 0.5) * (1.0 - 0.30 * v_so)
    t_so = 0.0105 * (1.0 - 0.45 * v_so)
    muscle_patch(st, shin_core, r_so, tcol(c_so), t_so, mmat("calves", s), tuck=0.0025, surf_padded=spad, ring_centers=sctrs)

    # Subtle integrated Achilles tendon cord flowing flush into the heel (no detached rod!).
    ach0 = a + 0.19 * up - 0.035 * shin_front
    ach1 = a + 0.095 * up - 0.031 * shin_front
    ach2 = a + 0.002 * up - 0.032 * shin_front
    bezier_belly(
        st,
        ach0,
        ach1,
        ach2,
        lambda v: 0.0085 * (1.0 - 0.25 * v),
        lambda v: 0.0065 * (1.0 - 0.20 * v),
        -shin_front,
        ANAT_TENDON,
        nv=9,
        nu=10,
    )

    bare_foot(st, a, direction, s, normal)


def build_arm(st, r, arm_info):
    """Full anatomical écorché arm: cohesive 3-head deltoid, spindle biceps/triceps, forearms, neutral hand."""
    s, S, E, G, axis = arm_info
    L = r["lift"]
    b = st.unit(E - S)
    c = st.unit(G - E)
    bicep = st.across(b, c)
    side = np.cross(b, bicep)
    if s < 0:
        side = -side
    side = st.unit(side)
    fore = st.across(c, -b)
    lat = r.get("lat", st.X)
    f = r["f"]
    w = r["w"]

    # Compact inner shoulder joint core tucked inside the 3 deltoid heads (never pokes out overhead!).
    st.oval(
        S - 0.010 * s * lat,
        0.056,
        0.058,
        0.060,
        ANAT_CORE,
        w=w,
        side=lat,
        front=f,
        n=26,
        st=14,
    )

    # 3 SCULPTED COHESIVE DELTOID HEADS (front_delts, side_delts, rear_delts).
    # Midpoint arches directly around S + 0.055*b so deltoids wrap seamlessly in BOTH standing & overhead poses!
    ins_base = S + 0.148 * b
    lat_out = st.across(b, s * lat + 0.15 * w)
    ins = ins_base + 0.015 * lat_out

    # Front (anterior) deltoid: bridges directly from outer pectoral/clavicle down to deltoid tuberosity.
    f0 = S - 0.024 * s * lat + 0.052 * f + 0.034 * w
    f_hint = st.unit(0.76 * f + 0.56 * s * lat + 0.22 * w)
    f1 = S + 0.052 * b + 0.058 * f_hint
    bezier_belly(
        st,
        f0,
        f1,
        ins + 0.009 * st.across(b, f),
        lambda v: 0.044 * (0.30 + 0.70 * sin(pi * v) ** 0.58),
        lambda v: 0.029 * (0.30 + 0.70 * sin(pi * v) ** 0.58),
        f_hint,
        mmat("front_delts", s),
        nv=14,
        nu=14,
    )

    # Side (lateral) deltoid: broad athletic crown over outer shoulder.
    s0 = S + 0.004 * s * lat + 0.002 * f + 0.050 * w
    s_hint = st.unit(0.88 * s * lat + 0.36 * w)
    s1 = S + 0.052 * b + 0.062 * s_hint
    bezier_belly(
        st,
        s0,
        s1,
        ins,
        lambda v: 0.048 * (0.32 + 0.68 * sin(pi * v) ** 0.56),
        lambda v: 0.031 * (0.32 + 0.68 * sin(pi * v) ** 0.56),
        s_hint,
        mmat("side_delts", s),
        nv=14,
        nu=14,
    )

    # Rear (posterior) deltoid: bridges cleanly from scapular spine over back of shoulder.
    r0 = S - 0.024 * s * lat - 0.050 * f + 0.032 * w
    r_hint = st.unit(-0.76 * f + 0.56 * s * lat + 0.22 * w)
    r1 = S + 0.052 * b + 0.056 * r_hint
    bezier_belly(
        st,
        r0,
        r1,
        ins - 0.009 * st.across(b, f),
        lambda v: 0.044 * (0.30 + 0.70 * sin(pi * v) ** 0.58),
        lambda v: 0.028 * (0.30 + 0.70 * sin(pi * v) ** 0.58),
        r_hint,
        mmat("rear_delts", s),
        nv=14,
        nu=14,
    )

    # Smooth unified upper arm core (NO horizontal ring stripes!).
    flex = 1.0 - (np.dot(b, c) + 1.0) / 2.0
    uarm = st.loft(
        S,
        b,
        [
            (0.030, 0.050, 0.054),
            (0.095, 0.049, 0.052),
            (0.145, 0.048, 0.052, 0.001),
            (0.195, 0.047, 0.053 + flex * 0.004, 0.003),
            (0.245, 0.043, 0.049 + flex * 0.004, 0.003),
            (0.290, 0.037, 0.040, 0.001),
            (0.316, 0.036, 0.036),
            (0.338, 0.032, 0.032),
            (0.350, 0.021, 0.026),
        ],
        ANAT_CORE,
        n=32,
        sub=3,
        side=side,
        front=bicep,
    )
    upad = _pad_periodic(uarm)
    uctrs = uarm.mean(axis=1)

    # BICEPS — sculpted anatomical spindle swelling dynamically with elbow flexion!
    v_bi = np.linspace(0.0, 1.0, 15)[:, None]
    u_bi = np.linspace(0.0, 1.0, 12)[None, :]
    sp_bi = 0.28 + 0.72 * (np.sin(pi * v_bi) ** 0.65)
    r_bi = 3.8 + 13.0 * v_bi
    c_bi = 8.0 + 11.4 * sp_bi * (u_bi - 0.5)
    peak_bi = (0.0185 + 0.0085 * flex) * (0.58 + 0.42 * np.sin(pi * v_bi))
    muscle_patch(st, uarm, r_bi, c_bi, peak_bi, mmat("biceps", s), tuck=0.0035, surf_padded=upad, ring_centers=uctrs)

    # TRICEPS — horseshoe posterior upper arm (spindle lateral head + long head above olecranon tendon).
    v_tr = np.linspace(0.0, 1.0, 15)[:, None]
    u_tr = np.linspace(0.0, 1.0, 10)[None, :]
    sp_tr = 0.28 + 0.72 * (np.sin(pi * v_tr) ** 0.65)

    r_tl = 4.2 + 11.2 * v_tr
    c_tl = 27.6 + 6.8 * sp_tr * (u_tr - 0.5)
    t_tl = 0.0175 * (0.58 + 0.42 * np.sin(pi * v_tr))
    muscle_patch(st, uarm, r_tl, c_tl, t_tl, mmat("triceps", s), tuck=0.0035, surf_padded=upad, ring_centers=uctrs)

    r_tlong = 2.8 + 13.0 * v_tr
    c_tlong = 20.6 + 6.8 * sp_tr * (u_tr - 0.5)
    t_tlong = 0.0190 * (0.60 + 0.40 * np.sin(pi * v_tr))
    muscle_patch(st, uarm, r_tlong, c_tlong, t_tlong, mmat("triceps", s), tuck=0.0035, surf_padded=upad, ring_centers=uctrs)

    # Anatomical elbow joint.
    st.oval(E - 0.002 * bicep, 0.037, 0.039, 0.040, ANAT_CORE, side=side, w=b, n=24, st=12)

    # Forearm core (smooth unified ANAT_CORE — zero horizontal glove/wristband lines!).
    fore_side = st.unit(np.cross(c, fore))
    if np.dot(fore_side, side) < 0:
        fore_side = -fore_side

    farm = st.loft(
        E,
        c,
        [
            (-0.020, 0.025, 0.027),
            (0.000, 0.036, 0.037),
            (0.038, 0.041, 0.040, 0.001),
            (0.078, 0.043, 0.042, 0.002),
            (0.132, 0.038, 0.036, 0.002),
            (0.184, 0.031, 0.031),
            (0.228, 0.027, 0.025),
            (0.258, 0.029, 0.024),
            (0.284, 0.032, 0.027),
            (0.304, 0.036, 0.030),
            (0.316, 0.031, 0.025),
        ],
        ANAT_CORE,
        side=fore_side,
        n=28,
        sub=3,
        front=fore,
    )
    fpad = _pad_periodic(farm)
    fctrs = farm.mean(axis=1)

    # FOREARMS — tapered brachioradialis/extensor & flexor spindles on proximal 68% of forearm!
    v_fa = np.linspace(0.0, 1.0, 14)[:, None]
    u_fa = np.linspace(0.0, 1.0, 11)[None, :]
    sp_fa = 0.25 + 0.75 * (np.sin(pi * v_fa) ** 0.65)

    r_ff = 3.0 + 16.5 * v_fa
    c_ff = 7.4 + 12.2 * sp_fa * (u_fa - 0.5) * (1.0 - 0.25 * v_fa)
    t_ff = 0.0115 * (1.0 - 0.45 * v_fa) * (0.58 + 0.42 * np.sin(pi * v_fa))
    muscle_patch(st, farm, r_ff, c_ff, t_ff, mmat("forearms", s), tuck=0.0025, surf_padded=fpad, ring_centers=fctrs)

    r_fe = 2.4 + 17.0 * v_fa
    c_fe = 21.4 + 12.4 * sp_fa * (u_fa - 0.5) * (1.0 - 0.25 * v_fa)
    t_fe = 0.0125 * (1.0 - 0.45 * v_fa) * (0.58 + 0.42 * np.sin(pi * v_fa))
    muscle_patch(st, farm, r_fe, c_fe, t_fe, mmat("forearms", s), tuck=0.0025, surf_padded=fpad, ring_centers=fctrs)

    # Neutral matte-gray sculpted hand (open palm or closed bar grip, matching exact rig contact).
    palm = r.get("palms", {}).get(s)
    if palm is not None:
        st.hand(G, *palm, s)
    else:
        st.fingers(G, axis, c, L, s)
