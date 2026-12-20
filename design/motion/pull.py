"""Pull exercise rigs in the Blue Steel studio.

Motion parameters run from 0 to 1 during the first phase of each rep.
Distances are metres. The shoulder and hip sockets share the studio rig's
proportions. Each move tracks a contact point, weight or moving joint.
"""

from math import acos, atan2, cos, pi, sin, sqrt

from studio import V, X, Y, Z, ik, mix, rad, rotate_pair, unit

SIDES = (-1, 1)
UPPER, FORE = 0.325, 0.321
THIGH, SHIN = 0.451, 0.453
BAR_HEIGHT = 2.35


def _move(angles, phase, cues, shots, muscle="Back"):
    return {"muscle": muscle, "angles": angles, "phase": phase, "cues": cues, "shots": shots}


MOVES = {
    "barbellRow": _move(
        ["Angled", "Front"],
        ["Row", "Lower"],
        ["Pull the bar toward your lower ribs.", "Keep your back steady as you lower."],
        [(57, 15, V(0, 0.136, 0.676), 2.091), (-26, 14, V(0, 0.159, 0.657), 2.43)],
    ),
    "pullUp": _move(
        ["Rear", "Angled"],
        ["Pull", "Lower"],
        ["Draw your elbows down to your sides.", "Lower with control to a full hang."],
        [(154, 9, V(0, 0.035, 1.237), 3.58), (-41, 9, V(0, 0.035, 1.243), 3.6)],
    ),
    "reverseFly": _move(
        ["Rear", "Front"],
        ["Open", "Lower"],
        ["Open your arms with a soft elbow bend.", "Lower slowly and keep your torso still."],
        [(151, 27, V(0, 0.162, 0.653), 2.34), (-23, 20, V(0, 0.208, 0.62), 2.25)],
    ),
    "hammerCurl": _move(
        ["Angled", "Side"],
        ["Curl", "Lower"],
        ["Curl with your palms facing each other.", "Keep your elbows close as you lower."],
        [(30, 11, V(0, 0.06, 0.9), 2.49), (-72, 10, V(0, 0.08, 0.91), 2.49)],
        "Biceps",
    ),
    "shrug": _move(
        ["Front", "Rear"],
        ["Lift", "Lower"],
        ["Lift your shoulders straight up.", "Let them settle without rolling."],
        [(19, 10, V(0, 0.04, 0.9), 2.47), (-145, 13, V(0, 0.02, 0.9), 2.48)],
    ),
    "pullover": _move(
        ["Side", "Overhead"],
        ["Reach", "Return"],
        ["Ease the weight back with soft elbows.", "Bring it back above your chest."],
        [(71, 16, V(0, -0.015, 0.568), 2.17), (-17, 61, V(0.045, 0.08, 0.58), 2.72)],
    ),
    "pronePull": _move(
        ["Overhead", "Angled"],
        ["Pull", "Reach"],
        ["Draw your elbows toward your ribs.", "Reach forward with your neck relaxed."],
        [(180, 68, V(0, -0.075, 0.135), 3.00), (62, 31, V(0, -0.003, 0.124), 2.68)],
    ),
    "reverseSnowAngel": _move(
        ["Overhead", "Angled"],
        ["Sweep", "Return"],
        ["Sweep your arms toward your hips.", "Reach overhead with your ribs down."],
        [(180, 69, V(0, -0.077, 0.147), 3.00), (64, 38, V(0, 0.01, 0.10), 2.77)],
    ),
    "proneT": _move(
        ["Angled", "Overhead"],
        ["Lift", "Lower"],
        ["Raise your arms in a T, thumbs up.", "Lower gently and keep your gaze down."],
        [(128, 23, V(0, -0.111, 0.199), 2.42), (180, 69, V(0, -0.28, 0.15), 2.53)],
    ),
    "selfResistedCurl": _move(
        ["Front", "Side"],
        ["Curl", "Lower"],
        ["Curl against gentle hand pressure.", "Lower slowly, then switch arms."],
        [(-24, 11, V(0, 0.047, 0.90), 2.49), (-72, 9, V(0, 0.072, 0.90), 2.49)],
        "Biceps",
    ),
    "floorRow": _move(
        ["Side", "Angled"],
        ["Lift", "Lower"],
        ["Press your elbows down to lift your chest.", "Ease your upper back to the floor."],
        [(69, 18, V(0, 0.055, 0.257), 1.95), (-34, 39, V(0, 0.055, 0.252), 2.0)],
    ),
    "swimmer": _move(
        ["Side", "Overhead"],
        ["Lift", "Lower"],
        ["Lift one arm and the opposite leg.", "Lower with control, then switch sides."],
        [(-66, 16, V(0, -0.06, 0.168), 2.76), (180, 63, V(0, -0.071, 0.16), 2.96)],
    ),
    "birdDog": _move(
        ["Side", "Angled"],
        ["Reach", "Return"],
        ["Extend one arm and the opposite leg.", "Keep hips level. Return and switch sides."],
        [(82, 15, V(0, -0.094, 0.39), 2.65), (-54, 20, V(0, -0.072, 0.38), 2.47)],
    ),
    "proneY": _move(
        ["Angled", "Overhead"],
        ["Lift", "Lower"],
        ["Reach into a wide Y with thumbs up.", "Lower without shrugging your shoulders."],
        [(128, 24, V(0, 0.035, 0.185), 2.69), (180, 69, V(0, -0.149, 0.15), 2.85)],
    ),
}


def _floor_pose(hip, tilt, head=0):
    facing, up = rotate_pair(Y, Z, -tilt)
    hf, hw = rotate_pair(facing, up, -head)
    return {
        "hip": hip,
        "f": facing,
        "w": up,
        "hf": hf,
        "hw": hw,
        "legs": [],
        "arms": [],
        "soles": {},
        "palms": {},
    }


def _hinge(st, lift, t):
    r = st.rig("row", 0)
    if lift == "reverseFly":
        # Nearly horizontal torso. The arms arc in a single plane.
        r["f"], r["w"] = rotate_pair(Y, Z, -71)
        r["hf"], r["hw"] = rotate_pair(r["f"], r["w"], 4)
    r["arms"] = []
    for s in SIDES:
        shoulder = r["hip"] + 0.195 * s * X + 0.528 * r["w"] + (0.026 - 0.035 * t) * r["f"]
        if lift == "barbellRow":
            start = r["hip"] + 0.528 * r["w"] + 0.026 * r["f"] + 0.034 * Y - 0.620 * Z
            finish = r["hip"] + 0.327 * r["w"] + 0.148 * r["f"]
            r["bar"] = mix(start, finish, t)
            grip = r["bar"] + s * 0.308 * X
            elbow = ik(shoulder, grip, UPPER, FORE, 0.35 * s * X - Y - 0.1 * Z)
            axis = X
        else:
            theta = rad(-5 + 93 * t)
            grip = shoulder + 0.632 * (sin(theta) * s * X - cos(theta) * Z) - 0.014 * Y
            elbow = ik(shoulder, grip, UPPER, FORE, -Y)
            axis = Y
        r["arms"].append((s, shoulder, elbow, grip, axis))
    return r


def _pull_up(t):
    # The frame and grips stay fixed as the torso moves up and behind the bar.
    shoulder_line = V(0, -0.023 - 0.127 * t, BAR_HEIGHT - 0.615 + 0.522 * t)
    r = _floor_pose(V(0, 0, 0), -2 - 9 * t, 1)
    r["hip"] = shoulder_line - (0.553 - 0.036 * t) * r["w"] - 0.009 * r["f"]
    for s in SIDES:
        shoulder = shoulder_line + 0.195 * s * X
        grip = V(0.354 * s, 0, BAR_HEIGHT)
        elbow = ik(shoulder, grip, UPPER, FORE, 0.62 * s * X - 0.49 * Y - 1.4 * Z)
        r["arms"].append((s, shoulder, elbow, grip, X))
        hip = r["hip"] + 0.10 * s * X
        knee = hip + THIGH * unit(0.136 * Y - Z)
        ankle = knee + SHIN * unit(-0.42 * Y - Z)
        toe, r["soles"][s] = rotate_pair(Y, Z, -38)
        r["legs"].append((s, hip, knee, ankle, toe))
    return r


def _standing(st, lift, t):
    r = st.rig("curl", t)
    r["arms"] = []
    if lift == "selfResistedCurl":
        # The top palm stays in contact as the working hand turns through the arc.
        shoulder = r["hip"] + 0.528 * r["w"] + 0.012 * r["f"]
        working = shoulder - 0.195 * X
        elbow = working + UPPER * unit(-0.086 * X + 0.193 * Y - Z)
        horizontal = unit(0.58 * X + Y)
        angle = rad(53 + 60 * t)
        forward = sin(angle) * horizontal - cos(angle) * Z
        normal = cos(angle) * horizontal + sin(angle) * Z
        hand = elbow + FORE * forward
        pressing = hand + 0.052 * normal
        other = shoulder + 0.195 * X + 0.029 * Y
        other_elbow = ik(other, pressing, UPPER, FORE, 0.37 * X + 0.45 * Y - Z)
        r["arms"] = [
            (-1, working, elbow, hand, X),
            (1, other, other_elbow, pressing, Y),
        ]
        r["palms"] = {-1: (forward, normal), 1: (-X + 0.07 * Y, -normal)}
        return r
    for s in SIDES:
        shoulder = r["hip"] + 0.195 * s * X + 0.528 * r["w"] + 0.012 * r["f"]
        if lift == "shrug":
            shoulder += (0.075 * t - 0.014) * Z
            elbow = shoulder + UPPER * unit(0.165 * s * X - Z)
            grip = elbow + FORE * unit(0.145 * s * X + 0.056 * Y - Z)
            axis = Y
        else:
            elbow = shoulder + UPPER * unit(0.199 * s * X + 0.044 * Y - Z)
            a = rad(9 + 119 * t)
            grip = elbow + FORE * unit(0.072 * s * X + sin(a) * Y - cos(a) * Z)
            # Thumb end of the handle turns with the forearm.
            axis = cos(a) * Y + sin(a) * Z
        r["arms"].append((s, shoulder, elbow, grip, axis))
    return r


def _pullover(st, t):
    r = st.rig("bench", 0)
    r["arms"] = []
    shoulder_line = r["hip"] + 0.528 * r["w"] + 0.012 * r["f"]
    angle = rad(-8 + 86 * t)
    grip_center = shoulder_line + 0.61 * (cos(angle) * Z - sin(angle) * Y)
    axis = cos(0.50 * angle) * Z - sin(0.50 * angle) * Y
    r["bell"] = (grip_center - 0.044 * axis, axis)
    for s in SIDES:
        shoulder = shoulder_line + 0.195 * s * X
        grip = grip_center + 0.054 * s * X
        elbow = ik(shoulder, grip, UPPER, FORE, 0.9 * s * X - 0.43 * Y - 0.35 * Z)
        r["arms"].append((s, shoulder, elbow, grip, axis))
    return r


def _supine_row(t):
    r = _floor_pose(V(0, 0.11, 0.136 + 0.007 * t), -90 + 11 * t, 0)
    for s in SIDES:
        hip = r["hip"] + 0.10 * s * X
        ankle = V(s * 0.169, 0.604, 0.104)
        knee = ik(hip, ankle, THIGH, SHIN, Z + 0.064 * s * X)
        r["legs"].append((s, hip, knee, ankle, unit(Y + 0.14 * s * X)))

        # The elbow is the point of support. Follow the humerus through a
        # short arc to move the shoulder while the hips and elbows stay down.
        elbow = V(s * 0.434, -0.221, 0.047)
        shoulder = r["hip"] + 0.528 * r["w"] + s * (0.195 + 0.026 * t) * X
        rise = shoulder[2] - elbow[2]
        reach = shoulder[0] - elbow[0]
        shoulder[1] = elbow[1] - sqrt(UPPER**2 - rise**2 - reach**2)
        hand = elbow + FORE * unit(Z - 0.06 * s * X)
        r["arms"].append((s, shoulder, elbow, hand, Y))
    return r


def _prone_leg(r, s, lift):
    hip = r["hip"] + s * 0.10 * X
    a = rad(-6.6 + 11.9 * lift)
    b = rad(1.28 + 8.12 * lift)
    knee = hip + THIGH * (sin(a) * Z - cos(a) * Y)
    ankle = knee + SHIN * (sin(b) * Z - cos(b) * Y)
    toe, r["soles"][s] = rotate_pair(Y, Z, -143 - 4 * lift)
    r["legs"].append((s, hip, knee, ankle, toe))


def _reach(s, angle, height):
    """Arm direction at a given sweep and elevation from the floor."""
    a, h = rad(angle), rad(height)
    return cos(h) * (cos(a) * s * X + sin(a) * Y) + sin(h) * Z


def _sweep(t):
    # The fingertips travel over two metres. Reserve a short acceleration
    # at each end of the sweep and hold a steady arc speed in between.
    position = acos(1 - 2 * t) / pi
    ramp = 0.06
    edge = min(position, 1 - position)
    distance = edge**2 / (2 * ramp) if edge < ramp else edge - ramp / 2
    distance /= 1 - ramp
    return distance if position <= 0.5 else 1 - distance


def _prone(lift, t):
    r = _floor_pose(V(0, -0.126, 0.135), 89.5)
    for s in SIDES:
        swimmer = lift == "swimmer"
        _prone_leg(r, s, t if swimmer and s < 0 else 0)
        active = 0 if swimmer and s < 0 else t
        shoulder = r["hip"] + 0.195 * s * X + 0.528 * Y + (0.018 * active - 0.008) * Z
        if lift == "pronePull":
            upper = _reach(s, 79 - 118 * t, -3 + 12 * t)
            fore = _reach(s, 88 - 12 * t, -3)
            face = -Z
        else:
            if lift == "reverseSnowAngel":
                # Maintain the hover as both hands sweep from head to hips.
                yaw = 78 - 153 * _sweep(t)
                height = -2.5 + 2 * sin(pi * t)
            elif swimmer:
                yaw = 82
                height = -6.5 + 14.2 * active
            else:
                yaw = 0 if lift == "proneT" else 45
                height = -4.2 + 13.0 * t
            upper = _reach(s, yaw - 5, height)
            fore = _reach(s, yaw + 5, height)
            face = _reach(s, yaw + 95, 0) if lift in ("proneT", "proneY") else -Z
        elbow = shoulder + UPPER * upper
        hand = elbow + FORE * fore
        r["arms"].append((s, shoulder, elbow, hand, face))
        r["palms"][s] = (fore, face)
    return r


def _bird_dog(t):
    # The support knee and opposite palm remain fixed to the floor. The
    # moving hand and ankle travel in opposite directions without hip roll.
    r = _floor_pose(V(0, -0.193, 0.512), 76, 4)
    r["kneePoles"] = {}
    for s in SIDES:
        hip = r["hip"] + s * 0.10 * X
        leg = t if s < 0 else 0
        a = rad(89 * leg)
        b = rad(5.1 - 2.25 * leg)
        knee = hip - THIGH * (sin(a) * Y + cos(a) * Z)
        r["kneePoles"][s] = cos(a) * Y - sin(a) * Z
        ankle = knee + SHIN * (sin(b) * Z - cos(b) * Y)
        toe, r["soles"][s] = rotate_pair(Y, Z, -143 + 25 * leg)
        r["legs"].append((s, hip, knee, ankle, toe))

        arm = t if s > 0 else 0
        shoulder = r["hip"] + 0.528 * r["w"] + 0.195 * s * X
        drop = shoulder[2] - 0.027
        angle = mix(atan2(0.114, drop), rad(91), arm)
        distance = mix(sqrt(0.114**2 + drop**2), 0.644, arm)
        hand = shoulder + distance * (sin(angle) * Y - cos(angle) * Z)
        elbow = ik(shoulder, hand, UPPER, FORE, -cos(angle) * Y - sin(angle) * Z)
        r["arms"].append((s, shoulder, elbow, hand, X))
        r["palms"][s] = (Y, -Z)
    return r


def pose(st, lift, t):
    if lift in ("barbellRow", "reverseFly"):
        r = _hinge(st, lift, t)
    elif lift == "pullUp":
        r = _pull_up(t)
    elif lift in ("hammerCurl", "shrug", "selfResistedCurl"):
        r = _standing(st, lift, t)
    elif lift == "pullover":
        r = _pullover(st, t)
    elif lift == "floorRow":
        r = _supine_row(t)
    elif lift == "birdDog":
        r = _bird_dog(t)
    elif lift in MOVES:
        r = _prone(lift, t)
    else:
        raise ValueError(f"No pull exercise named {lift}")
    r["lift"], r["t"] = lift, t
    return r


def points(r, view):
    """Track the moving load, or an anatomical landmark for bodyweight work."""
    lift, arms = r["lift"], r["arms"]
    if lift == "barbellRow":
        return [r["bar"] + s * 1.057 * X for s in SIDES]
    if lift == "pullover":
        center, axis = r["bell"]
        return [center + 0.15 * axis]
    if lift in ("hammerCurl", "reverseFly", "shrug"):
        selected = arms[:1] if lift == "hammerCurl" and view == 1 else arms
        end = -0.152 if (lift, view) in (("reverseFly", 0), ("shrug", 1)) else 0.152
        return [g + end * axis for _, _, _, g, axis in selected]
    if lift == "selfResistedCurl":
        return [arms[0][3]]
    if lift in ("swimmer", "birdDog"):
        return [arms[1][3], r["legs"][0][3]]
    if lift in ("floorRow", "pullUp"):
        return [arms[1 - view][1]]
    return [arm[3] for arm in arms]


def _station(st):
    # Freestanding steel uprights and a fixed overhead bar with grip bands.
    for s in SIDES:
        x = 0.708 * s
        st.rect(V(x, 0.08, 0.041), Y, 0.078, 0.070, 1.06, st.IRON, be=0.008)
        for y in (-0.422, 0.582):
            st.rect(V(x, y, 0.041), Y, 0.095, 0.082, 0.082, st.GRIP, be=0.006)
        st.rect(V(x, 0.155, BAR_HEIGHT / 2 + 0.024), Z, 0.063, 0.071, BAR_HEIGHT, st.FRAME)
        st.rect(V(x, 0.155, 0.168), Z, 0.064, 0.072, 0.018, st.ACTIVE)
        st.rect(V(x, 0.07, BAR_HEIGHT), Y, 0.068, 0.072, 0.249, st.IRON)
        st.band(V(x, 0, BAR_HEIGHT), X, 0.025, 0.074, st.STEEL, side=Y)
        st.band(V(s * 0.354, 0, BAR_HEIGHT), X, 0.019, 0.288, st.GRIP, side=Y)
        for d in (0.207, 0.501):
            st.band(V(s * d, 0, BAR_HEIGHT), X, 0.020, 0.012, st.ACTIVE, side=Y)
    st.band(BAR_HEIGHT * Z, X, 0.016, 1.42, st.CHROME, side=Y)


def equipment(st, r):
    lift = r["lift"]
    if lift == "barbellRow":
        st.barbell(r["bar"])
    elif lift == "pullUp":
        _station(st)
    elif lift == "pullover":
        st.bench()
        st.dumbbell(*r["bell"], radius=0.092, side=X)
    elif lift in ("reverseFly", "hammerCurl", "shrug"):
        for _, _, _, grip, axis in r["arms"]:
            st.dumbbell(grip, axis, radius=0.078 if lift == "reverseFly" else 0.083, side=X)
