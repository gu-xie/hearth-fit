"""Kettlebells, bands, pulleys and selectorized machines in the Blue Steel studio."""

from math import cos, sin, sqrt

from legs import SIDES, _frame, _leg, _reach, _shoulder, _stance
from studio import V, X, Y, Z, ik, rad, unit


def _move(group, muscle, phase, cues, shots, angles=("Angled", "Side")):
    return dict(group=group, muscle=muscle, angles=angles, phase=phase, cues=cues, shots=shots)


MOVES = {
    "kettlebellSquat": _move(
        "legs", "Quads", ("Lower", "Stand"),
        ("Keep the bell close as you sit down.", "Push through your feet to stand."),
        [(35, 13, V(0, 0.05, 0.88), 2.51), (-81, 11, V(0, 0, 0.89), 2.49)],
    ),
    "kettlebellDeadlift": _move(
        "legs", "Hamstrings", ("Lift", "Lower"),
        ("Stand tall with the bell between your feet.", "Hinge back and lower the bell to the floor."),
        [(57, 11, V(0, 0, 0.88), 2.49), (-15, 13, V(0, 0, 0.88), 2.55)],
        ("Angled", "Front"),
    ),
    "bandPullApart": _move(
        "pull", "Back", ("Open", "Return"),
        ("Spread the band at chest height.", "Bring your hands forward under control."),
        [(-17, 13, V(0, 0.06, 0.92), 2.55), (129, 24, V(0, 0.07, 0.89), 2.59)],
        ("Front", "Rear"),
    ),
    "bandCurl": _move(
        "pull", "Biceps", ("Curl", "Lower"),
        ("Stand on the band and bend both elbows.", "Lower slowly, keeping your elbows close."),
        [(25, 10, V(0, 0.06, 0.90), 2.50), (-67, 13, V(0, 0.07, 0.89), 2.51)],
    ),
    "cableCurl": _move(
        "pull", "Biceps", ("Curl", "Lower"),
        ("Curl the low bar without leaning back.", "Lower without letting the stack drop."),
        [(46, 16, V(0, 0.37, 0.96), 2.92), (-83, 11, V(0, 0.41, 0.97), 2.90)],
    ),
    "cablePushdown": _move(
        "push", "Triceps", ("Press", "Return"),
        ("Keep your elbows tucked as you press down.", "Bend at the elbows to return."),
        [(-53, 12, V(0, 0.40, 1.0), 2.91), (82, 11, V(0, 0.43, 0.98), 2.88)],
    ),
}


def _bell_pose(st, lift, t):
    if lift == "kettlebellSquat":
        base = st.rig("squat", t)
        r = _frame(lift, t, base["hip"], 3 + 29 * t, 3 + 13 * t)
        r["legs"] = base["legs"]
        r["bell"] = r["hip"] + 0.493 * r["w"] + 0.257 * r["f"]
        for s in SIDES:
            _reach(r, s, r["bell"] + s * 0.108 * X, Z, 0.098 * s * X - r["w"] + 0.1 * r["f"])
    else:
        # Solve the trunk from the two close-set grips. The bell rests on
        # the floor at t=0. A wider stance keeps the knees outside the arms.
        a = rad(62.5 * (1 - t**1.6))
        y = -0.027 - 0.32 * sin(a)
        handle = V(0, 0.11 + 0.043 * t, 0.261 + 0.629 * t)
        dy = handle[1] - (y + 0.528 * sin(a) + 0.012 * cos(a))
        z = handle[2] + sqrt(0.644**2 - 0.14**2 - dy**2) - 0.528 * cos(a) + 0.012 * sin(a)
        r = _frame(lift, t, V(0, y, z), 62.5 * (1 - t**1.6), 54 * (1 - t**1.6))
        _stance(r, 0.237, 18)
        r["bell"] = handle - 0.079 * Z
        for s in SIDES:
            _reach(r, s, handle + s * 0.055 * X, X, -Y)
    return r


def _standing(lift, t):
    push = lift == "cablePushdown"
    r = _frame(lift, t, V(0, -0.048 if push else 0, 0.982 if push else 0.991),
               10 if push else 0, 9 if push else 0)
    _stance(r, 0.165)
    for s in SIDES:
        shoulder = _shoulder(r, s)
        if lift == "bandPullApart":
            a = rad(12 + 69 * t)
            upper = unit(V(s * sin(a), cos(a), -0.11))
            forearm = unit(V(s * sin(a - 0.145), cos(a - 0.145), 0.012))
            elbow = shoulder + 0.325 * upper
            grip = elbow + 0.321 * forearm
            axis = unit(V(cos(a), -s * sin(a), 0))
        else:
            a = rad(99 - 92 * t if push else 22 + 111 * t)
            elbow = shoulder + 0.325 * unit(V(s * 0.115, 0.10, -1))
            hand_offset = 0.045 if lift == "bandCurl" else -0.067
            grip = elbow + 0.321 * unit(V(s * hand_offset, sin(a), -cos(a)))
            axis = X
        r["arms"].append((s, shoulder, elbow, grip, axis))
    return r


def pose(st, lift, t):
    if lift.startswith("kettlebell"):
        return _bell_pose(st, lift, t)
    if lift.startswith(("band", "cable")):
        return _standing(lift, t)
    return _seated(lift, t)


def _midpoint(r):
    return (r["arms"][0][3] + r["arms"][1][3]) * 0.5


def points(r, view):
    lift = r["lift"]
    if lift.startswith("kettlebell"):
        return [r["bell"] - 0.078 * Z]
    if lift in ("legPress", "legCurl", "legExtension"):
        return [r["legs"][view][3]]
    if lift in ("cablePushdown", "cableCurl", "latPulldown"):
        length = 0.608 if lift == "latPulldown" else 0.302
        return [_midpoint(r) + (1 if MOVES[lift]["shots"][view][0] > 0 else -1) * length * X]
    if lift == "bandPullApart" or view == 0:
        return [arm[3] for arm in r["arms"]]
    return [r["arms"][int(MOVES[lift]["shots"][view][0] > 0)][3]]


def _bell(st, p):
    # Rounded cast-iron shell, flat foot, enamel ring and a single curved handle.
    center = p - 0.085 * Z
    st.oval(center, 0.108, 0.090, 0.096, st.BELL, n=40, st=22, expo=0.82)
    st.band(center - 0.091 * Z, Z, 0.065, 0.012, st.IRON, n=40)
    for s in SIDES:
        st.band(center + s * 0.087 * Y, Y, 0.051, 0.009, st.ACTIVE)
        st.band(center + s * 0.092 * Y, Y, 0.037, 0.008, st.IRON)
        st.rod(p + 0.07 * s * X - 0.021 * Z, p + 0.108 * s * X + 0.005 * Z, 0.019, st.IRON)
        st.rod(p + 0.108 * s * X, p + 0.108 * s * X + 0.052 * Z, 0.018, st.GRIP)
        arc = [p + s * (0.081 + 0.027 * cos(a)) * X + (0.052 + 0.027 * sin(a)) * Z
               for a in (rad(i) for i in range(0, 91, 10))]
        st.pipe(arc, 0.018, st.IRON, n=18, ref=Y)
    st.band(p + 0.079 * Z, X, 0.018, 0.162, st.GRIP, side=Y)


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


def equipment(st, r):
    lift = r["lift"]
    if lift.startswith("kettlebell"):
        _bell(st, r["bell"])
    elif lift == "bandPullApart":
        a, b = (arm[3] for arm in r["arms"])
        st.rect((a + b) / 2, X, 0.024, 0.005, b[0] - a[0], st.HOT, side=Z, be=0.001)
    elif lift == "bandCurl":
        for s, _, _, grip, _ in r["arms"]:
            floor = V(s * 0.229, 0.057, 0.012)
            st.rod(floor, grip, 0.009, st.ACTIVE, side=X)
            st.rod(floor, floor - s * 0.078 * X, 0.008, st.HOT, side=Y)
            st.band(grip, X, 0.015, 0.145, st.GRIP, side=Z)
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
        [(39, 16, V(0, -0.14, 0.71), 2.16), (-78, 13, V(0, -0.12, 0.72), 2.18)],
    ),
    "latPulldown": _move(
        "pull", "Back", ("Pull", "Return"),
        ("Draw your elbows down toward your ribs.", "Reach up slowly while keeping your hips down."),
        [(53, 12, V(0, 0.08, 1.08), 3.03), (-113, 14, V(0, 0.07, 1.09), 3.11)],
        ("Angled", "Rear"),
    ),
    "seatedRow": _move(
        "pull", "Back", ("Row", "Return"),
        ("Draw the handles toward your lower ribs.", "Keep your torso still as you reach forward."),
        [(54, 17, V(0, 0.14, 0.77), 2.36), (-93, 11, V(0, 0.13, 0.77), 2.28)],
    ),
    "legExtension": _move(
        "legs", "Quads", ("Extend", "Lower"),
        ("Lift the roller by straightening both knees.", "Lower slowly, keeping your hips on the seat."),
        [(-67, 13, V(0, 0.07, 0.71), 2.15), (28, 18, V(0, 0.06, 0.69), 2.21)],
    ),
    "legCurl": _move(
        "legs", "Hamstrings", ("Curl", "Return"),
        ("Pull the roller down with your heels.", "Let your legs straighten under control."),
        [(-72, 14, V(0, 0.06, 0.72), 2.16), (39, 16, V(0, 0.05, 0.7), 2.20)],
    ),
    "legPress": _move(
        "legs", "Quads", ("Press", "Return"),
        ("Push the platform away with both feet.", "Bend your knees with your back on the pad."),
        [(-71, 15, V(0, 0.04, 0.66), 2.28), (126, 26, V(0, 0.07, 0.66), 2.34)],
        ("Side", "Rear"),
    ),
})


def _seated(lift, t):
    press = lift == "legPress"
    tilt = -24 if press else -4 if lift == "seatedRow" else -9
    r = _frame(lift, t, V(0, -0.27, 0.60), tilt, tilt * 0.45)
    for s in SIDES:
        hip = r["hip"] + s * 0.1 * X
        if lift in ("legCurl", "legExtension"):
            # A fixed knee pivot keeps the mechanism and the ankle pad aligned.
            a = rad(4 + 77 * (t if lift == "legExtension" else 1 - t))
            sole = cos(a) * Z - sin(a) * Y
            toe = cos(a) * Y + sin(a) * Z
            knee = hip + 0.451 * Y
            r["legs"].append((s, hip, knee, knee - 0.453 * sole, toe))
            r["soles"][s] = sole
            r["kneePoles"] = {s: Z for s in SIDES}
        elif press:
            _leg(r, s, V(s * 0.151, 0.328 + 0.276 * t, 0.634), Z, Z + 0.12 * s * X, -Y)
        else:
            _leg(r, s, V(s * 0.146, 0.247, 0.104), Y, Y + Z + s * 0.08 * X)

        shoulder = _shoulder(r, s)
        if lift == "machineChestPress":
            grip = shoulder + s * 0.13 * X + (0.203 + 0.401 * t) * Y - 0.103 * Z
            _reach(r, s, grip, X, s * X - 0.70 * Z - 0.21 * Y)
        elif lift == "latPulldown":
            grip = shoulder + s * 0.266 * X + (0.215 - 0.03 * t) * Y + (0.53 - 0.617 * t) * Z
            _reach(r, s, grip, X, s * X - Z - 0.46 * Y)
        elif lift == "seatedRow":
            grip = shoulder + s * 0.018 * X + (0.615 - 0.427 * t) * Y - (0.123 + 0.047 * t) * Z
            _reach(r, s, grip, Z, -Y - 0.67 * Z + s * 0.24 * X)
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
        # Sliding arms keep the handles on a horizontal track.
        for s, _, _, grip, _ in r["arms"]:
            rail = V(s * 0.459, -0.578, grip[2])
            bottom = V(rail[0], -0.512, 0.074)
            st.rod(bottom, bottom - s * 0.207 * X, 0.032, st.FRAME, side=Y)
            st.rod(bottom, rail, 0.034, st.FRAME)
            st.rod(rail, rail + 0.382 * Y, 0.043, st.IRON)
            st.rod(rail + 0.37 * Y, grip + s * 0.134 * X, 0.026, st.CHROME)
            st.band(grip + s * 0.058 * X, X, 0.020, 0.247, st.GRIP, side=Z)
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
        pad = hip + 0.281 * Y + 0.132 * Z
        _roller(st, pad, 0.395)
        for s in SIDES:
            st.rod(pad + s * 0.22 * X, pad + s * 0.22 * X - 0.287 * Z, 0.02, st.FRAME)
            st.rod(pad + s * 0.22 * X - 0.287 * Z, pad - 0.287 * Z, 0.021, st.FRAME, side=Y)
