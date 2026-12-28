"""Blue Steel push patterns. Coordinates in metres. The model faces +Y."""

from math import asin, atan2, cos, pi, sin, sqrt

from studio import V, X, Y, Z, ik, rad, rotate_pair, unit


def movement(muscle, primary, secondary, phases, cues, camera1, camera2, radius=None, peak_t=1.0):
    spec = {
        "muscle": muscle,
        "primary": tuple(primary),
        "secondary": tuple(secondary),
        "angles": [camera1[0], camera2[0]],
        "phase": list(phases),
        "cues": list(cues),
        "shots": [camera1[1:], camera2[1:]],
    }
    if radius is not None:
        spec["radius"] = radius
    if peak_t != 1.0:
        spec["peak_t"] = peak_t
    return spec


def shot(name, yaw, elevation, span, y, z):
    return name, yaw, elevation, V(0, y, z), span


PLANK_SIDE = shot("Side", 68, 14, 2.02, 0.024, 0.343)
PLANK_FRONT = shot("Front", -26, 27, 1.64, 0.062, 0.268)
WALL_SIDE = shot("Side", 104, 10, 2.66, 0.183, 0.917)
WALL_REAR = shot("Rear", -136, 11, 2.7, 0.183, 0.923)
MOVES = {
    "overheadPress": movement(
        "Shoulders",
        ("front_delts", "side_delts"),
        ("triceps", "traps", "abs"),
        ("Press", "Lower"),
        ("Brace and press the bar overhead.", "Guide the bar back to your upper chest."),
        shot("Front", 26, 8, 3.25, 0.025, 1.18),
        shot("Side", -63, 8, 3.31, 0.025, 1.209),
    ),
    "floorPress": movement(
        "Chest",
        ("pectorals",),
        ("triceps", "front_delts"),
        ("Lower", "Press"),
        ("Let your upper arms gently meet the floor.", "Press both weights above your chest."),
        shot("Angled", 64, 24, 2.10, 0.099, 0.335),
        shot("Overhead", 0, 68, 2.29, 0.095, 0.296),
    ),
    "tricepsExtension": movement(
        "Triceps",
        ("triceps",),
        ("front_delts", "abs"),
        ("Lower", "Extend"),
        ("Lower the weight behind your head.", "Steady your upper arms as you extend."),
        shot("Angled", 136, 12, 3.00, -0.113, 1.112),
        shot("Side", -81, 6, 3.00, -0.112, 1.112),
    ),
    "lateralRaise": movement(
        "Shoulders",
        ("side_delts",),
        ("front_delts", "traps"),
        ("Raise", "Lower"),
        ("Lift out to shoulder height.", "Lower slowly with a soft elbow bend."),
        shot("Front", 16, 10, 2.55, 0.046, 0.90),
        shot("Angled", -51, 13, 2.55, 0.06, 0.90),
    ),
    "pushUp": movement(
        "Chest",
        ("pectorals",),
        ("triceps", "front_delts", "abs"),
        ("Lower", "Press"),
        ("Bring your chest toward the floor.", "Lift your chest and hips together."),
        PLANK_SIDE,
        PLANK_FRONT,
    ),
    "chestFly": movement(
        "Chest",
        ("pectorals",),
        ("front_delts", "biceps"),
        ("Open", "Close"),
        ("Open in an arc with softly bent elbows.", "Bring the weights together over your chest."),
        shot("Angled", 35, 19, 2.37, -0.061, 0.61),
        shot("Overhead", 0, 66, 2.34, 0.188, 0.61),
    ),
    "tricepsKickback": movement(
        "Triceps",
        ("triceps",),
        ("rear_delts", "upper_back", "lower_back"),
        ("Extend", "Bend"),
        ("Keep your elbows still as you reach back.", "Bend your elbows with control."),
        shot("Side", 72, 11, 2.105, -0.022, 0.704),
        shot("Rear", -128, 19, 2.21, -0.057, 0.708),
    ),
    "pikePushUp": movement(
        "Shoulders",
        ("front_delts", "side_delts"),
        ("triceps", "pectorals", "traps"),
        ("Lower", "Press"),
        ("Keep hips high as you bend your elbows.", "Press the floor away to return to a pike."),
        shot("Side", 72, 12, 1.88, -0.027, 0.52),
        shot("Front", -31, 20, 1.89, 0.02, 0.458),
    ),
    "closeGripPushUp": movement(
        "Triceps",
        ("triceps",),
        ("pectorals", "front_delts", "abs"),
        ("Lower", "Press"),
        ("Keep your elbows close to your ribs.", "Press up with your body in one line."),
        shot("Front", 29, 25, 1.63, 0.01, 0.245),
        shot("Side", -72, 15, 2.07, 0.028, 0.34),
    ),
    "plankUpDown": movement(
        "Shoulders",
        ("front_delts", "triceps", "abs"),
        ("pectorals", "obliques"),
        ("Lower", "Press"),
        ("Lower one forearm at a time.", "Press up one hand at a time. Keep hips level."),
        shot("Angled", 49, 18, 2.01, 0.088, 0.247),
        shot("Side", -73, 17, 2.22, 0.082, 0.307),
        peak_t=0.5,
    ),
    "scapularPushUp": movement(
        "Shoulders",
        ("front_delts", "upper_back"),
        ("obliques", "pectorals", "abs"),
        ("Retract", "Reach"),
        ("Keep arms long as shoulder blades draw in.", "Push the floor away to spread them apart."),
        shot("Rear", 134, 31, 2.00, -0.045, 0.418),
        shot("Side", -68, 12, 1.986, -0.01, 0.387),
    ),
    "wallTricepsExtension": movement(
        "Triceps",
        ("triceps",),
        ("front_delts", "abs"),
        ("Bend", "Extend"),
        ("Bend your elbows toward the wall.", "Straighten your arms to press away."),
        WALL_SIDE,
        WALL_REAR,
    ),
    "kneePushUp": movement(
        "Chest",
        ("pectorals",),
        ("triceps", "front_delts", "abs"),
        ("Lower", "Press"),
        ("Keep a line from knees to shoulders.", "Press up without letting your hips drop."),
        shot("Side", 65, 12, 1.936, -0.054, 0.395),
        shot("Front", -31, 22, 1.585, 0.003, 0.289),
    ),
    "wallPushUp": movement(
        "Chest",
        ("pectorals",),
        ("triceps", "front_delts", "abs"),
        ("Lower", "Press"),
        ("Bring your chest toward the wall.", "Press away with your body in one line."),
        WALL_SIDE,
        WALL_REAR,
    ),
    "chestDip": movement(
        "Chest",
        ("pectorals",),
        ("triceps", "front_delts"),
        ("Lower", "Press"),
        ("Lean slightly forward as you bend your elbows.", "Press into both bars to rise without swinging."),
        shot("Angled", 56, 10, 2.97, -0.03, 1.095),
        shot("Front", -21, 13, 2.99, -0.02, 1.10),
    ),
    "tricepsDip": movement(
        "Triceps",
        ("triceps",),
        ("pectorals", "front_delts"),
        ("Lower", "Press"),
        ("Stay tall and bend your elbows back.", "Push down on the bars and straighten your arms."),
        shot("Side", -106, 9, 2.99, -0.04, 1.12),
        shot("Angled", 32, 11, 3.02, -0.02, 1.10),
    ),
    "dumbbellBenchPress": movement(
        "Chest",
        ("pectorals",),
        ("triceps", "front_delts"),
        ("Lower", "Press"),
        ("Lower both dumbbells with elbows slightly tucked.", "Press straight up above your chest with feet planted."),
        shot("Angled", 46, 20, 2.40, 0.02, 0.63),
        shot("Overhead", 0, 66, 2.48, 0.10, 0.63),
        radius=0.917,
    ),
    "floorFly": movement(
        "Chest",
        ("pectorals",),
        ("front_delts", "biceps"),
        ("Open", "Close"),
        ("Open your arms wide until your upper arms touch the floor.", "Squeeze the weights back together over your chest."),
        shot("Angled", 54, 24, 2.25, 0.08, 0.32),
        shot("Overhead", 0, 68, 2.52, 0.08, 0.30),
        radius=0.917,
    ),
    "closeGripBenchPress": movement(
        "Triceps",
        ("triceps",),
        ("pectorals", "front_delts"),
        ("Lower", "Press"),
        ("Lower the bar to your lower chest with elbows tucked.", "Press straight up and lock out through your triceps."),
        shot("Angled", 42, 18, 2.46, 0.02, 0.64),
        shot("Side", -76, 16, 2.38, 0.02, 0.64),
        radius=0.917,
    ),
    "skullCrusher": movement(
        "Triceps",
        ("triceps",),
        ("front_delts", "forearms"),
        ("Lower", "Extend"),
        ("Keep your upper arms still as you bend at the elbows.", "Straighten your arms to press the weights back up."),
        shot("Side", 76, 15, 2.30, -0.02, 0.68),
        shot("Angled", -42, 22, 2.35, -0.02, 0.68),
        radius=0.917,
    ),
    "arnoldPress": movement(
        "Shoulders",
        ("front_delts", "side_delts"),
        ("triceps", "traps", "pectorals"),
        ("Press", "Lower"),
        ("Open your elbows and rotate your palms as you press overhead.", "Lower and rotate your palms back in front of your chest."),
        shot("Front", 16, 10, 3.18, 0.02, 1.16),
        shot("Angled", -52, 11, 3.18, 0.02, 1.16),
        radius=0.678,
    ),
    "frontRaise": movement(
        "Shoulders",
        ("front_delts",),
        ("side_delts", "pectorals", "traps"),
        ("Raise", "Lower"),
        ("Lift both weights forward to shoulder height with soft elbows.", "Lower slowly without swinging your torso."),
        shot("Side", 76, 10, 2.58, 0.18, 0.94),
        shot("Angled", -36, 12, 2.58, 0.16, 0.94),
        radius=0.58,
    ),
    "uprightRow": movement(
        "Shoulders",
        ("side_delts", "traps"),
        ("front_delts", "biceps", "forearms"),
        ("Pull", "Lower"),
        ("Lead with your elbows and pull the weights to chest height.", "Lower smoothly while keeping the weights close."),
        shot("Front", 14, 10, 2.52, 0.05, 0.92),
        shot("Angled", -52, 12, 2.52, 0.05, 0.92),
        radius=0.58,
    ),
}

UPPER = 0.325
FOREARM = 0.321
SIDES = (-1, 1)
HAND = 0.027
WALL = 0.68
DIP_HEIGHT = 1.26
DIP_WIDTH = 0.27  # Centre to grip, in metres.


def _ease(t):
    x = max(0.0, min(t, 1.0))
    return x * x * (3.0 - 2.0 * x)


def _pose(hip, w, f, head=0):
    hf, hw = rotate_pair(f, w, -head)
    return {"hip": hip, "f": f, "w": w, "hw": hw, "hf": hf, "arms": [], "legs": [], "soles": {}, "palms": {}}


def _shoulder(r, side, reach=0.012, rise=0):
    return r["hip"] + (0.528 + rise) * r["w"] + reach * r["f"] + 0.195 * side * X


def _weights(st, lift, t, returning):
    # Shoulder presses use the same stance as the two-dumbbell prototype.
    r = st.rig("row" if lift == "tricepsKickback" else "press", 0)
    r["arms"] = []
    if lift == "overheadPress":
        # Move the head out of the bar's way, then move back under the bar.
        r["hf"], r["hw"] = rotate_pair(r["f"], r["w"], 10 * (1 - _ease((t - 0.4) / 0.43)))
        r["bar"] = V(0, 0.164 - 0.168 * _ease((t - 0.39) / 0.51), 1.554 + 0.625 * t)
    for s in SIDES:
        S = _shoulder(r, s)
        if lift == "overheadPress":
            S = _shoulder(r, s, rise=0.028 * t)
            G = r["bar"] + 0.303 * s * X
            mid = sin(pi * t)
            pole = -Z + (0.16 * (1 - t) - 0.10 * mid) * Y + (0.16 + 0.18 * mid) * s * X
            E = ik(S, G, UPPER, FOREARM, pole)
            axis = X
        elif lift == "tricepsExtension":
            # Keep both elbows beside the ears as the forearms fold behind
            # the crown. The shoulders elevate slightly on the press.
            S = _shoulder(r, s, rise=0.016 - 0.009 * t)
            forward = 0.065 - 0.114 * t + (0.025 * sin(pi * t) if returning else 0)
            E = S + UPPER * unit((-0.115 + 0.10 * t) * s * X + forward * Y + Z)
            theta = rad(17 + 119 * t)
            dx = 0.084 * s - E[0]
            G = E + dx * X + sqrt(FOREARM**2 - dx**2) * (cos(theta) * Z - sin(theta) * Y)
            # Both palms cup the top disc. Roll the bell upright as the
            # hands pass the crown, letting the lower disc hang behind them.
            tilt = rad(32 - 29 * _ease(t) + (3 if returning else 0) * sin(pi * t))
            axis = cos(tilt) * Z + sin(tilt) * Y
            r["bell_axis"] = axis
            r["single"] = G * V(0, 1, 1) - 0.059 * axis
        elif lift == "lateralRaise":
            S = _shoulder(r, s, rise=0.014 * t)
            angle = rad(9 + t * 80)
            lift_axis = s * X * sin(angle) - Z * cos(angle)
            E = S + UPPER * unit(lift_axis + 0.097 * Y)
            G = E + FOREARM * unit(lift_axis + 0.38 * Y)
            axis = unit(Y - 0.24 * lift_axis)
        elif lift == "arnoldPress":
            # Front-racked supinated start swings open while rotating 180° into overhead lockout.
            S = _shoulder(r, s, rise=0.026 * t)
            open_u = 0.55 * t + 0.45 * (1 - (1 - t) ** 2)
            phi = rad(10 + 60 * open_u)
            elev = rad(-56 + 138 * t)
            horiz = sin(phi) * s * X + cos(phi) * Y
            E = S + UPPER * (cos(elev) * horiz + sin(elev) * Z)
            G = E + FOREARM * unit((-0.10 - 0.05 * t) * s * X + (0.24 * (1 - t) - 0.02 * t) * Y + Z)
            rot = rad(165 * open_u)
            axis = -cos(rot) * X - s * sin(rot) * Y
        elif lift == "frontRaise":
            S = _shoulder(r, s, rise=0.014 * t)
            angle_u = rad(15 + 69 * t)
            angle_f = angle_u + rad(14)
            E = S + UPPER * unit(0.06 * s * X + sin(angle_u) * Y - cos(angle_u) * Z)
            G = E + FOREARM * unit(-0.04 * s * X + sin(angle_f) * Y - cos(angle_f) * Z)
            axis = X
        elif lift == "uprightRow":
            S = _shoulder(r, s, rise=0.025 * t)
            G = V((0.195 - 0.005 * t) * s, 0.220 + 0.015 * t, 0.925 + 0.465 * t)
            E = ik(S, G, UPPER, FOREARM, s * X + (0.40 * t - 0.25 * (1 - t)) * Z - 0.35 * (1 - t) * Y)
            axis = unit(X - 0.25 * t * s * Z)
        else:
            # A fixed upper arm and a neutral grip rotating with the forearm.
            E = S + UPPER * unit(0.225 * s * X - Y + 0.166 * Z)
            theta = rad(5 + 91 * t)
            G = E + FOREARM * unit(0.098 * s * X - cos(theta) * Z - sin(theta) * Y)
            axis = cos(theta) * Y - sin(theta) * Z
        r["arms"].append((s, S, E, G, axis))
    return r


def _supine(st, lift, t):
    if lift in ("floorPress", "floorFly"):
        r = _pose(V(0, 0.096, 0.12), -Y, Z)
        for s in SIDES:
            h = r["hip"] + 0.1 * s * X
            a = V(0.174 * s, 0.676, 0.104)
            k = ik(h, a, 0.451, 0.453, Z + 0.078 * s * X)
            r["legs"].append((s, h, k, a, unit(Y + 0.115 * s * X)))
    else:
        r = st.rig("bench", 0)
        r["arms"] = []
    if lift == "closeGripBenchPress":
        r["bar"] = V(0, -0.205 + 0.170 * t, 1.215 - 0.470 * t)
    for s in SIDES:
        S = _shoulder(r, s)
        if lift == "floorPress":
            axis = unit(X + 0.46 * s * Y)
            outward = unit(0.98 * s * X + 0.77 * Y)
            angle = rad(7 + t * 98.3)
            E = S + UPPER * (sin(angle) * outward + cos(angle) * Z)
            G = E + FOREARM * unit(Z - (0.175 - 0.120 * t) * outward)
        elif lift == "floorFly":
            outward = unit(s * X + 0.18 * Y)
            a = rad(7 + 98 * t)
            b = rad(-17 + 92 * t)
            E = S + UPPER * (sin(a) * outward + cos(a) * Z)
            G = E + FOREARM * (sin(b) * outward + cos(b) * Z)
            axis = unit(Y - 0.18 * s * X)
        elif lift == "dumbbellBenchPress":
            G = V((0.205 + 0.195 * t) * s, -0.185 + 0.095 * t, 1.210 - 0.465 * t)
            E = ik(S, G, UPPER, FOREARM, 0.85 * s * X + 0.65 * Y - Z)
            axis = unit(X + 0.28 * s * Y)
        elif lift == "closeGripBenchPress":
            G = r["bar"] + 0.215 * s * X
            E = ik(S, G, UPPER, FOREARM, 0.30 * s * X + 0.70 * Y - Z)
            axis = X
        elif lift == "skullCrusher":
            # Fixed upper arm angled slightly back past vertical; strict elbow hinge beside temples.
            E = S + UPPER * unit(0.14 * s * X - sin(rad(12)) * Y + cos(rad(12)) * Z)
            theta = rad(18 + 114 * t)
            G = E + FOREARM * unit(0.06 * s * X - sin(theta) * Y + cos(theta) * Z)
            axis = cos(theta) * Y + sin(theta) * Z
        else:
            # A softly bent elbow arc opens wide to shoulder level for a full pec stretch.
            outward = unit(s * X + 0.208 * Y)
            a = rad(9 + 85 * t)
            b = rad(-17 + 84 * t)
            E = S + UPPER * (sin(a) * outward + cos(a) * Z)
            G = E + FOREARM * (sin(b) * outward + cos(b) * Z)
            axis = unit(Y - 0.208 * s * X)
        r["arms"].append((s, S, E, G, axis))
    return r


def _plank(lift, t):
    kneel = lift == "kneePushUp"
    close = lift == "closeGripPushUp"
    stepping = lift == "plankUpDown"
    scapular = lift == "scapularPushUp"
    pike = lift == "pikePushUp"
    width = 0.146 if close else 0.235 if stepping or scapular else 0.286
    hand_y = 0.302 if kneel else 0.484
    # Feet pivot on the toe caps. Both knees become the pivot in a knee push-up.
    ankle = V(0, -0.782, 0.222)
    forefoot = (unit(0.044 * Y - Z), unit(Y + 0.044 * Z))
    length = 0.451 if kneel else 0.9
    pivot = V(0, -0.43, 0.063) if kneel else ankle
    reach = 0.014
    if pike:
        # Solve the top of the inverted V from fixed toe and palm contacts.
        hand_y = 0.49
        ankle = V(0, -0.6, 0.219)
        forefoot = (unit(-Z - 0.028 * Y), unit(Y - 0.028 * Z))
        contact = V(0, hand_y, HAND)
        hip = ik(ankle, contact, 0.891, 1.16 - 0.342 * t, Z)
        axis = unit(contact - hip)
        a = atan2(-axis[2], axis[1]) - 0.207 * t
        w = cos(a) * Y - sin(a) * Z
        f = -sin(a) * Y - cos(a) * Z
    else:
        # Maintain a straight shoulder-hip-pivot line. The scapular variant
        # changes shoulder protraction while keeping the elbows extended.
        if scapular:
            reach = 0.064 - 0.106 * t
            height = 0.662
        elif stepping:
            height = 0.659 - 0.295 * _ease(t / 0.62)
        elif kneel:
            height = 0.663 - 0.435 * t
        else:
            height = (0.655 if close else 0.654) - (0.425 if close else 0.440) * t
        d = length + 0.528
        a = asin((height - pivot[2]) / sqrt(d**2 + reach**2)) + atan2(reach, d)
        w, f = cos(a) * Y + sin(a) * Z, sin(a) * Y - cos(a) * Z
        hip = pivot + length * w
    r = _pose(hip, w, f)
    for s in SIDES:
        h = hip + 0.1 * s * X
        if kneel:
            k = pivot + 0.1 * s * X
            a = k + 0.453 * unit(-Y + 0.563 * Z)
        else:
            a = ankle + (0.158 if pike or stepping else 0.108) * s * X
            k = ik(h, a, 0.451, 0.453, Y - 0.3 * Z if pike else f)
        direction, r["soles"][s] = forefoot
        r["legs"].append((s, h, k, a, direction))
        S = _shoulder(r, s, reach)
        G = V(width * s, hand_y, HAND)
        flare = 0.30 if close else 0.72 if pike else 0.739
        if stepping:
            # Place each forearm in turn; one arm stays solidly planted while the other moves.
            u = max(0.0, min(1.0, (t - (0.0 if s == 1 else 0.49)) / 0.51))
            step = 0.65 * _ease(u) + 0.35 * u
            G = G + step * 0.422 * Y + 0.064 * sin(pi * step) * Z
            flare = 0.39 - 0.303 * step
        E = ik(S, G, UPPER, FOREARM, flare * s * X - Y)
        r["arms"].append((s, S, E, G, X))
        r["palms"][s] = (unit(Y + 0.103 * s * X), -Z)
    return r


def _wall(lift, t):
    extend = lift == "wallTricepsExtension"
    distance = 0.969 if extend else 0.922
    lean = rad(13.42 + 10.67 * t if extend else 10.0 + 16.5 * t)
    w, f = sin(lean) * Y + cos(lean) * Z, cos(lean) * Y - sin(lean) * Z
    foot = V(0, WALL - distance, 0.104)
    hip = foot + 0.898 * w
    r = _pose(hip, w, f, head=-7 * t if not extend else 0)
    for s in SIDES:
        h = hip + 0.1 * s * X
        a = foot + 0.15 * s * X
        k = ik(h, a, 0.451, 0.453, f)
        r["legs"].append((s, h, k, a, unit(Y + 0.095 * s * X)))
        S = _shoulder(r, s)
        G = V((0.21 if extend else 0.268) * s, WALL - HAND, 1.72 if extend else 1.497)
        E = ik(S, G, UPPER, FOREARM, (0.081 if extend else 0.595) * s * X - Z)
        r["arms"].append((s, S, E, G, X))
        r["palms"][s] = (unit(Z + 0.077 * s * X), Y)
    return r


def _dip(chest, t):
    # Solve up from the two fixed rails. The chest variation tilts farther
    # forward and lets the elbows travel slightly wider than the handles.
    tilt = rad(11 + 20 * t if chest else 2 + 8 * t)
    upper = rad(11 + 78 * t if chest else 6 + 74 * t)
    fore = rad(-6 + 16 * t if chest else -2 + 24 * t)
    flare = (0.045 if chest else 0.008) * t
    fore_length = sqrt(FOREARM**2 - flare**2)
    upper_length = sqrt(UPPER**2 - (DIP_WIDTH + flare - 0.195) ** 2)
    elbow = DIP_HEIGHT * Z + fore_length * (cos(fore) * Z - sin(fore) * Y)
    shoulder = elbow + upper_length * (cos(upper) * Z + sin(upper) * Y)
    w = sin(tilt) * Y + cos(tilt) * Z
    f = cos(tilt) * Y - sin(tilt) * Z
    r = _pose(shoulder - 0.528 * w - 0.012 * f, w, f, head=-5 * t if chest else 0)
    # Keep the knees softly bent with both feet suspended behind the grips.
    thigh = rad(4 if chest else 2 - 6 * t)
    shin = rad(52 if chest else 44)
    for s in SIDES:
        grip = V(s * DIP_WIDTH, 0, DIP_HEIGHT)
        r["arms"].append((s, _shoulder(r, s), elbow + (DIP_WIDTH + flare) * s * X, grip, -s * Y))
        h = r["hip"] + 0.1 * s * X
        k = h + 0.451 * (sin(thigh) * Y - cos(thigh) * Z)
        a = k - 0.453 * (sin(shin) * Y + cos(shin) * Z)
        toe, r["soles"][s] = rotate_pair(Y, Z, -65 if chest else -40)
        r["legs"].append((s, h, k, a, toe))
    return r


def _parallel_bars(st):
    for s in SIDES:
        x = s * DIP_WIDTH
        st.rect(V(x, 0, 0.034), Y, 0.068, 0.056, 0.91, st.IRON, be=0.008)
        for end in SIDES:
            y = end * 0.335
            st.rect(V(x, end * 0.421, 0.035), Y, 0.081, 0.07, 0.082, st.GRIP)
            st.rect(V(x, y, DIP_HEIGHT / 2), Z, 0.046, 0.051, DIP_HEIGHT, st.FRAME)
            st.rect(V(x, y, 0.138), Z, 0.048, 0.053, 0.018, st.ACTIVE)
            st.band(V(x, y, DIP_HEIGHT), Y, 0.03, 0.064, st.STEEL)
            st.band(V(x, end * 0.166, DIP_HEIGHT), Y, 0.022, 0.012, st.ACTIVE)
        st.band(V(x, 0, DIP_HEIGHT), Y, 0.018, 0.75, st.CHROME)
        st.band(V(x, 0, DIP_HEIGHT), Y, 0.021, 0.32, st.GRIP)
    for end in SIDES:
        st.rect(V(0, end * 0.335, 0.034), X, 0.048, 0.048, 2 * DIP_WIDTH, st.FRAME, side=Y)


def pose(st, lift, t, side=1, returning=False):
    if lift in ("floorPress", "chestFly", "dumbbellBenchPress", "floorFly", "closeGripBenchPress", "skullCrusher"):
        r = _supine(st, lift, t)
    elif lift in ("overheadPress", "tricepsExtension", "tricepsKickback", "lateralRaise", "arnoldPress", "frontRaise", "uprightRow"):
        r = _weights(st, lift, t, returning)
    elif lift in ("wallPushUp", "wallTricepsExtension"):
        r = _wall(lift, t)
    elif lift in ("chestDip", "tricepsDip"):
        r = _dip(lift == "chestDip", t)
    else:
        r = _plank(lift, t)
    r.update(lift=lift, t=t)
    return r


def equipment(st, r):
    lift = r["lift"]
    if lift in ("chestFly", "dumbbellBenchPress", "closeGripBenchPress", "skullCrusher"):
        st.bench()
    if lift in ("overheadPress", "closeGripBenchPress"):
        st.barbell(r["bar"])
    elif lift == "tricepsExtension":
        st.dumbbell(r["single"], r["bell_axis"], 0.078, side=X)
    elif lift in (
        "floorPress",
        "chestFly",
        "tricepsKickback",
        "lateralRaise",
        "dumbbellBenchPress",
        "floorFly",
        "skullCrusher",
        "arnoldPress",
        "frontRaise",
        "uprightRow",
    ):
        radius = 0.084 if lift == "dumbbellBenchPress" else 0.081 if lift == "arnoldPress" else 0.078
        for s, S, E, G, axis in r["arms"]:
            st.dumbbell(G, axis, radius, side=X if lift in ("tricepsKickback", "skullCrusher") else None)
    elif lift in ("chestDip", "tricepsDip"):
        _parallel_bars(st)
    elif lift in ("wallPushUp", "wallTricepsExtension"):
        st.rect(V(0, WALL + 0.027, 1.30), Z, 1.28, 0.054, 2.604, st.FELT)
        for s in SIDES:
            st.rect(V(s * 0.639, WALL + 0.027, 1.30), Z, 0.019, 0.063, 2.604, st.FRAME)
            st.rect(V(s * 0.637, WALL - 0.005, 1.585), Z, 0.012, 0.004, 0.254, st.ACTIVE, be=0.001)
        st.rect(V(0, WALL - 0.011, 0.039), Z, 1.282, 0.03, 0.068, st.IRON)


def points(r, view):
    lift = r["lift"]
    if lift == "overheadPress":
        return [r["bar"] + s * 1.058 * X for s in SIDES]
    if lift == "closeGripBenchPress":
        return [r["bar"] + s * 1.057 * X for s in SIDES]
    if lift == "tricepsExtension":
        return [r["single"] - 0.142 * r["bell_axis"]]
    if lift in ("chestFly", "lateralRaise", "floorFly"):
        return [G + 0.15 * axis for s, S, E, G, axis in r["arms"]]
    if lift in ("floorPress", "dumbbellBenchPress", "arnoldPress", "uprightRow"):
        return [G + 0.15 * s * axis for s, S, E, G, axis in r["arms"]]
    side = 1 if MOVES[lift]["shots"][view][0] >= 0 else -1
    _s, S, E, G, axis = r["arms"][1 if side == 1 else 0]
    if lift == "tricepsKickback":
        return [G + (0.15 if not view else -0.15) * axis]
    if lift == "skullCrusher":
        if view == 1:
            return [g + 0.15 * ax for _, _, _, g, ax in r["arms"]]
        return [G + 0.15 * axis]
    if lift == "frontRaise":
        return [G + 0.15 * side * axis]
    if lift == "scapularPushUp":
        return [r["hip"] + 0.447 * r["w"] - 0.11 * r["f"] + side * 0.09 * X]
    if lift == "pikePushUp":
        return [r["hip"] + 0.732 * r["w"] + 0.026 * r["f"] + side * 0.075 * X]
    if lift == "wallTricepsExtension":
        return [E + 0.038 * side * X]
    return [S + 0.064 * side * X]
