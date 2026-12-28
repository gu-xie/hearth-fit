"""Core exercise rigs in the Blue Steel studio.

All 11 scenes set muscle="Core" for the anterior abdominal/oblique highlight
while carrying explicit group ("push", "pull", or "legs") matching Swift.
The shared timeline supplies the side and the direction of each stroke.
"""

from math import acos, asin, atan2, cos, degrees, pi, sin, sqrt

from studio import V, X, Y, Z, cap, ik, mix, rad, rotate_pair, unit

SIDES = (-1, 1)
UPPER, FORE = 0.325, 0.321
THIGH, SHIN = 0.451, 0.453
HAND = 0.027
BAR_HEIGHT = 2.35


def _move(group, radius, angles, phase, cues, shots, primary, secondary=(), peak_t=1.0, sides=None):
    entry = {
        "group": group,
        "muscle": "Core",
        "primary": tuple(primary),
        "secondary": tuple(secondary),
        "peak_t": peak_t,
        "radius": radius,
        "angles": list(angles),
        "phase": list(phase),
        "cues": list(cues),
        "shots": list(shots),
    }
    if sides is not None:
        entry["sides"] = sides
    return entry


MOVES = {
    "crunch": _move(
        "pull",
        0.68,
        ("Side", "Angled"),
        ("Curl", "Lower"),
        (
            "Curl your shoulders up without pulling your neck.",
            "Lower your upper back smoothly to the floor.",
        ),
        [
            (64, 22, V(0, 0.02, 0.30), 2.16),
            (-48, 30, V(0, 0.06, 0.28), 2.10),
        ],
        primary=("abs",),
        secondary=("obliques",),
        peak_t=1.0,
    ),
    "bicycleCrunch": _move(
        "legs",
        0.76,
        ("Angled", "Overhead"),
        ("Twist", "Return"),
        (
            "Bring one elbow toward the opposite knee.",
            "Return to center with control, then switch sides.",
        ),
        [
            (54, 26, V(0, 0.12, 0.31), 2.34),
            (-18, 58, V(0, 0.16, 0.26), 2.52),
        ],
        primary=("abs", "obliques"),
        secondary=("quads",),
        peak_t=1.0,
    ),
    "deadBug": _move(
        "pull",
        0.78,
        ("Side", "Angled"),
        ("Extend", "Return"),
        (
            "Lower opposite arm and leg with your low back flat.",
            "Return to tabletop, then switch sides.",
        ),
        [
            (66, 22, V(0, -0.02, 0.36), 2.78),
            (-44, 28, V(0, -0.02, 0.36), 2.66),
        ],
        primary=("abs",),
        secondary=("obliques", "quads", "front_delts"),
        peak_t=1.0,
    ),
    "lyingLegRaise": _move(
        "legs",
        0.82,
        ("Side", "Angled"),
        ("Lift", "Lower"),
        (
            "Lift both straight legs up over your hips.",
            "Lower slowly without arching your lower back.",
        ),
        [
            (66, 20, V(0, 0.04, 0.48), 2.68),
            (-42, 24, V(0, 0.04, 0.48), 2.62),
        ],
        primary=("abs",),
        secondary=("quads", "obliques"),
        peak_t=1.0,
    ),
    "vUp": _move(
        "legs",
        0.86,
        ("Side", "Angled"),
        ("Fold", "Extend"),
        (
            "Lift your chest and straight legs together into a V.",
            "Lower arms and legs smoothly back to a hover.",
        ),
        [
            (66, 19, V(0, -0.04, 0.48), 2.98),
            (-44, 24, V(0, -0.04, 0.46), 2.90),
        ],
        primary=("abs",),
        secondary=("obliques", "quads"),
        peak_t=1.0,
    ),
    "russianTwist": _move(
        "pull",
        0.66,
        ("Front", "Angled"),
        ("Twist right", "Twist left"),
        (
            "Rotate your rib cage smoothly to one side.",
            "Turn across to the other side while keeping hips steady.",
        ),
        [
            (20, 20, V(0, 0.12, 0.39), 2.08),
            (-54, 24, V(0, 0.12, 0.39), 2.14),
        ],
        primary=("obliques", "abs"),
        secondary=("quads",),
        peak_t=1.0,
    ),
    "plankShoulderTap": _move(
        "push",
        0.78,
        ("Front", "Angled"),
        ("Tap", "Return"),
        (
            "Tap the opposite shoulder while keeping your hips level.",
            "Set your hand down softly, then switch sides.",
        ),
        [
            (-18, 18, V(0, 0.06, 0.34), 2.02),
            (56, 16, V(0, 0.04, 0.36), 2.24),
        ],
        primary=("abs", "obliques"),
        secondary=("front_delts", "triceps", "glutes"),
        peak_t=1.0,
    ),
    "sidePlankDip": _move(
        "push",
        0.80,
        ("Front", "Angled"),
        ("Lower", "Lift"),
        (
            "Dip your bottom hip smoothly toward the floor.",
            "Drive your hip up into a straight line. Switch sides.",
        ),
        [
            (14, 15, V(-0.02, 0.06, 0.36), 2.40),
            (-46, 22, V(-0.02, 0.06, 0.36), 2.44),
        ],
        primary=("obliques",),
        secondary=("abs", "glutes", "side_delts"),
        peak_t=0.0,
        sides={"obliques": "left", "abs": "both", "glutes": "left", "side_delts": "left"},
    ),
    "mountainClimber": _move(
        "legs",
        0.78,
        ("Side", "Angled"),
        ("Drive", "Extend"),
        (
            "Drive one knee forward under your chest.",
            "Return to plank with hips steady, then switch legs.",
        ),
        [
            (74, 13, V(0, -0.02, 0.38), 2.26),
            (34, 22, V(0, -0.02, 0.38), 2.20),
        ],
        primary=("abs", "obliques"),
        secondary=("quads", "front_delts", "glutes"),
        peak_t=1.0,
    ),
    "hangingKneeRaise": _move(
        "pull",
        0.68,
        ("Side", "Angled"),
        ("Lift", "Lower"),
        (
            "Curl your knees up toward your chest without swinging.",
            "Lower your legs slowly back to a steady hang.",
        ),
        [
            (56, 9, V(0, 0.08, 1.24), 3.52),
            (-38, 11, V(0, 0.08, 1.24), 3.50),
        ],
        primary=("abs",),
        secondary=("obliques", "quads", "forearms", "lats"),
        peak_t=1.0,
    ),
    "bandPallofPress": _move(
        "push",
        0.78,
        ("Front", "Angled"),
        ("Press", "Return"),
        (
            "Press straight forward and resist turning toward the anchor.",
            "Bring your hands back to your chest under control.",
        ),
        [
            (24, 13, V(0.30, 0.18, 0.94), 2.88),
            (-52, 16, V(0.28, 0.20, 0.94), 2.88),
        ],
        primary=("obliques", "abs"),
        secondary=("front_delts", "triceps", "glutes"),
        peak_t=1.0,
    ),
}


def _sweep(t):
    """Flatten mid-rep velocity so wide arcs stay comfortably under 45 mm/step."""
    position = acos(cap(1 - 2 * t, -1, 1)) / pi
    ramp = 0.06
    edge = min(position, 1 - position)
    distance = edge**2 / (2 * ramp) if edge < ramp else edge - ramp / 2
    distance /= 1 - ramp
    return distance if position <= 0.5 else 1 - distance


def _frame(hip, f, w, hf=None, hw=None, lat=None, hlat=None):
    r = {
        "hip": hip,
        "f": f,
        "w": w,
        "hf": f if hf is None else hf,
        "hw": w if hw is None else hw,
        "arms": [],
        "legs": [],
        "soles": {},
        "palms": {},
        "kneePoles": {},
    }
    if lat is not None:
        r["lat"] = lat
    if hlat is not None:
        r["hlat"] = hlat
    return r


def _shoulder(r, s, reach=0.012, rise=0.0):
    lat = r.get("lat", X)
    return r["hip"] + s * 0.195 * lat + (0.528 + rise) * r["w"] + reach * r["f"]


def _supine_leg(r, s, hip_socket, phi_deg, knee_bend_deg, toe_point_deg=12.0):
    """Forward kinematics for a supine leg.

    phi_deg=0 lies flat along +Y; phi_deg=90 points straight up (+Z).
    knee_bend_deg=0 is straight; 90 bends shin toward +Y (tabletop).
    """
    phi = rad(phi_deg)
    psi = rad(phi_deg - knee_bend_deg)
    thigh_dir = cos(phi) * Y + sin(phi) * Z
    shin_dir = cos(psi) * Y + sin(psi) * Z
    knee = hip_socket + THIGH * thigh_dir
    ankle = knee + SHIN * shin_dir
    knee_front = -sin(phi) * Y + cos(phi) * Z
    neutral_toe = -sin(psi) * Y + cos(psi) * Z
    neutral_sole = -cos(psi) * Y - sin(psi) * Z
    pf = rad(toe_point_deg)
    toe = cos(pf) * neutral_toe - sin(pf) * neutral_sole
    sole = sin(pf) * neutral_toe + cos(pf) * neutral_sole
    r["legs"].append((s, hip_socket, knee, ankle, toe))
    r["soles"][s] = sole
    r["kneePoles"][s] = knee_front


def _crunch(t):
    hip = V(0, 0.10, 0.140 + 0.022 * t)
    tilt = -90.0 + 38.0 * t
    f, w = rotate_pair(Y, Z, -tilt)
    hf, hw = rotate_pair(f, w, -(4.0 + 9.0 * t))
    r = _frame(hip, f, w, hf, hw)
    head_base = hip + 0.619 * w + 0.025 * f
    for s in SIDES:
        h = hip + 0.10 * s * X
        a = V(s * 0.16, 0.66, 0.104)
        k = ik(h, a, THIGH, SHIN, Z + 0.06 * s * X)
        r["legs"].append((s, h, k, a, unit(Y + 0.10 * s * X)))
        r["soles"][s] = Z
        r["kneePoles"][s] = Z + 0.25 * Y

        S = _shoulder(r, s)
        G = head_base + 0.088 * hw + 0.116 * s * X + 0.012 * hf
        E = ik(S, G, UPPER, FORE, s * X - 0.12 * f + 0.10 * w)
        r["arms"].append((s, S, E, G, hw))
        r["palms"][s] = (hw, -s * X)
    return r


def _bicycle_crunch(t, side, returning):
    u = _sweep(t)
    hip = V(0, 0.04, 0.150 + 0.012 * u)
    tilt = -74.0 + 22.0 * u
    f0, w = rotate_pair(Y, Z, -tilt)
    twist = u + (0.045 if returning else -0.025) * sin(pi * u)
    yaw = side * 34.0 * twist
    f, lat = rotate_pair(f0, X, yaw)
    f_h, hlat = rotate_pair(f0, X, side * 24.0 * twist)
    hf, hw = rotate_pair(f_h, w, -(12.0 + 6.0 * u))
    r = _frame(hip, f, w, hf, hw, lat=lat, hlat=hlat)
    head_base = hip + 0.619 * w + 0.025 * f
    for s in SIDES:
        # Blend hip socket gently toward torso lat so thighs stay centered in shorts.
        h = hip + 0.10 * s * unit(mix(X, lat, 0.30))
        if s == side:
            _supine_leg(r, s, h, 84.0 + 30.0 * u, 88.0 + 20.0 * u, toe_point_deg=18.0)
        else:
            _supine_leg(r, s, h, 84.0 - 76.0 * u, 88.0 - 82.0 * u, toe_point_deg=18.0 + 2.0 * u)

        S = _shoulder(r, s)
        G = head_base + 0.088 * hw + 0.116 * s * hlat + 0.014 * hf
        pole = s * lat + 0.10 * f
        if s != side:
            # Follow the opposite thigh across the midline without pulling on the neck.
            pole = mix(pole, -0.42 * s * lat + 0.91 * f - 0.33 * w, twist)
        E = ik(S, G, UPPER, FORE, pole)
        r["arms"].append((s, S, E, G, hw))
        r["palms"][s] = (hw, -s * hlat)
    return r


def _dead_bug(t, side, returning):
    u = _sweep(t)
    hip = V(0, 0.04, 0.146)
    f, w = rotate_pair(Y, Z, 90.0)
    hf, hw = rotate_pair(f, w, -5.0)
    r = _frame(hip, f, w, hf, hw)
    for s in SIDES:
        h = hip + 0.10 * s * X
        if s == side:
            _supine_leg(r, s, h, 90.0, 90.0, toe_point_deg=8.0)
        else:
            _supine_leg(r, s, h, 90.0 - 83.0 * u, 90.0 - 86.0 * u, toe_point_deg=8.0 + 8.0 * u)

        S = _shoulder(r, s)
        active = u + (0.03 if returning else -0.03) * sin(pi * u) if s == side else 0.0
        arm_ang = rad(90.0 - 89.0 * active)
        upper_dir = unit(-cos(arm_ang) * Y + sin(arm_ang) * Z + 0.04 * s * X)
        fore_ang = arm_ang + rad(5.0)
        fore_dir = unit(-cos(fore_ang) * Y + sin(fore_ang) * Z - 0.02 * s * X)
        E = S + UPPER * upper_dir
        G = E + FORE * fore_dir
        r["arms"].append((s, S, E, G, fore_dir))
        r["palms"][s] = (fore_dir, -s * X)
    return r


def _lying_leg_raise(t):
    u = _sweep(t)
    hip = V(0, -0.04, 0.136)
    f, w = rotate_pair(Y, Z, 90.0)
    hf, hw = rotate_pair(f, w, -4.0)
    r = _frame(hip, f, w, hf, hw)
    phi = 7.5 + 79.5 * u
    for s in SIDES:
        h = hip + 0.10 * s * X
        _supine_leg(r, s, h, phi, 4.0, toe_point_deg=20.0)

        S = _shoulder(r, s)
        dx_e = 0.072
        dz_e = S[2] - 0.056
        dy_e = sqrt(UPPER**2 - dx_e**2 - dz_e**2)
        E = V(S[0] + s * dx_e, S[1] + dy_e, 0.056)
        dx_g = 0.012
        dz_g = 0.056 - 0.036
        dy_g = sqrt(FORE**2 - dx_g**2 - dz_g**2)
        G = V(E[0] + s * dx_g, E[1] + dy_g, 0.036)
        r["arms"].append((s, S, E, G, X))
        r["palms"][s] = (Y, -Z)
    return r


def _v_up(t):
    u = _sweep(t)
    hip = V(0, 0.0, 0.142 + 0.022 * u)
    tilt = -83.5 + 45.5 * u
    f, w = rotate_pair(Y, Z, -tilt)
    hf, hw = rotate_pair(f, w, -(7.0 + 10.0 * u))
    r = _frame(hip, f, w, hf, hw)
    phi = 9.5 + 44.5 * u
    # Sweep arms smoothly from low hollow-body overhead hover (15 deg above -Y)
    # forward beside the lifted shins (140 deg from -Y) with constant soft bend.
    arm_ang = rad(15.0 + 125.0 * u)
    bend = rad(9.0)
    for s in SIDES:
        h = hip + 0.10 * s * X
        _supine_leg(r, s, h, phi, 4.5, toe_point_deg=20.0)

        S = _shoulder(r, s)
        u_ang = arm_ang - 0.5 * bend
        f_ang = arm_ang + 0.5 * bend
        upper_dir = unit(-cos(u_ang) * Y + sin(u_ang) * Z + 0.05 * s * X)
        fore_dir = unit(-cos(f_ang) * Y + sin(f_ang) * Z - 0.03 * s * X)
        E = S + UPPER * upper_dir
        G = E + FORE * fore_dir
        r["arms"].append((s, S, E, G, fore_dir))
        r["palms"][s] = (fore_dir, -s * X)
    return r


def _russian_twist(t):
    hip = V(0, 0.0, 0.174)
    f0, w = rotate_pair(Y, Z, 46.0)
    # Antisymmetric twist profile: 100% reversible 1->0 with smoothed mid-rep velocity
    # while showing a clear rotated silhouette at cover pose 32 (t ≈ 0.643).
    twist = sin(pi * (_sweep(t) - 0.5))
    yaw = 36.0 * twist
    f, lat = rotate_pair(f0, X, yaw)
    f_h, hlat = rotate_pair(f0, X, 0.65 * yaw)
    hf, hw = rotate_pair(f_h, w, -26.0)
    r = _frame(hip, f, w, hf, hw, lat=lat, hlat=hlat)

    hand_yaw = 56.0 * twist
    hf_hand, hlat_hand = rotate_pair(f0, X, hand_yaw)
    clasp = hip + 0.27 * w + 0.37 * hf_hand
    toe_dir, sole_dir = rotate_pair(Y, Z, 30.0)
    for s in SIDES:
        h = hip + 0.10 * s * unit(mix(X, lat, 0.25))
        a = V(s * 0.148, 0.61, 0.128)
        k = ik(h, a, THIGH, SHIN, Z + 0.05 * s * X)
        r["legs"].append((s, h, k, a, unit(toe_dir + 0.08 * s * X)))
        r["soles"][s] = sole_dir
        r["kneePoles"][s] = Z + 0.30 * Y

        S = _shoulder(r, s)
        G = clasp + s * 0.025 * hlat_hand
        E = ik(S, G, UPPER, FORE, 0.78 * s * lat - 0.85 * w - 0.22 * f)
        r["arms"].append((s, S, E, G, hf_hand))
        r["palms"][s] = (hf_hand, -s * hlat_hand)
    return r


def _plank_frame(height=0.656, ankle_y=-0.782, ankle_z=0.222, reach=0.014):
    length = 0.90
    d = length + 0.528
    a = asin((height - ankle_z) / sqrt(d**2 + reach**2)) + atan2(reach, d)
    w = cos(a) * Y + sin(a) * Z
    f = sin(a) * Y - cos(a) * Z
    hip = V(0, ankle_y, ankle_z) + length * w
    return hip, f, w


def _plank_shoulder_tap(t, side, returning):
    reach = 0.014
    hip, f, w = _plank_frame(height=0.662, ankle_y=-0.782, ankle_z=0.226, reach=reach)
    # Shift the shoulders toward the supporting hand before reaching across.
    w, lat = rotate_pair(w, X, -side * 5.0 * sin(pi * 0.5 * t))
    r = _frame(hip, f, w, lat=lat)
    forefoot = (unit(0.044 * Y - Z), unit(Y + 0.044 * Z))
    opposite = _shoulder(r, -side, reach)
    for s in SIDES:
        h = hip + 0.10 * s * X
        a = V(s * 0.175, -0.782, 0.226)
        k = ik(h, a, THIGH, SHIN, f)
        r["legs"].append((s, h, k, a, forefoot[0]))
        r["soles"][s] = forefoot[1]
        r["kneePoles"][s] = f

        S = _shoulder(r, s, reach)
        G0 = V(s * 0.195, 0.484, HAND)
        if s != side:
            G = G0
            E = ik(S, G, UPPER, FORE, 0.45 * s * X - Y)
            r["palms"][s] = (unit(Y + 0.10 * s * X), -Z)
        else:
            out = s * X
            G1 = opposite + 0.118 * f + 0.018 * out - 0.018 * w
            arc = (0.032 if returning else 0.045) * Y + 0.055 * out
            G = mix(G0, G1, t) + sin(pi * t) * arc
            pole = mix(0.45 * out - Y, 0.95 * out - 0.55 * Y + 0.45 * f, t)
            E = ik(S, G, UPPER, FORE, pole)
            along = unit(mix(Y + 0.10 * out, -out + 0.35 * w, t))
            facing = unit(mix(-Z, -f + 0.12 * out, t) - 0.90 * sin(pi * t) * out)
            r["palms"][s] = (along, facing)
        r["arms"].append((s, S, E, G, X))
    return r


def _side_plank_dip(t):
    # Pivot cleanly around the grounded bottom ankle so both stacked legs remain
    # razor-straight throughout the dip and the top line aligns straight with the elbow.
    a_L = V(0.76, 0.0, 0.084)
    leg_len = 0.898
    leg_deg = 15.5 - 11.5 * t
    leg_a = rad(leg_deg)
    leg_w = -cos(leg_a) * X + sin(leg_a) * Z
    leg_lat = sin(leg_a) * X + cos(leg_a) * Z
    hip = a_L + leg_len * leg_w + 0.10 * leg_lat

    # Anchor the supporting left elbow directly beneath the starting left shoulder,
    # with the forearm angled slightly toward +X so the forearm plank reads clearly on Front view.
    a0 = rad(15.5)
    w0 = -cos(a0) * X + sin(a0) * Z
    lat0 = sin(a0) * X + cos(a0) * Z
    hip0 = a_L + leg_len * w0 + 0.10 * lat0
    S_L0 = hip0 + 0.528 * w0 + 0.012 * Y - 0.195 * lat0
    E_L = V(S_L0[0], S_L0[1], 0.049)
    fore_dir = unit(0.78 * Y + 0.62 * X - 0.046 * Z)
    G_L = E_L + FORE * fore_dir

    # Solve exact torso lateral-flexion angle so ||S_L - E_L|| == UPPER with E_L fixed.
    lo, hi = rad(5.0), rad(58.0)
    for _ in range(32):
        mid = 0.5 * (lo + hi)
        wm = -cos(mid) * X + sin(mid) * Z
        lm = sin(mid) * X + cos(mid) * Z
        sm = hip + 0.528 * wm + 0.012 * Y - 0.195 * lm
        if (sm[0] - E_L[0]) ** 2 + (sm[2] - E_L[2]) ** 2 < UPPER**2:
            lo = mid
        else:
            hi = mid
    torso_a = 0.5 * (lo + hi)
    w = -cos(torso_a) * X + sin(torso_a) * Z
    f = Y
    lat = sin(torso_a) * X + cos(torso_a) * Z

    # Keep head smoothly neutral along the cervical/thoracic spine.
    head_a = torso_a - rad(3.0 * t)
    hw = -cos(head_a) * X + sin(head_a) * Z
    hf = Y
    hlat = sin(head_a) * X + cos(head_a) * Z
    r = _frame(hip, f, w, hf, hw, lat=lat, hlat=hlat)

    # Stacked feet: left outer edge planted on floor, right foot stacked cleanly on top.
    ankles = {-1: a_L, 1: a_L + 0.125 * leg_lat + 0.014 * Y}
    for s in SIDES:
        h = hip + 0.10 * s * leg_lat
        a = ankles[s]
        k = ik(h, a, THIGH, SHIN, Y)
        r["legs"].append((s, h, k, a, Y))
        r["soles"][s] = unit(k - a)
        r["kneePoles"][s] = Y

        S = _shoulder(r, s)
        if s < 0:
            r["arms"].append((s, S, E_L, G_L, fore_dir))
            r["palms"][s] = (unit(0.78 * Y + 0.62 * X), -Z)
        else:
            G_R = hip + 0.178 * lat + 0.08 * w + 0.02 * f
            E_R = ik(S, G_R, UPPER, FORE, lat - 0.18 * f)
            r["arms"].append((s, S, E_R, G_R, -w))
            r["palms"][s] = (-w, -lat)
    return r


def _mountain_climber(t, side, returning):
    reach = 0.014
    # Straight-arm athletic high plank: shoulders stacked over wrists with minimal pike
    # so the trail leg stays crisp and the driving knee sweeps cleanly above the floor.
    ankle_y, ankle_z = -0.810, 0.226
    hip_z = 0.545
    dz_leg = hip_z - ankle_z
    dx_leg = 0.045
    dy_leg = sqrt(0.900**2 - dz_leg**2 - dx_leg**2)
    hip = V(0, ankle_y + dy_leg, hip_z)
    dz_torso = 0.665 - hip_z
    a = asin(dz_torso / sqrt(0.528**2 + reach**2)) + atan2(reach, 0.528)
    w = cos(a) * Y + sin(a) * Z
    f = sin(a) * Y - cos(a) * Z
    r = _frame(hip, f, w)
    shoulder_y = hip[1] + 0.528 * w[1] + reach * f[1]
    for s in SIDES:
        h = hip + 0.10 * s * X
        # Both legs use exactly the same knee and foot orientation in plank.
        u = _sweep(t) if s == side else 0.0
        a0 = V(s * 0.145, ankle_y, ankle_z)
        k0 = ik(h, a0, THIGH, SHIN, f)
        v1 = k0 - h
        v2 = a0 - k0
        th0 = atan2(v1[1], -v1[2])
        sh0 = atan2(v2[1], -v2[2])
        # Thigh drives powerfully forward under chest; shin tucks up early
        # so both knee and toe stay well clear of the floor throughout.
        th = mix(th0, rad(74.0), u) + rad(10.0) * sin(pi * u) ** 2
        sh = mix(sh0, rad(-78.0), u) - rad(33.0 if returning else 35.0) * sin(pi * u)
        dx1 = mix(v1[0], s * 0.025, u)
        dx2 = mix(v2[0], s * 0.006, u)
        r1 = sqrt(THIGH**2 - dx1**2)
        r2 = sqrt(SHIN**2 - dx2**2)
        k = h + V(dx1, r1 * sin(th), -r1 * cos(th))
        a = k + V(dx2, r2 * sin(sh), -r2 * cos(sh))
        # Point toes gently back off the floor immediately upon lift-off.
        foot_a = rad(2.5 - 30.0 * u - 18.0 * sin(pi * u))
        toe = unit(sin(foot_a) * Y - cos(foot_a) * Z)
        sole = unit(cos(foot_a) * Y + sin(foot_a) * Z)
        r["legs"].append((s, h, k, a, toe))
        r["soles"][s] = sole
        r["kneePoles"][s] = unit(cos(th) * Y + sin(th) * Z)

        S = _shoulder(r, s, reach)
        G = V(s * 0.205, shoulder_y - 0.018, HAND)
        E = ik(S, G, UPPER, FORE, 0.45 * s * X - Y)
        r["arms"].append((s, S, E, G, X))
        r["palms"][s] = (unit(Y + 0.10 * s * X), -Z)
    return r


def _hanging_knee_raise(t, returning):
    u = _sweep(t)
    # Start the knee bend before the hips roll up. Keep both hands fixed
    # and limit the backward lean so the knees can finish near the chest.
    tuck = u * u * (3 - 2 * u)
    shoulder_line = V(0, -0.015 - 0.018 * tuck, BAR_HEIGHT - 0.634 + 0.012 * tuck)
    tilt = -1.0 - 7.0 * tuck
    f, w = rotate_pair(Y, Z, -tilt)
    hf, hw = rotate_pair(f, w, -(2.0 + 7.0 * u))
    hip = shoulder_line - 0.528 * w - 0.012 * f
    r = _frame(hip, f, w, hf, hw)

    th = rad(3.0 + 145.0 * u)
    sh = rad(-11.0 + 21.0 * u - (22 if returning else 27) * sin(pi * u))
    thigh_dir = sin(th) * Y - cos(th) * Z
    shin_dir = sin(sh) * Y - cos(sh) * Z
    knee_pole = cos(th) * Y + sin(th) * Z
    toe, sole = rotate_pair(Y, Z, degrees(sh) - 22.0)
    for s in SIDES:
        S = shoulder_line + 0.195 * s * X
        G = V(0.28 * s, 0.0, BAR_HEIGHT)
        E = ik(S, G, UPPER, FORE, 0.42 * s * X - Y)
        r["arms"].append((s, S, E, G, X))

        h = hip + 0.10 * s * X
        k = h + THIGH * thigh_dir
        a = k + SHIN * shin_dir
        r["legs"].append((s, h, k, a, toe))
        r["soles"][s] = sole
        r["kneePoles"][s] = knee_pole
    return r


def _band_pallof_press(t):
    hip = V(0, 0.0, 0.955)
    f, w = rotate_pair(Y, Z, -4.0)
    hf, hw = rotate_pair(Y, Z, -1.0)
    r = _frame(hip, f, w, hf, hw)
    mid = V(0.0, 0.22 + 0.44 * t, 1.35)
    r["handle"] = mid
    for s in SIDES:
        direction = unit(Y * cos(rad(10.0)) + s * X * sin(rad(10.0)))
        h = hip + 0.10 * s * X
        a = V(s * 0.215, 0.0, 0.104)
        k = ik(h, a, THIGH, SHIN, direction)
        r["legs"].append((s, h, k, a, direction))
        r["soles"][s] = Z
        r["kneePoles"][s] = direction

        S = _shoulder(r, s)
        G = mid + s * 0.048 * X
        E = ik(S, G, UPPER, FORE, 0.65 * s * X - 0.85 * Z - 0.20 * Y)
        r["arms"].append((s, S, E, G, X))
    return r


def pose(st, lift, t, side=1, returning=False):
    if lift == "hangingKneeRaise":
        return _hanging_knee_raise(t, returning)
    alternating = {
        "bicycleCrunch": _bicycle_crunch,
        "deadBug": _dead_bug,
        "plankShoulderTap": _plank_shoulder_tap,
        "mountainClimber": _mountain_climber,
    }
    if lift in alternating:
        return alternating[lift](t, side, returning)
    builders = {
        "crunch": _crunch,
        "lyingLegRaise": _lying_leg_raise,
        "vUp": _v_up,
        "russianTwist": _russian_twist,
        "sidePlankDip": _side_plank_dip,
        "bandPallofPress": _band_pallof_press,
    }
    if lift not in builders:
        raise ValueError(f"No core exercise named {lift}")
    r = builders[lift](t)
    r.update(lift=lift, t=t)
    return r


def points(r, view):
    lift = r["lift"]
    active = int(r["side"] > 0)
    yaw = MOVES[lift]["shots"][view][0]
    near = 1 if yaw >= 0 else 0
    if lift == "crunch":
        return [r["arms"][near][1]]
    if lift == "bicycleCrunch":
        return [r["legs"][active][2], r["arms"][1 - active][2]]
    if lift == "deadBug":
        return [r["arms"][active][3], r["legs"][1 - active][3]]
    if lift == "lyingLegRaise":
        return [r["legs"][near][3]]
    if lift == "vUp":
        return [r["arms"][near][3], r["legs"][near][3]]
    if lift in ("russianTwist", "bandPallofPress"):
        return [(r["arms"][0][3] + r["arms"][1][3]) * 0.5]
    if lift == "plankShoulderTap":
        return [r["arms"][active][3]]
    if lift == "sidePlankDip":
        return [r["hip"] + 0.14 * r["lat"]]
    if lift == "mountainClimber":
        return [r["legs"][active][2]]
    if lift == "hangingKneeRaise":
        return [r["legs"][near][2]]
    raise ValueError(f"No core exercise named {lift}")


def _pallof_anchor(st, handle):
    # Floor stanchion to the athlete's right with taut horizontal band centered on press range.
    ax, ay, az = 0.80, 0.42, 1.35
    height = 1.66
    st.rect(V(ax, ay, 0.030), Z, 0.34, 0.42, 0.056, st.IRON, be=0.008)
    for sx in SIDES:
        for sy in SIDES:
            st.rect(V(ax + sx * 0.14, ay + sy * 0.175, 0.025), Z, 0.070, 0.074, 0.050, st.GRIP, be=0.006)
    st.rect(V(ax, ay, height * 0.5), Z, 0.064, 0.068, height, st.FRAME, be=0.007)
    st.rect(V(ax, ay, 0.16), Z, 0.066, 0.070, 0.018, st.ACTIVE, be=0.003)
    st.rect(V(ax, ay, height - 0.03), Z, 0.074, 0.078, 0.048, st.IRON, be=0.006)
    # Anchor collar & strap eyelet at chest height.
    st.rect(V(ax, ay, az), Z, 0.080, 0.084, 0.068, st.STEEL, be=0.006)
    st.band(V(ax - 0.048, ay, az), X, 0.018, 0.024, st.CHROME, side=Y)
    # Compact grip handle held in both fists.
    st.band(handle, X, 0.016, 0.195, st.GRIP, side=Z)
    for s in SIDES:
        st.band(handle + s * 0.094 * X, X, 0.019, 0.014, st.CHROME, side=Z)
    # Taut glowing resistance band connecting anchor collar to handle end.
    start = V(ax - 0.055, ay, az)
    end = handle + 0.098 * X
    st.rod(start, end, 0.010, st.HOT, side=Z)
    st.band(end, unit(start - end), 0.014, 0.022, st.CHROME, side=Z)


def equipment(st, r):
    lift = r["lift"]
    if lift == "hangingKneeRaise":
        st.pull_up_bar()
    elif lift == "bandPallofPress":
        _pallof_anchor(st, r["handle"])
