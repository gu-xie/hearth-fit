"""Kettlebells, bands, pulleys and selectorized machines in the Blue Steel studio."""

from math import acos, cos, pi, sin, sqrt

from legs import FORE, SIDES, UPPER, _frame, _leg, _reach, _shoulder, _stance, _toe_roll
from studio import V, X, Y, Z, across, cap, ik, mix, rad, rotate_pair, unit


def _move(
    group,
    muscle,
    phase,
    cues,
    shots,
    angles=("Angled", "Side"),
    radius=None,
    *,
    primary,
    secondary=(),
    peak_t=None,
    sides=None,
):
    info = dict(
        group=group,
        muscle=muscle,
        primary=tuple(primary),
        secondary=tuple(secondary),
        angles=angles,
        phase=phase,
        cues=cues,
        shots=shots,
    )
    if peak_t is not None:
        info["peak_t"] = peak_t
    if sides is not None:
        info["sides"] = sides
    if radius is not None:
        info["radius"] = radius
    return info


def _sweep(t):
    position = acos(cap(1 - 2 * t, -1, 1)) / pi
    ramp = 0.06
    edge = min(position, 1 - position)
    distance = edge**2 / (2 * ramp) if edge < ramp else edge - ramp / 2
    distance /= 1 - ramp
    return distance if position <= 0.5 else 1 - distance


MOVES = {
    "kettlebellSquat": _move(
        "legs", "Quads", ("Lower", "Stand"),
        ("Keep the bell close as you sit down.", "Push through your feet to stand."),
        [(35, 13, V(0, 0.05, 0.88), 2.51), (-81, 11, V(0, 0, 0.89), 2.49)],
        primary=("quads", "glutes"),
        secondary=("adductors", "abs", "lower_back", "upper_back"),
    ),
    "kettlebellDeadlift": _move(
        "legs", "Hamstrings", ("Lift", "Lower"),
        ("Stand tall with the bell between your feet.", "Hinge back and lower the bell to the floor."),
        [(57, 11, V(0, 0, 0.88), 2.52), (-126, 13, V(0, 0, 0.88), 2.58)],
        ("Angled", "Rear"),
        primary=("hamstrings", "glutes"),
        secondary=("lower_back", "quads", "traps", "forearms"),
    ),
    "bandPullApart": _move(
        "pull", "Back", ("Open", "Return"),
        ("Spread the band at chest height.", "Bring your hands forward under control."),
        [(136, 16, V(0, 0.06, 0.91), 2.58), (-24, 12, V(0, 0.06, 0.92), 2.55)],
        ("Rear", "Front"),
        primary=("rear_delts", "upper_back"),
        secondary=("traps", "side_delts"),
    ),
    "bandCurl": _move(
        "pull", "Biceps", ("Curl", "Lower"),
        ("Stand on the band and bend both elbows.", "Lower slowly, keeping your elbows close."),
        [(25, 10, V(0, 0.06, 0.90), 2.50), (-67, 13, V(0, 0.07, 0.89), 2.51)],
        primary=("biceps",),
        secondary=("forearms",),
    ),
    "cableCurl": _move(
        "pull", "Biceps", ("Curl", "Lower"),
        ("Curl the low bar without leaning back.", "Lower without letting the stack drop."),
        [(46, 16, V(0, 0.37, 0.96), 2.98), (-83, 11, V(0, 0.41, 0.97), 2.94)],
        primary=("biceps",),
        secondary=("forearms",),
    ),
    "cablePushdown": _move(
        "push", "Triceps", ("Press", "Return"),
        ("Keep your elbows tucked as you press down.", "Bend at the elbows to return."),
        [(-108, 12, V(0, 0.38, 0.99), 2.98), (78, 11, V(0, 0.42, 0.98), 2.92)],
        ("Angled", "Side"),
        primary=("triceps",),
        secondary=("forearms", "abs"),
    ),
    "kettlebellSwing": _move(
        "legs", "Glutes", ("Drive", "Hinge"),
        ("Snap your hips forward to float the bell to chest height.", "Wait for the bell, then hinge your hips back cleanly."),
        [(76, 11, V(0, 0.16, 0.94), 2.75), (-126, 13, V(0, 0.14, 0.94), 2.78)],
        ("Side", "Rear"),
        radius=0.78,
        primary=("glutes", "hamstrings"),
        secondary=("lower_back", "abs", "forearms", "front_delts"),
    ),
    "kettlebellPress": _move(
        "push", "Shoulders", ("Press", "Lower"),
        ("Brace your ribs and press the bell straight overhead.", "Pull your elbow back to the rack, then switch arms."),
        [(16, 9, V(0, 0.02, 1.14), 3.12), (58, 10, V(0, 0.02, 1.14), 3.12)],
        ("Front", "Angled"),
        radius=0.678,
        primary=("front_delts", "side_delts"),
        secondary=("triceps", "traps", "abs", "obliques"),
        sides={
            "front_delts": "right",
            "side_delts": "right",
            "triceps": "right",
            "traps": "right",
            "abs": "both",
            "obliques": "left",
        },
    ),
    "kettlebellRow": _move(
        "pull", "Back", ("Row", "Lower"),
        ("Brace on your front leg and draw the bell toward your hip.", "Lower straight down under control, then switch arms."),
        [(80, 12, V(0, 0.04, 0.72), 2.30), (126, 17, V(0, 0.02, 0.72), 2.34)],
        ("Side", "Rear"),
        radius=0.68,
        primary=("lats", "upper_back"),
        secondary=("rear_delts", "biceps", "forearms", "lower_back"),
        sides={
            "lats": "right",
            "upper_back": "right",
            "rear_delts": "right",
            "biceps": "right",
            "forearms": "right",
            "lower_back": "both",
        },
    ),
    "bandChestPress": _move(
        "push", "Chest", ("Press", "Return"),
        ("Press both hands forward against the band at chest height.", "Bend your elbows back smoothly without shrugging."),
        [(42, 13, V(0, 0.14, 0.94), 2.55), (-78, 12, V(0, 0.14, 0.94), 2.55)],
        ("Angled", "Side"),
        radius=0.70,
        primary=("pectorals",),
        secondary=("front_delts", "triceps", "abs"),
    ),
    "bandSquat": _move(
        "legs", "Quads", ("Lower", "Stand"),
        ("Keep the band anchored under both feet as you sit down.", "Drive up strongly against the band's tension."),
        [(38, 13, V(0, 0.04, 0.90), 2.52), (-78, 11, V(0, 0.04, 0.90), 2.52)],
        ("Angled", "Side"),
        radius=0.62,
        primary=("quads", "glutes"),
        secondary=("adductors", "hamstrings", "abs", "lower_back"),
    ),
    "facePull": _move(
        "pull", "Back", ("Pull", "Return"),
        ("Pull the rope toward your forehead with elbows high and wide.", "Extend your arms forward slowly without letting the stack drop."),
        [(130, 15, V(0, 0.40, 0.98), 3.12), (-82, 11, V(0, 0.44, 0.98), 3.06)],
        ("Rear", "Side"),
        radius=0.78,
        primary=("rear_delts", "upper_back"),
        secondary=("traps", "biceps", "forearms"),
    ),
    "cableLateralRaise": _move(
        "push", "Shoulders", ("Raise", "Lower"),
        ("Sweep your arm out to shoulder height with a soft elbow.", "Lower across your front under control, then switch sides."),
        [(12, 11, V(-0.14, 0.10, 0.96), 3.02), (48, 13, V(-0.14, 0.10, 0.96), 3.14)],
        ("Front", "Angled"),
        radius=0.85,
        primary=("side_delts",),
        secondary=("front_delts", "traps", "forearms"),
        sides="right",
    ),
}


def _station_squat(lift, t):
    # Kettlebell and band have a shared stance and depth distinct from the goblet squat.
    hip = V(0, -0.018 - 0.236 * sqrt(t * (1.71 - 0.71 * t)), 0.984 - 0.478 * t)
    r = _frame(lift, t, hip, 3 + 29 * t, 3 + 13 * t)
    for s in SIDES:
        direction = Y * cos(rad(22)) + s * X * sin(rad(22))
        _leg(r, s, V(s * 0.235, 0, 0.104), direction, Y + 0.42 * s * X)
    return r


def _bell_pose(st, lift, t, returning):
    if lift == "kettlebellSquat":
        r = _station_squat(lift, t)
        r["bell"] = r["hip"] + 0.493 * r["w"] + 0.257 * r["f"]
        for s in SIDES:
            _reach(r, s, r["bell"] + s * 0.108 * X, Z, 0.098 * s * X - r["w"] + 0.1 * r["f"])
    elif lift == "kettlebellSwing":
        u = _sweep(t)
        tilt = 54 - 55 * u
        hip = mix(V(0, -0.26, 0.85), V(0, 0.02, 0.99), u)
        r = _frame(lift, t, hip, tilt, tilt * 0.65)
        for s in SIDES:
            direction = Y * cos(rad(22)) + s * X * sin(rad(22))
            _leg(r, s, V(s * 0.26, 0, 0.104), direction, direction + 0.12 * s * X)
        shoulder_mid = r["hip"] + 0.528 * r["w"] + 0.012 * r["f"]
        arm_angle = rad(-26 + 110 * u)
        arm_dir = sin(arm_angle) * Y - cos(arm_angle) * Z
        handle = shoulder_mid + 0.622 * arm_dir
        bell_up = -arm_dir
        r["bellAxis"] = bell_up
        r["bell"] = handle - 0.079 * bell_up
        pole_yz = -cos(arm_angle) * Y - sin(arm_angle) * Z
        for s in SIDES:
            _reach(r, s, handle + s * 0.055 * X, X, pole_yz + 0.16 * s * X)
    elif lift == "kettlebellPress":
        r = _frame(lift, t, V(0, -0.008, 0.991), 0, 2)
        _stance(r, 0.18, 10)
        # Left arm stays slightly abducted with a relaxed elbow and open hand for balance.
        s_left = _shoulder(r, -1)
        upper_l = unit(V(-0.42, 0.04, -0.91))
        fore_l = unit(V(-0.24, 0.22, -0.94))
        e_left = s_left + UPPER * upper_l
        g_left = e_left + FORE * fore_l
        r["arms"].append((-1, s_left, e_left, g_left, Y))
        r["palms"][-1] = (fore_l, unit(V(0.85, 0.52, 0)))

        # Right arm presses from front rack straight overhead while the bell
        # nests cleanly against the outside/back of the forearm.
        s_right = _shoulder(r, 1) + 0.024 * t * Z
        el = rad(-55 + 139 * t)
        horiz = unit(mix(V(0.32, 0.95, 0), V(0.88, 0.47, 0), sin(pi * t * 0.5)))
        upper_r = cos(el) * horiz + sin(el) * Z
        e_right = s_right + UPPER * upper_r
        fx = -0.22 * (1 - t) - 0.06 * t
        fy = 0.20 * (1 - t) + 0.02 * t
        fore_r = unit(V(fx, fy, 0.96 + 0.04 * t))
        g_right = e_right + FORE * fore_r
        yaw_h = rad(108 - 95 * t)
        handle_axis = across(fore_r, V(cos(yaw_h), sin(yaw_h), 0))
        out = unit(-st.np.cross(fore_r, handle_axis))
        bell_up = cos(rad(46)) * fore_r - sin(rad(46)) * out
        r["bellAxis"] = bell_up
        r["bellHandle"] = handle_axis
        r["bell"] = g_right - 0.079 * bell_up
        r["arms"].append((1, s_right, e_right, g_right, handle_axis))
    elif lift == "kettlebellRow":
        r = _frame(lift, t, V(0, -0.14, 0.82), 56, 46)
        _leg(r, -1, V(-0.17, 0.26, 0.104), unit(Y - 0.12 * X), Y - 0.08 * X)
        f_r, n_r, h_r, _ = _toe_roll(26)
        _leg(r, 1, V(0.18, -0.50, h_r), f_r, Y + 0.08 * X, n_r)

        # Left open palm braces cleanly on top of the front left thigh.
        _, hip_l, knee_l, _, _ = r["legs"][0]
        thigh_dir = unit(knee_l - hip_l)
        thigh_up = across(thigh_dir, Z)
        brace = mix(hip_l, knee_l, 0.74) + 0.086 * thigh_up
        _reach(r, -1, brace, X, -0.38 * X - Y + 0.2 * Z, (thigh_dir, -thigh_up))

        # Start in a long reach below the shoulder. The elbow leads the
        # handle back to the ribs, then the bell settles under the shoulder.
        s_right = _shoulder(r, 1) + (0.024 * (1 - t) - 0.012) * r["f"]
        reach = s_right + V(0.068, 0, -0.640)
        grip = mix(reach, V(0.278, 0.043, 0.874), t)
        grip += (0.033 if returning else 0.012) * sin(pi * t) * Y
        elbow = ik(s_right, grip, UPPER, FORE, 0.24 * X - Y + 0.25 * Z)
        r["arms"].append((1, s_right, elbow, grip, Y))
        r["bellHandle"] = Y
        r["bell"] = grip - 0.079 * Z
    else:
        # Solve the trunk from the two close-set grips. The bell rests on
        # the floor at t=0. A wider stance keeps the knees outside the arms.
        a = rad(62.5 * (1 - t**1.6))
        y = -0.027 - 0.32 * sin(a)
        handle = V(0, 0.11 + 0.025 * t, 0.261 + 0.646 * t)
        dy = handle[1] - (y + 0.528 * sin(a) + 0.012 * cos(a))
        z = handle[2] + sqrt(0.644**2 - 0.14**2 - dy**2) - 0.528 * cos(a) + 0.012 * sin(a)
        r = _frame(lift, t, V(0, y, z), 62.5 * (1 - t**1.6), 54 * (1 - t**1.6))
        _stance(r, 0.237, 18)
        r["bell"] = handle - 0.079 * Z
        for s in SIDES:
            _reach(r, s, handle + s * 0.055 * X, X, -Y)
    return r


def _band_chest_press(t):
    r = _frame("bandChestPress", t, V(0, -0.02, 0.955), 7, 2)
    _leg(r, -1, V(-0.15, 0.20, 0.104), unit(Y - 0.10 * X), Y - 0.08 * X)
    f_r, n_r, h_r, _ = _toe_roll(16)
    _leg(r, 1, V(0.16, -0.28, h_r), f_r, Y + 0.08 * X, n_r)
    for s in SIDES:
        grip = mix(V(s * 0.28, 0.22, 1.32), V(s * 0.15, 0.67, 1.37), t)
        _reach(r, s, grip, Z, s * 0.95 * X - 0.52 * Y - 0.18 * Z)
    return r


def _band_squat(t):
    r = _station_squat("bandSquat", t)
    for s in SIDES:
        shoulder = _shoulder(r, s)
        grip = shoulder + s * 0.135 * X + 0.135 * r["f"] - 0.030 * r["w"]
        _reach(r, s, grip, X, 0.26 * s * X + 0.65 * r["f"] - r["w"])
    return r


def _face_pull(t):
    r = _frame("facePull", t, V(0, -0.06, 0.985), -5, -3)
    _stance(r, 0.17, 10)
    pulley = V(0, 0.928, 1.68)
    rope_len = 0.295
    mid = mix(V(0, 0.45, 1.58), V(0, 0.06, 1.72), t)
    hx = mix(0.085, 0.265, t)
    pull_dir = unit(pulley - mid)
    r["join"] = mid + sqrt(rope_len**2 - hx**2) * pull_dir
    sh_shift = (0.022 * (1 - t) - 0.018 * t) * Y
    for s in SIDES:
        shoulder = _shoulder(r, s) + sh_shift
        grip = mid + s * hx * X
        axis = unit(r["join"] - grip)
        pole = s * X - 0.24 * Z - 0.45 * Y
        elbow = ik(shoulder, grip, UPPER, FORE, pole)
        r["arms"].append((s, shoulder, elbow, grip, axis))
    return r


def _cable_lateral_raise(t):
    r = _frame("cableLateralRaise", t, V(0, 0, 0.991), 0, 1)
    _stance(r, 0.165, 10)
    # Left hand rests calmly on the outer left hip, cleanly behind the cable line.
    _reach(r, -1, V(-0.204, 0.01, 0.99), Y, -0.8 * X - 0.4 * Y - 0.1 * Z, (-Z + 0.25 * X, X))
    # Right arm sweeps in a scaption plane cleanly in front of the thighs.
    s_right = _shoulder(r, 1) + 0.018 * t * Z
    theta = rad(-21 + 107 * t)
    reach = 0.630
    target = s_right + reach * unit(sin(theta) * X - cos(theta) * Z + (0.38 - 0.11 * t) * Y)
    pole = -0.35 * cos(theta) * X - 0.95 * Y - 0.35 * sin(theta) * Z
    elbow = ik(s_right, target, UPPER, FORE, pole)
    axis = unit(Y - 0.20 * X)
    r["arms"].append((1, s_right, elbow, target, axis))
    return r


def _standing(lift, t, returning=False):
    push = lift == "cablePushdown"
    # Stand close enough to the low pulley to keep the cable taut at the
    # start of the curl, before the bar rises above the hips.
    distance = -0.048 if push else 0.20 if lift == "cableCurl" else 0
    r = _frame(lift, t, V(0, distance, 0.982 if push else 0.991),
               15 if push else 0, 10 if push else 0)
    _stance(r, 0.165, y=distance if lift == "cableCurl" else 0)
    for s in SIDES:
        shoulder = _shoulder(r, s)
        if lift == "bandPullApart":
            shoulder = shoulder - 0.016 * t * Y
            a = rad(12 + 64 * t)
            upper = unit(V(s * sin(a), cos(a), -0.10))
            forearm = unit(V(s * sin(a - 0.145), cos(a - 0.145), 0.012))
            elbow = shoulder + 0.325 * upper
            grip = elbow + 0.321 * forearm
            axis = unit(V(cos(a), -s * sin(a), 0))
        else:
            if push:
                a = rad(132 - 123 * t)
                elbow_fwd = 0.115 + 0.025 * (1 - t)
            elif lift == "cableCurl":
                a = rad(28 + 130 * t)
                elbow_fwd = 0.27 - 0.16 * t + 0.075 * t**3
            else:
                a = rad(20 + 116 * t)
                elbow_fwd = 0.08 + 0.07 * t**2
            if returning:
                elbow_fwd += 0.024 * sin(pi * t)
            elbow = shoulder + 0.325 * unit(V(s * 0.115, elbow_fwd, -1))
            hand_offset = 0.045 if lift == "bandCurl" else -0.067
            grip = elbow + 0.321 * unit(V(s * hand_offset, sin(a), -cos(a)))
            axis = X
        r["arms"].append((s, shoulder, elbow, grip, axis))
    return r


def pose(st, lift, t, side=1, returning=False):
    if lift.startswith("kettlebell"):
        return _bell_pose(st, lift, t, returning)
    if lift == "bandChestPress":
        return _band_chest_press(t)
    if lift == "bandSquat":
        return _band_squat(t)
    if lift == "facePull":
        return _face_pull(t)
    if lift == "cableLateralRaise":
        return _cable_lateral_raise(t)
    if lift.startswith(("band", "cable")):
        return _standing(lift, t, returning)
    return _seated(lift, t)


def _midpoint(r):
    return (r["arms"][0][3] + r["arms"][1][3]) * 0.5


def points(r, view):
    lift = r["lift"]
    if lift == "kettlebellSwing":
        return [r["bell"] - 0.078 * r["bellAxis"]]
    if lift == "kettlebellPress":
        return [r["bell"] - 0.085 * r["bellAxis"]]
    if lift.startswith("kettlebell"):
        return [r["bell"] - 0.078 * Z]
    if lift == "bandSquat":
        near = 1 if MOVES[lift]["shots"][view][0] > 0 else -1
        return [r["hip"] + near * 0.16 * X]
    if lift == "facePull":
        return [r["join"]]
    if lift == "cableLateralRaise":
        return [r["arms"][1][3]]
    if lift in ("legPress", "legPressCalfRaise", "legCurl", "legExtension"):
        return [r["legs"][int(MOVES[lift]["shots"][view][0] > 0)][3]]
    if lift in ("cablePushdown", "cableCurl", "latPulldown"):
        length = 0.608 if lift == "latPulldown" else 0.302
        return [_midpoint(r) + (1 if MOVES[lift]["shots"][view][0] > 0 else -1) * length * X]
    if lift == "bandPullApart" or view == 0:
        return [arm[3] for arm in r["arms"]]
    return [r["arms"][int(MOVES[lift]["shots"][view][0] > 0)][3]]


def _bell(st, p, up=Z, axis=X):
    # Rounded cast-iron shell, flat foot, enamel ring and a single curved handle.
    up = unit(up)
    axis = across(up, axis)
    fwd = unit(st.np.cross(up, axis))
    center = p - 0.085 * up
    st.oval(center, 0.108, 0.090, 0.096, st.BELL, w=up, side=axis, front=fwd, n=40, st=22, expo=0.82)
    st.band(center - 0.091 * up, up, 0.065, 0.012, st.IRON, side=axis, n=40)
    for s in SIDES:
        st.band(center + s * 0.087 * fwd, fwd, 0.051, 0.009, st.ACTIVE, side=axis)
        st.band(center + s * 0.092 * fwd, fwd, 0.037, 0.008, st.IRON, side=axis)
        st.rod(p + 0.07 * s * axis - 0.021 * up, p + 0.108 * s * axis + 0.005 * up, 0.019, st.IRON, side=axis)
        st.rod(p + 0.108 * s * axis, p + 0.108 * s * axis + 0.052 * up, 0.018, st.GRIP, side=axis)
        arc = [p + s * (0.081 + 0.027 * cos(a)) * axis + (0.052 + 0.027 * sin(a)) * up
               for a in (rad(i) for i in range(0, 91, 10))]
        st.pipe(arc, 0.018, st.IRON, n=18, ref=fwd)
    st.band(p + 0.079 * up, axis, 0.018, 0.162, st.GRIP, side=fwd)


def _cable_bar(st, grip, half=0.302):
    st.band(grip, X, 0.015, 2 * half, st.CHROME, side=Z)
    for s in SIDES:
        st.band(grip + (half - 0.095) * s * X, X, 0.019, 0.158, st.GRIP, side=Z)
        st.band(grip + (half - 0.009) * s * X, X, 0.021, 0.016, st.HOT, side=Z)


def _tower(st, r, y, height, pulley, grip, range_ratio=0.5):
    # A 2:1 cable drives the selected plates, with a short exposed run at the handle.
    for s in SIDES:
        st.rect(V(s * 0.205, y, height / 2), Z, 0.049, 0.073, height, st.FRAME)
        st.rect(V(s * 0.205, y, 0.025), Z, 0.083, 0.44, 0.05, st.GRIP)
        st.band(V(s * 0.097, y, height / 2), Z, 0.011, height - 0.07, st.CHROME)
    st.rect(V(0, y, height - 0.045), Z, 0.47, 0.10, 0.085, st.IRON)
    st.rect(V(0, y, 0.057), Z, 0.46, 0.13, 0.076, st.IRON)
    for i in range(13):
        dz = 0 if i < 9 else r["travel"] * range_ratio
        color = st.LOW if i == 9 else st.IRON
        st.rect(V(0, y, 0.12 + i * 0.041 + dz), Z, 0.33, 0.145, 0.037, color, be=0.006)
    st.band(V(0, y - 0.081, 0.489 + r["travel"] * range_ratio), Y, 0.013, 0.026, st.HOT)
    st.rod(pulley, V(0, y, min(pulley[2], height - 0.046)), 0.026, st.FRAME)
    st.band(pulley, X, 0.053, 0.071, st.GRIP, side=Z)
    st.band(pulley, X, 0.019, 0.082, st.STEEL, side=Z)
    st.rod(pulley, grip, 0.006, st.DARK)
    st.rod(grip, grip + 0.068 * unit(pulley - grip), 0.012, st.CHROME)


def _side_tower(st, r, x, y, height, pulley, grip, range_ratio=0.45):
    # Lateral low-pulley tower facing +X beside the athlete.
    for s in SIDES:
        st.rect(V(x, y + s * 0.205, height / 2), Z, 0.073, 0.049, height, st.FRAME)
        st.rect(V(x, y + s * 0.205, 0.025), Z, 0.44, 0.083, 0.05, st.GRIP)
        st.band(V(x, y + s * 0.097, height / 2), Z, 0.011, height - 0.07, st.CHROME)
    st.rect(V(x, y, height - 0.045), Z, 0.10, 0.47, 0.085, st.IRON)
    st.rect(V(x, y, 0.057), Z, 0.13, 0.46, 0.076, st.IRON)
    for i in range(13):
        dz = 0 if i < 9 else r["travel"] * range_ratio
        color = st.LOW if i == 9 else st.IRON
        st.rect(V(x, y, 0.12 + i * 0.041 + dz), Z, 0.145, 0.33, 0.037, color, be=0.006)
    st.band(V(x + 0.081, y, 0.489 + r["travel"] * range_ratio), X, 0.013, 0.026, st.HOT)
    st.rod(pulley, V(x, y, min(pulley[2], height - 0.046)), 0.026, st.FRAME, side=Z)
    st.band(pulley, Y, 0.053, 0.071, st.GRIP, side=Z)
    st.band(pulley, Y, 0.019, 0.082, st.STEEL, side=Z)
    st.rod(pulley, grip, 0.006, st.DARK, side=Z)
    st.rod(grip, grip + 0.068 * unit(pulley - grip), 0.012, st.CHROME, side=Z)


def equipment(st, r):
    lift = r["lift"]
    if lift.startswith("kettlebell"):
        _bell(st, r["bell"], r.get("bellAxis", Z), r.get("bellHandle", X))
    elif lift == "bandPullApart":
        a, b = (arm[3] for arm in r["arms"])
        st.rect((a + b) / 2, X, 0.024, 0.005, b[0] - a[0], st.HOT, side=Z, be=0.001)
    elif lift == "bandCurl":
        for s, _, _, grip, _ in r["arms"]:
            floor = V(s * 0.229, 0.057, 0.006)
            st.rod(floor, grip, 0.009, st.ACTIVE, side=X)
            st.rod(floor, floor - s * 0.078 * X, 0.006, st.HOT, side=Y)
            st.band(grip, X, 0.015, 0.145, st.GRIP, side=Z)
    elif lift == "bandChestPress":
        back = r["hip"] + 0.38 * r["w"]
        left_hand, right_hand = r["arms"][0][3], r["arms"][1][3]
        arc = [
            back + (-0.218 * cos(a)) * X + (-0.128 * sin(a) + 0.014 * cos(a) ** 2) * r["f"]
            for a in (rad(i) for i in range(0, 181, 10))
        ]
        st.pipe([left_hand, *arc, right_hand], 0.010, st.HOT, n=14, ref=Z)
        for _, _, _, grip, axis in r["arms"]:
            st.band(grip, axis, 0.016, 0.135, st.GRIP, side=X)
    elif lift == "bandSquat":
        left_out = V(-0.340, 0.062, 0.0055)
        right_out = V(0.340, 0.062, 0.0055)
        st.rod(left_out, right_out, 0.0055, st.HOT, side=Z)
        for s, _, _, grip, _ in r["arms"]:
            floor = V(s * 0.340, 0.062, 0.0055)
            anchor = grip + s * 0.048 * X
            st.rod(floor, anchor, 0.009, st.ACTIVE, side=X)
            st.band(grip, X, 0.015, 0.145, st.GRIP, side=Z)
    elif lift == "facePull":
        pulley = V(0, 0.928, 1.68)
        join = r["join"]
        start_join = _face_pull(0)["join"]
        r["travel"] = st.np.linalg.norm(pulley - join) - st.np.linalg.norm(pulley - start_join)
        _tower(st, r, 1.12, 2.044, pulley, join)
        st.oval(join, 0.022, 0.022, 0.022, st.CHROME, n=18, st=10)
        for _, _, _, grip, _ in r["arms"]:
            tail_dir = unit(grip - join)
            tail = grip + 0.068 * tail_dir
            st.rod(join, tail, 0.013, st.GRIP, side=Z)
            st.oval(tail, 0.027, 0.027, 0.031, st.IRON, w=tail_dir, side=Z, n=18, st=10)
            st.band(tail - 0.014 * tail_dir, tail_dir, 0.028, 0.010, st.HOT, side=Z)
    elif lift == "cableLateralRaise":
        pulley = V(-0.69, 0.24, 0.127)
        grip = r["arms"][1][3]
        axis = r["arms"][1][4]
        to_pulley = unit(pulley - grip)
        d_ring = grip + 0.108 * to_pulley
        start_grip = _cable_lateral_raise(0)["arms"][1][3]
        start_ring = start_grip + 0.108 * unit(pulley - start_grip)
        r["travel"] = st.np.linalg.norm(pulley - d_ring) - st.np.linalg.norm(pulley - start_ring)
        _side_tower(st, r, -0.88, 0.24, 2.044, pulley, d_ring)
        st.band(grip, axis, 0.016, 0.138, st.GRIP, side=Z)
        for s in SIDES:
            end = grip + s * 0.064 * axis
            st.band(end, axis, 0.019, 0.012, st.HOT, side=Z)
            st.rod(end, d_ring, 0.007, st.CHROME)
    elif lift.startswith("cable"):
        grip = _midpoint(r)
        pulley = V(0, 0.808, 1.98 if lift == "cablePushdown" else 0.127)
        r["travel"] = st.np.linalg.norm(pulley - grip) - st.np.linalg.norm(pulley - _midpoint(_standing(lift, 0)))
        _tower(st, r, 1.00, 2.044, pulley, grip)
        _cable_bar(st, grip)
    else:
        _machine(st, r)


MOVES.update({
    "machineChestPress": _move(
        "push", "Chest", ("Press", "Return"),
        ("Press forward with your back against the pad.", "Bring the handles back to chest height."),
        [(39, 16, V(0, -0.14, 0.71), 2.24), (-78, 13, V(0, -0.12, 0.72), 2.24)],
        primary=("pectorals",),
        secondary=("front_delts", "triceps"),
    ),
    "latPulldown": _move(
        "pull", "Back", ("Pull", "Return"),
        ("Draw your elbows down toward your ribs.", "Reach up slowly while keeping your hips down."),
        [(-124, 15, V(0, 0.07, 1.09), 3.16), (53, 12, V(0, 0.08, 1.08), 3.12)],
        ("Rear", "Angled"),
        primary=("lats",),
        secondary=("upper_back", "biceps", "rear_delts", "forearms"),
    ),
    "seatedRow": _move(
        "pull", "Back", ("Row", "Return"),
        ("Draw the handles toward your lower ribs.", "Keep your torso still as you reach forward."),
        [(-126, 16, V(0, 0.14, 0.77), 2.48), (56, 15, V(0, 0.14, 0.77), 2.48)],
        ("Rear", "Angled"),
        primary=("upper_back", "lats"),
        secondary=("rear_delts", "biceps", "forearms", "lower_back"),
    ),
    "legExtension": _move(
        "legs", "Quads", ("Extend", "Lower"),
        ("Lift the roller by straightening both knees.", "Lower slowly, keeping your hips on the seat."),
        [(34, 17, V(0, 0.06, 0.69), 2.24), (-72, 12, V(0, 0.07, 0.71), 2.20)],
        ("Angled", "Side"),
        primary=("quads",),
        secondary=(),
    ),
    "legCurl": _move(
        "legs", "Hamstrings", ("Curl", "Return"),
        ("Pull the roller down with your heels.", "Let your legs straighten under control."),
        [(-84, 8, V(0, 0.06, 0.72), 2.20), (52, 9, V(0, 0.06, 0.71), 2.22)],
        ("Side", "Angled"),
        primary=("hamstrings",),
        secondary=("calves",),
    ),
    "legPress": _move(
        "legs", "Quads", ("Press", "Return"),
        ("Push the platform away with both feet.", "Bend your knees with your back on the pad."),
        [(-72, 14, V(0, 0.04, 0.66), 2.30), (36, 17, V(0, 0.06, 0.66), 2.34)],
        ("Side", "Angled"),
        primary=("quads", "glutes"),
        secondary=("hamstrings", "adductors", "calves"),
        peak_t=0.35,
    ),
    "legPressCalfRaise": _move(
        "legs", "Calves", ("Press", "Lower"),
        ("Press the platform away through the balls of both feet.", "Let your heels ease back into a full calf stretch."),
        [(-74, 14, V(0, 0.14, 0.66), 2.40), (116, 20, V(0, 0.14, 0.66), 2.48)],
        ("Side", "Angled"),
        radius=0.78,
        primary=("calves",),
        secondary=(),
    ),
})


def _calf_sled(t):
    # Forefoot stays planted on the lower platform as the ankle moves from
    # dorsiflexion (-18 deg) to plantarflexion (+32 deg) with soft knees.
    alpha = rad(-18 + 50 * t)
    toe = cos(alpha) * Z + sin(alpha) * Y
    sole = -cos(alpha) * Y + sin(alpha) * Z
    reach_y = max(
        ys * sin(alpha) + z_off * cos(alpha)
        for ys, z_off in (
            (0.134, 0.104),
            (0.181, 0.102),
            (0.203, 0.097),
            (0.213, 0.090),
            (0.220, 0.078),
            (0.223, 0.065),
        )
    )
    ankle_z = 0.66 - (0.16 * cos(alpha) - 0.104 * sin(alpha))
    dz = ankle_z - 0.60
    ankle_y = -0.27 + sqrt(0.880**2 - dz * dz - 0.051**2)
    return ankle_y, ankle_z, toe, sole, ankle_y + reach_y + 0.0255


def _seated(lift, t):
    press = lift == "legPress"
    calf = lift == "legPressCalfRaise"
    if press or calf:
        tilt = -24
    elif lift == "seatedRow":
        tilt = 3 - 9 * t
    elif lift == "latPulldown":
        tilt = -5 - 8 * t
    else:
        tilt = -9
    r = _frame(lift, t, V(0, -0.27, 0.60), tilt, tilt * 0.45)
    if calf:
        ankle_y, ankle_z, toe, sole, plat_y = _calf_sled(t)
        r["sledY"] = plat_y
    for s in SIDES:
        hip = r["hip"] + s * 0.1 * X
        if lift in ("legCurl", "legExtension"):
            # A fixed knee pivot keeps the mechanism and the ankle pad aligned.
            a = rad(-4 + 88 * t if lift == "legExtension" else -12 + 94 * (1 - t))
            sole = cos(a) * Z - sin(a) * Y
            toe = cos(a) * Y + sin(a) * Z
            knee = hip + 0.451 * Y
            r["legs"].append((s, hip, knee, knee - 0.453 * sole, toe))
            r["soles"][s] = sole
            r["kneePoles"] = {s: Z for s in SIDES}
        elif press:
            _leg(r, s, V(s * 0.151, 0.272 + 0.340 * t, 0.638), Z, Z + 0.12 * s * X, -Y)
        elif calf:
            _leg(r, s, V(s * 0.151, ankle_y, ankle_z), toe, Z + 0.10 * s * X, sole)
        else:
            _leg(r, s, V(s * 0.146, 0.247, 0.104), Y, Y + Z + s * 0.08 * X)

        shoulder = _shoulder(r, s)
        if lift == "machineChestPress":
            sh = shoulder + 0.012 * t * Y
            grip = shoulder + s * 0.13 * X + (0.203 + 0.401 * t) * Y - 0.103 * Z
            elbow = ik(sh, grip, UPPER, FORE, s * 0.85 * X - 0.92 * Z - 0.22 * Y)
            r["arms"].append((s, sh, elbow, grip, X))
        elif lift == "latPulldown":
            sh = shoulder + (0.022 * (1 - t) - 0.012 * t) * Z
            grip = V(s * 0.461, -0.132 - 0.022 * t, 1.695 - 0.667 * t)
            elbow = ik(sh, grip, UPPER, FORE, s * X - Z - 0.46 * Y)
            r["arms"].append((s, sh, elbow, grip, X))
        elif lift == "seatedRow":
            sh = shoulder + (0.026 * (1 - t) - 0.016 * t) * r["f"]
            grip = V(s * 0.175, 0.420 - 0.520 * t, 1.005 - 0.050 * t)
            elbow = ik(sh, grip, UPPER, FORE, -Y - 0.67 * Z + s * 0.24 * X)
            r["arms"].append((s, sh, elbow, grip, Z))
        else:
            grip = r["hip"] + s * 0.276 * X + 0.104 * Y + 0.026 * Z
            _reach(r, s, grip, Y, -Y + s * 0.18 * X)
    return r


def _roller(st, position, width):
    st.band(position, X, 0.023, width + 0.066, st.CHROME, side=Z)
    st.band(position, X, 0.062, width, st.GRIP, side=Z, bev=0.009)
    for s in SIDES:
        st.band(position + (width / 2 - 0.016) * s * X, X, 0.0625, 0.009, st.ACTIVE, side=Z)


def _chair(st, r):
    hip, up, front = r["hip"], r["w"], r["f"]
    base = V(0, hip[1] + 0.07, 0.043)
    st.rect(base, Z, 0.097, 0.719, 0.076, st.FRAME)
    for s in SIDES:
        p = base + s * 0.31 * Y
        st.rect(p, Z, 0.56, 0.084, 0.076, st.IRON)
        for edge in SIDES:
            st.rect(p + edge * 0.259 * X, Z, 0.059, 0.093, 0.086, st.GRIP)
    st.rect(base + 0.207 * Z, Z, 0.102, 0.135, 0.423, st.FRAME)
    st.rect(hip + 0.102 * Y - 0.158 * Z, Z, 0.294, 0.391, 0.057, st.IRON)
    st.rect(hip + 0.115 * Y - 0.11 * Z, Z, 0.394, 0.456, 0.073, st.FELT, be=0.026)
    if r["lift"] not in ("seatedRow", "latPulldown"):
        st.rect(hip - 0.187 * front + 0.184 * up, up, 0.067, 0.068, 0.842, st.FRAME)
        st.rect(hip - 0.131 * front + 0.32 * up, up, 0.328, 0.076, 0.648, st.FELT, be=0.026)
        st.rod(hip - 0.157 * front - 0.157 * up, hip + 0.071 * Y - 0.19 * Z, 0.044, st.IRON)
    if r["lift"].startswith("leg"):
        for s, _, _, grip, _ in r["arms"]:
            mount = grip - 0.104 * Y - 0.17 * Z
            st.rod(mount, mount - 0.158 * s * X, 0.022, st.IRON, side=Y)
            st.rod(mount, grip - 0.104 * Y, 0.022, st.IRON)
            st.band(grip, Y, 0.021, 0.238, st.GRIP)
            st.band(grip + 0.107 * Y, Y, 0.022, 0.012, st.HOT)


def _machine(st, r):
    lift, hip = r["lift"], r["hip"]
    _chair(st, r)
    if lift == "machineChestPress":
        # Sliding arms keep the handles on a horizontal track clear of the elbows.
        for s, _, _, grip, _ in r["arms"]:
            rail = V(s * 0.528, -0.578, grip[2])
            bottom = V(rail[0], -0.512, 0.074)
            st.rod(bottom, bottom - s * 0.276 * X, 0.032, st.FRAME, side=Y)
            st.rod(bottom, rail, 0.034, st.FRAME)
            st.rod(rail, rail + 0.382 * Y, 0.043, st.IRON)
            st.rod(rail + 0.37 * Y, grip + s * 0.203 * X, 0.026, st.CHROME)
            st.band(grip + s * 0.072 * X, X, 0.020, 0.270, st.GRIP, side=Z)
            st.band(grip - s * 0.059 * X, X, 0.021, 0.014, st.HOT, side=Z)
    elif lift in ("latPulldown", "seatedRow"):
        lat = lift == "latPulldown"
        pulley = V(0, -0.135, 2.117) if lat else V(0, 0.645, 0.961)
        join = V(0, 0, 0) if lat else 0.144 * Y
        grip = _midpoint(r) + join
        start = _midpoint(_seated(lift, 0)) + join
        r["travel"] = st.np.linalg.norm(pulley - grip) - st.np.linalg.norm(pulley - start)
        _tower(st, r, 0.756 if lat else 0.798, 2.18 if lat else 1.584, pulley, grip)
        if lat:
            _cable_bar(st, grip, 0.608)
        else:
            for _, _, _, hand, _ in r["arms"]:
                st.rod(hand + 0.089 * Z, grip, 0.016, st.CHROME)
                st.band(hand, Z, 0.019, 0.218, st.GRIP)
                st.band(hand - 0.101 * Z, Z, 0.021, 0.011, st.HOT)
    elif lift == "legPress":
        foot = r["legs"][0][3]
        platform = V(0, foot[1] + 0.129, foot[2] + 0.054)
        st.rect(platform, Y, 0.566, 0.477, 0.051, st.IRON, be=0.023)
        for i in range(-5, 6):
            st.rect(platform - 0.027 * Y + i * 0.037 * Z, Y, 0.52, 0.013, 0.006, st.TREAD)
        for s in SIDES:
            st.rect(V(s * 0.18, 0.471, 0.088), Y, 0.064, 0.078, 0.772, st.FRAME)
            runner = V(s * 0.18, platform[1], 0.145)
            st.rect(runner, Y, 0.092, 0.057, 0.177, st.IRON)
            st.rod(runner, platform + s * 0.18 * X, 0.03, st.STEEL)
        st.rect(V(0, 0.835, 0.057), Z, 0.58, 0.082, 0.113, st.IRON)
    elif lift == "legPressCalfRaise":
        platform = V(0, r["sledY"], 0.815)
        st.rect(platform, Y, 0.566, 0.477, 0.051, st.IRON, be=0.023)
        for i in range(-5, 6):
            st.rect(platform - 0.027 * Y + i * 0.037 * Z, Y, 0.52, 0.013, 0.006, st.TREAD)
        for s in SIDES:
            st.rect(V(s * 0.22, 0.575, 0.088), Y, 0.064, 0.078, 0.96, st.FRAME)
            runner = V(s * 0.22, platform[1] + 0.072, 0.145)
            st.rect(runner, Y, 0.092, 0.057, 0.177, st.IRON)
            st.rod(runner, platform + s * 0.22 * X + 0.042 * Y, 0.028, st.STEEL)
            st.rod(platform + s * 0.22 * X + 0.042 * Y, platform + s * 0.22 * X + 0.016 * Y, 0.028, st.STEEL)
        st.rect(V(0, 1.035, 0.057), Z, 0.62, 0.082, 0.113, st.IRON)
    else:
        # The shin roller is in front for extensions and behind for curls.
        _, _, knee, ankle, toe = r["legs"][1]
        joint = knee - 0.1 * X
        roller = joint + 0.79 * (ankle - knee) + (0.104 if lift == "legExtension" else -0.108) * toe
        _roller(st, roller, 0.413)
        for s in SIDES:
            pivot = joint + s * 0.242 * X
            st.rod(pivot, V(pivot[0], 0.048, 0.433), 0.027, st.FRAME)
            st.rod(V(pivot[0], 0.048, 0.433), V(0, 0.019, 0.433), 0.024, st.IRON, side=Z)
            st.rod(pivot, roller + s * 0.234 * X, 0.022, st.IRON)
            st.band(pivot, X, 0.059, 0.067, st.GRIP, side=Z)
            st.band(pivot + s * 0.034 * X, X, 0.035, 0.012, st.LOW, side=Z)
    if lift in ("legCurl", "latPulldown"):
        pad = hip + 0.281 * Y + (0.118 if lift == "latPulldown" else 0.132) * Z
        _roller(st, pad, 0.395)
        for s in SIDES:
            st.rod(pad + s * 0.22 * X, pad + s * 0.22 * X - 0.287 * Z, 0.02, st.FRAME)
            st.rod(pad + s * 0.22 * X - 0.287 * Z, pad - 0.287 * Z, 0.021, st.FRAME, side=Y)
