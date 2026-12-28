"""Pull exercise rigs in the Blue Steel studio.

Motion parameters run from 0 to 1 during the first phase of each rep.
Distances are metres. The shoulder and hip sockets share the studio rig's
proportions. Each move tracks a contact point, weight or moving joint.
"""

from math import acos, atan2, cos, pi, sin, sqrt

import numpy as np

from studio import V, X, Y, Z, across, ik, mix, rad, rotate_pair, unit

SIDES = (-1, 1)
UPPER, FORE = 0.325, 0.321
THIGH, SHIN = 0.451, 0.453
BAR_HEIGHT = 2.35


def _move(angles, phase, cues, shots, primary, secondary=(), muscle="Back", radius=None, sides=None):
    move = {
        "muscle": muscle,
        "primary": primary,
        "secondary": secondary,
        "angles": angles,
        "phase": phase,
        "cues": cues,
        "shots": shots,
    }
    if radius is not None:
        move["radius"] = radius
    if sides is not None:
        move["sides"] = sides
    return move


MOVES = {
    "barbellRow": _move(
        ["Angled", "Side"],
        ["Row", "Lower"],
        ["Pull the bar toward your lower ribs.", "Keep your back steady as you lower."],
        [(122, 20, V(0, 0.12, 0.68), 2.22), (-58, 14, V(0, 0.14, 0.67), 2.25)],
        primary=("lats", "upper_back"),
        secondary=("rear_delts", "biceps", "lower_back", "forearms"),
    ),
    "pullUp": _move(
        ["Rear", "Angled"],
        ["Pull", "Lower"],
        ["Draw your elbows down to your sides.", "Lower with control to a full hang."],
        [(154, 9, V(0, 0.035, 1.237), 3.58), (-41, 9, V(0, 0.035, 1.243), 3.6)],
        primary=("lats", "upper_back"),
        secondary=("biceps", "rear_delts", "forearms"),
    ),
    "reverseFly": _move(
        ["Rear", "Front"],
        ["Open", "Lower"],
        ["Open your arms with a soft elbow bend.", "Lower slowly and keep your torso still."],
        [(151, 27, V(0, 0.162, 0.653), 2.34), (-23, 20, V(0, 0.208, 0.62), 2.25)],
        primary=("rear_delts", "upper_back"),
        secondary=("traps",),
    ),
    "hammerCurl": _move(
        ["Angled", "Side"],
        ["Curl", "Lower"],
        ["Curl with your palms facing each other.", "Keep your elbows close as you lower."],
        [(30, 11, V(0, 0.06, 0.9), 2.49), (-72, 10, V(0, 0.08, 0.91), 2.49)],
        primary=("biceps",),
        secondary=("forearms",),
        muscle="Biceps",
    ),
    "shrug": _move(
        ["Front", "Rear"],
        ["Lift", "Lower"],
        ["Lift your shoulders straight up.", "Let them settle without rolling."],
        [(19, 10, V(0, 0.04, 0.9), 2.47), (-145, 13, V(0, 0.02, 0.9), 2.48)],
        primary=("traps",),
        secondary=("upper_back", "forearms"),
    ),
    "pullover": _move(
        ["Side", "Overhead"],
        ["Reach", "Return"],
        ["Ease the weight back with soft elbows.", "Bring it back above your chest."],
        [(71, 16, V(0, -0.015, 0.568), 2.17), (-17, 61, V(0.045, 0.08, 0.58), 2.72)],
        primary=("lats", "pectorals"),
        secondary=("triceps", "abs"),
    ),
    "pronePull": _move(
        ["Overhead", "Angled"],
        ["Pull", "Reach"],
        ["Draw your elbows toward your ribs.", "Reach forward with your neck relaxed."],
        [(180, 68, V(0, -0.075, 0.135), 3.00), (62, 31, V(0, -0.003, 0.124), 2.68)],
        primary=("lats", "upper_back"),
        secondary=("traps", "rear_delts", "lower_back"),
    ),
    "reverseSnowAngel": _move(
        ["Overhead", "Angled"],
        ["Sweep", "Return"],
        ["Sweep your arms toward your hips.", "Reach overhead with your ribs down."],
        [(180, 69, V(0, -0.077, 0.147), 3.00), (64, 38, V(0, 0.01, 0.10), 2.77)],
        primary=("upper_back", "rear_delts"),
        secondary=("traps", "lats", "lower_back"),
    ),
    "proneT": _move(
        ["Angled", "Overhead"],
        ["Lift", "Lower"],
        ["Raise your arms in a T, thumbs up.", "Lower gently and keep your gaze down."],
        [(128, 23, V(0, -0.111, 0.199), 2.42), (180, 69, V(0, -0.28, 0.15), 2.53)],
        primary=("rear_delts", "upper_back"),
        secondary=("traps", "lower_back"),
    ),
    "selfResistedCurl": _move(
        ["Front", "Side"],
        ["Curl", "Lower"],
        ["Curl against gentle hand pressure.", "Lower slowly, then switch arms."],
        [(-24, 11, V(0, 0.047, 0.90), 2.49), (-72, 9, V(0, 0.072, 0.90), 2.49)],
        primary=("biceps",),
        secondary=("forearms",),
        muscle="Biceps",
        sides="left",
    ),
    "floorRow": _move(
        ["Side", "Angled"],
        ["Lift", "Lower"],
        ["Press your elbows down to lift your chest.", "Ease your upper back to the floor."],
        [(69, 18, V(0, 0.055, 0.257), 1.95), (-34, 39, V(0, 0.055, 0.252), 2.0)],
        primary=("upper_back", "lats"),
        secondary=("rear_delts", "biceps"),
    ),
    "swimmer": _move(
        ["Side", "Overhead"],
        ["Lift", "Lower"],
        ["Lift one arm and the opposite leg.", "Lower with control, then switch sides."],
        [(-66, 16, V(0, -0.06, 0.168), 2.76), (180, 63, V(0, -0.071, 0.16), 2.96)],
        primary=("lower_back", "glutes"),
        secondary=("upper_back", "rear_delts", "hamstrings"),
        sides={
            "lower_back": "both",
            "glutes": "left",
            "hamstrings": "left",
            "upper_back": "right",
            "rear_delts": "right",
        },
    ),
    "birdDog": _move(
        ["Side", "Angled"],
        ["Reach", "Return"],
        ["Extend one arm and the opposite leg.", "Keep hips level. Return and switch sides."],
        [(82, 15, V(0, -0.094, 0.39), 2.65), (-54, 24, V(0, -0.072, 0.38), 2.50)],
        primary=("lower_back", "glutes"),
        secondary=("abs", "upper_back", "rear_delts", "hamstrings"),
        sides={
            "lower_back": "both",
            "abs": "both",
            "glutes": "left",
            "hamstrings": "left",
            "upper_back": "right",
            "rear_delts": "right",
        },
    ),
    "proneY": _move(
        ["Angled", "Overhead"],
        ["Lift", "Lower"],
        ["Reach into a wide Y with thumbs up.", "Lower without shrugging your shoulders."],
        [(128, 24, V(0, 0.035, 0.185), 2.69), (180, 69, V(0, -0.149, 0.15), 2.85)],
        primary=("traps", "upper_back"),
        secondary=("rear_delts", "lower_back"),
    ),
    "chinUp": _move(
        ["Front", "Rear"],
        ["Pull", "Lower"],
        [
            "Pull with palms facing you, driving elbows down in front.",
            "Lower under control to a full straight-arm hang.",
        ],
        [(24, 9, V(0, 0.04, 1.24), 3.56), (-134, 10, V(0, 0.04, 1.24), 3.58)],
        primary=("lats", "biceps"),
        secondary=("upper_back", "rear_delts", "forearms"),
        muscle="Biceps",
        radius=0.678,
    ),
    "singleArmRow": _move(
        ["Side", "Rear"],
        ["Row", "Lower"],
        [
            "Brace on your front thigh and row the weight to your hip.",
            "Lower with a steady back, then switch arms.",
        ],
        [(78, 13, V(0, 0.04, 0.72), 2.25), (132, 20, V(0, 0.04, 0.72), 2.28)],
        primary=("lats", "upper_back"),
        secondary=("rear_delts", "biceps", "forearms", "lower_back"),
        radius=0.68,
        sides={
            "lats": "right",
            "upper_back": "right",
            "rear_delts": "right",
            "biceps": "right",
            "forearms": "right",
            "lower_back": "both",
        },
    ),
    "rearDeltRow": _move(
        ["Rear", "Side"],
        ["Row", "Lower"],
        [
            "Pull your elbows wide to shoulder height, squeezing upper back.",
            "Lower smoothly while keeping your torso still.",
        ],
        [(148, 22, V(0, 0.12, 0.68), 2.30), (-68, 15, V(0, 0.10, 0.68), 2.25)],
        primary=("rear_delts", "upper_back"),
        secondary=("traps", "biceps", "forearms"),
        radius=0.64,
    ),
    "superman": _move(
        ["Side", "Rear"],
        ["Lift", "Lower"],
        [
            "Lift your chest, arms and legs together off the floor.",
            "Lower smoothly and keep your neck neutral.",
        ],
        [(76, 14, V(0, -0.02, 0.22), 2.75), (-132, 26, V(0, -0.02, 0.22), 2.75)],
        primary=("lower_back", "glutes"),
        secondary=("hamstrings", "upper_back", "rear_delts"),
        radius=0.82,
    ),
    "concentrationCurl": _move(
        ["Front", "Angled"],
        ["Curl", "Lower"],
        [
            "Brace your elbow against your inner thigh as you curl.",
            "Lower to full extension, then switch arms.",
        ],
        [(16, 15, V(0, 0.36, 0.62), 2.15), (62, 16, V(0, 0.36, 0.62), 2.20)],
        primary=("biceps",),
        secondary=("forearms",),
        muscle="Biceps",
        radius=0.85,
        sides="right",
    ),
    "reverseCurl": _move(
        ["Angled", "Side"],
        ["Curl", "Lower"],
        [
            "Curl with palms facing down and wrists straight.",
            "Lower slowly while keeping your elbows tucked.",
        ],
        [(32, 11, V(0, 0.06, 0.90), 2.49), (-74, 10, V(0, 0.08, 0.90), 2.49)],
        primary=("forearms", "biceps"),
        secondary=(),
        muscle="Biceps",
        radius=0.58,
    ),
    "crossBodyCurl": _move(
        ["Front", "Angled"],
        ["Curl", "Lower"],
        [
            "Curl one weight diagonally across your chest to the opposite shoulder.",
            "Lower with control, then switch arms.",
        ],
        [(12, 11, V(0, 0.05, 0.90), 2.49), (52, 12, V(0, 0.06, 0.90), 2.49)],
        primary=("biceps",),
        secondary=("forearms",),
        muscle="Biceps",
        radius=0.58,
        sides="right",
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
    elif lift == "rearDeltRow":
        r["f"], r["w"] = rotate_pair(Y, Z, -64)
        r["hf"], r["hw"] = rotate_pair(r["f"], r["w"], 6)
    r["arms"] = []
    for s in SIDES:
        retract_x = -0.008 * t * s * X
        depress = -0.012 * t * r["w"] if lift == "barbellRow" else 0
        shoulder = r["hip"] + 0.195 * s * X + retract_x + 0.528 * r["w"] + depress + (0.026 - 0.038 * t) * r["f"]
        if lift == "barbellRow":
            start = r["hip"] + 0.528 * r["w"] + 0.026 * r["f"] + 0.020 * Y - 0.634 * Z
            finish = r["hip"] + 0.327 * r["w"] + 0.148 * r["f"]
            r["bar"] = mix(start, finish, t)
            grip = r["bar"] + s * 0.308 * X
            elbow = ik(shoulder, grip, UPPER, FORE, 0.35 * s * X - Y - 0.1 * Z)
            axis = X
        elif lift == "rearDeltRow":
            # Pull elbows high and wide perpendicular to torso with forearms vertical.
            abduct = rad(10 + 92 * t)
            upper = unit(sin(abduct) * s * X + (0.04 - 0.22 * t) * Y - cos(abduct) * Z)
            elbow = shoulder + UPPER * upper
            fore = unit((0.04 + 0.04 * t) * s * X + (-0.04 + 0.16 * t) * Y - Z)
            grip = elbow + FORE * fore
            axis = unit(X - 0.08 * s * Y)
        else:
            theta = rad(-5 + 93 * t)
            grip = shoulder + 0.632 * (sin(theta) * s * X - cos(theta) * Z) - 0.014 * Y
            elbow = ik(shoulder, grip, UPPER, FORE, -Y)
            axis = Y
        r["arms"].append((s, shoulder, elbow, grip, axis))
    return r


def _pull_up(t, chin=False):
    # The frame and grips stay fixed as the torso moves up and behind the bar.
    if chin:
        shoulder_line = V(0, -0.023 - 0.122 * t, BAR_HEIGHT - 0.642 + 0.542 * t)
        r = _floor_pose(V(0, 0, 0), -2 - 6 * t, 1)
        r["hip"] = shoulder_line - (0.558 - 0.042 * t) * r["w"] - 0.009 * r["f"]
    else:
        shoulder_line = V(0, -0.023 - 0.127 * t, BAR_HEIGHT - 0.624 + 0.531 * t)
        r = _floor_pose(V(0, 0, 0), -2 - 9 * t, 1)
        r["hip"] = shoulder_line - (0.558 - 0.044 * t) * r["w"] - 0.009 * r["f"]
    for s in SIDES:
        shoulder = shoulder_line + 0.195 * s * X
        grip = V((0.215 if chin else 0.354) * s, 0, BAR_HEIGHT)
        pole = (
            0.15 * s * X + 0.95 * Y - 0.8 * Z
            if chin
            else 0.62 * s * X - 0.49 * Y - 1.4 * Z
        )
        elbow = ik(shoulder, grip, UPPER, FORE, pole)
        r["arms"].append((s, shoulder, elbow, grip, -X if chin else X))
        hip = r["hip"] + 0.10 * s * X
        knee = hip + THIGH * unit(0.136 * Y - Z)
        ankle = knee + SHIN * unit(-0.42 * Y - Z)
        toe, r["soles"][s] = rotate_pair(Y, Z, -38)
        r["legs"].append((s, hip, knee, ankle, toe))
    return r


def _single_arm_row(t):
    # Athletic staggered hinge: left palm braced on front thigh, right arm rows.
    r = _floor_pose(V(0, -0.10, 0.85), 55, -7)
    feet = {
        -1: (V(-0.16, 0.25, 0.104), unit(Y - 0.10 * X), Y - 0.08 * X),
        1: (V(0.18, -0.50, 0.104), unit(Y + 0.12 * X), Y + 0.10 * X),
    }
    for s in SIDES:
        hip = r["hip"] + 0.10 * s * X
        ankle, toe, pole = feet[s]
        knee = ik(hip, ankle, THIGH, SHIN, pole)
        r["legs"].append((s, hip, knee, ankle, toe))

    # Left bracing arm rests cleanly on top of the distal left thigh.
    _, h_l, k_l, _, _ = r["legs"][0]
    u_l = unit(k_l - h_l)
    thigh_up = across(u_l, Z)
    brace = mix(h_l, k_l, 0.80) + 0.098 * thigh_up
    s_l = r["hip"] - 0.195 * X + 0.528 * r["w"] + 0.012 * r["f"]
    e_l = ik(s_l, brace, UPPER, FORE, -0.60 * X - 0.45 * Y + 0.15 * Z)
    r["arms"].append((-1, s_l, e_l, brace, X))
    r["palms"][-1] = (unit(u_l + 0.35 * X), -thigh_up)

    # Right working arm hangs straight under the shoulder and rows back to the hip
    # with scapular retraction and depression.
    s_r = r["hip"] + (0.195 - 0.008 * t) * X + (0.528 - 0.012 * t) * r["w"] + (0.026 - 0.040 * t) * r["f"]
    grip = s_r + 0.088 * X + (0.022 - 0.192 * t) * Y + (-0.638 + 0.463 * t) * Z
    e_r = ik(s_r, grip, UPPER, FORE, (0.16 + 0.24 * t**2) * X - 0.12 * Z - Y)
    r["arms"].append((1, s_r, e_r, grip, unit(Y - 0.05 * X)))
    return r


def _concentration_curl(t):
    # Seated near the front of the bench: left hand braces on left thigh while
    # the right elbow stays anchored against the inner right thigh.
    r = _floor_pose(V(0, 0.34, 0.525), 43, 12)
    for s in SIDES:
        hip = r["hip"] + 0.10 * s * X
        ankle = V(s * 0.36, 0.78, 0.104)
        knee = ik(hip, ankle, THIGH, SHIN, Z + 0.38 * s * X + 0.15 * Y)
        r["legs"].append((s, hip, knee, ankle, unit(Y + 0.24 * s * X)))

    # Left forearm rests along the top of the left thigh with the open hand draped over the knee.
    _, h_l, k_l, _, _ = r["legs"][0]
    u_l = unit(k_l - h_l)
    up_l = across(u_l, Z)
    s_l = r["hip"] - 0.195 * X + 0.528 * r["w"] + 0.012 * r["f"]
    target_el = mix(h_l, k_l, 0.58) + 0.120 * up_l - 0.045 * X
    e_l = s_l + UPPER * unit(target_el - s_l)
    fore_l = unit(-0.16 * X + 0.975 * Y - 0.15 * Z)
    brace = e_l + FORE * fore_l
    r["arms"].append((-1, s_l, e_l, brace, X))
    r["palms"][-1] = (fore_l, -up_l)

    # Right elbow is fixed snugly against the inner right thigh; forearm hangs
    # cleanly in the center gap between the legs and curls up toward the shoulder.
    _, h_r, k_r, _, _ = r["legs"][1]
    u_r = unit(k_r - h_r)
    up_r = across(u_r, Z)
    in_r = unit(np.cross(up_r, u_r))
    s_r = r["hip"] + 0.195 * X + 0.528 * r["w"] + 0.012 * r["f"]
    target_e = mix(h_r, k_r, 0.78) + 0.108 * in_r + 0.015 * up_r
    e_r = s_r + UPPER * unit(target_e - s_r)
    a = rad(4 + 128 * t)
    fore = unit((-0.26 + 0.18 * t) * X + sin(a) * Y - cos(a) * Z)
    grip = e_r + FORE * fore
    axis = across(fore, unit(X + 0.20 * Y))
    r["arms"].append((1, s_r, e_r, grip, axis))
    return r


def _standing(st, lift, t, side, returning):
    r = st.rig("curl", t)
    r["arms"] = []
    if lift == "selfResistedCurl":
        # The top palm stays in contact as the working hand turns through the arc.
        shoulder = r["hip"] + 0.528 * r["w"] + 0.012 * r["f"]
        working = shoulder - 0.195 * X
        elbow = working + UPPER * unit(-0.086 * X + 0.193 * Y - Z)
        horizontal = unit(0.58 * X + Y)
        angle = rad(46 + 76 * t)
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
            shoulder += (0.084 * t - 0.016) * Z - 0.008 * t * s * X - 0.010 * t * Y
            elbow = shoulder + UPPER * unit(0.165 * s * X - Z)
            grip = elbow + FORE * unit(0.145 * s * X + 0.056 * Y - Z)
            axis = Y
        elif lift == "reverseCurl":
            elbow = shoulder + UPPER * unit(0.185 * s * X + (0.10 + 0.03 * t) * Y - Z)
            a = rad(12 + 120 * t)
            grip = elbow + FORE * unit(0.085 * s * X + sin(a) * Y - cos(a) * Z)
            # Pronated grip: palms face down and knuckles face up through the curl.
            axis = unit(-X - 0.14 * s * Y)
        elif lift == "crossBodyCurl":
            # Keep both hands on the bells. Allow the working elbow to come
            # forward as the thumb travels across the sternum.
            u = t if s == side else 0
            out = s * X
            shoulder += 0.035 * u * Y
            elbow = shoulder + UPPER * unit((0.199 - 0.36 * u) * out + (0.044 + 0.39 * u) * Y - Z)
            a = rad(9 + 122 * u)
            phi = rad(60 * u + (3 if returning else 0) * sin(pi * u))
            horiz = -sin(phi) * out + cos(phi) * Y
            grip = elbow + FORE * unit(0.072 * (1 - u) * out + sin(a) * horiz - cos(a) * Z)
            axis = unit(cos(a) * horiz + sin(a) * Z)
        else:
            elbow = shoulder + UPPER * unit(0.199 * s * X + (0.044 + 0.024 * t) * Y - Z)
            a = rad(8 + 126 * t)
            grip = elbow + FORE * unit(0.072 * s * X + sin(a) * Y - cos(a) * Z)
            # Thumb end of the handle turns with the forearm.
            axis = cos(a) * Y + sin(a) * Z
        r["arms"].append((s, shoulder, elbow, grip, axis))
    return r


def _pullover(st, t):
    r = st.rig("bench", 0)
    r["arms"] = []
    shoulder_line = r["hip"] + (0.528 + 0.016 * t) * r["w"] + 0.012 * r["f"]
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
    r = _floor_pose(V(0, 0.11 + 0.024 * t, 0.136 + 0.007 * t), -90 + 11.5 * t, 0)
    for s in SIDES:
        hip = r["hip"] + 0.10 * s * X
        ankle = V(s * 0.169, 0.604, 0.104)
        knee = ik(hip, ankle, THIGH, SHIN, Z + 0.064 * s * X)
        r["legs"].append((s, hip, knee, ankle, unit(Y + 0.14 * s * X)))

        # The elbow is the point of support. Follow the humerus through a
        # short arc to move the shoulder while the hips and elbows stay down.
        elbow = V(s * 0.405, -0.188, 0.047)
        shoulder = r["hip"] + 0.528 * r["w"] + s * (0.195 + 0.024 * t) * X
        rise = shoulder[2] - elbow[2]
        reach = shoulder[0] - elbow[0]
        shoulder[1] = elbow[1] - sqrt(UPPER**2 - rise**2 - reach**2)
        hand = elbow + FORE * unit(Z - 0.06 * s * X)
        r["arms"].append((s, shoulder, elbow, hand, Y))
    return r


def _prone_leg(r, s, lift):
    hip = r["hip"] + s * 0.10 * X
    a = rad(-6.6 + 15.5 * lift)
    b = rad(1.28 + 10.5 * lift)
    knee = hip + THIGH * (sin(a) * Z - cos(a) * Y)
    ankle = knee + SHIN * (sin(b) * Z - cos(b) * Y)
    toe, r["soles"][s] = rotate_pair(Y, Z, -143 - 6 * lift)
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


def _prone(lift, t, side, returning):
    chest_lift = (
        3.5 * t
        if lift == "pronePull"
        else 3.0 * sin(pi * t)
        if lift == "reverseSnowAngel"
        else 2.5 * t
        if lift in ("proneT", "proneY")
        else 0.0
    )
    r = _floor_pose(V(0, -0.126, 0.135), 89.5 - chest_lift, -0.5 * chest_lift)
    for s in SIDES:
        swimmer = lift == "swimmer"
        # Let the opposite foot follow the hand by a small fraction of a stroke.
        delay = 0.16 * t * (1 - t) * (1 if returning else -1)
        _prone_leg(r, s, t + delay if swimmer and s == -side else 0)
        active = 0 if swimmer and s != side else t
        shoulder = r["hip"] + 0.195 * s * X + 0.528 * r["w"] + (0.022 * active - 0.008) * Z
        if lift == "pronePull":
            upper = _reach(s, 79 - 118 * t, -3 + 14 * t)
            fore = _reach(s, 88 - 12 * t, -2 + 3 * t)
            face = -Z
        else:
            if lift == "reverseSnowAngel":
                # Maintain the hover as both hands sweep from head to hips.
                yaw = 78 - 153 * _sweep(t)
                height = -2.5 + 2.5 * sin(pi * t)
            elif swimmer:
                yaw = 82
                height = -6.0 + 18.0 * active
            else:
                yaw = 0 if lift == "proneT" else 45
                height = -4.2 + 18.0 * t
            upper = _reach(s, yaw - 5, height)
            fore = _reach(s, yaw + 5, height)
            face = _reach(s, yaw + 95, 0) if lift in ("proneT", "proneY") else -Z
        elbow = shoulder + UPPER * upper
        hand = elbow + FORE * fore
        r["arms"].append((s, shoulder, elbow, hand, face))
        r["palms"][s] = (fore, face)
    return r


def _bird_dog(t, side, returning):
    # The support knee and opposite palm remain fixed to the floor. The
    # moving hand and ankle travel in opposite directions without hip roll.
    r = _floor_pose(V(0, -0.193, 0.512), 76, 4)
    r["kneePoles"] = {}
    for s in SIDES:
        hip = r["hip"] + s * 0.10 * X
        # Reach back a little before lifting the hand. Regain palm support
        # just before the returning knee settles back on the floor.
        leg = t + (0.12 if returning else 0.18) * t * (1 - t) if s == -side else 0
        a = rad(89 * leg)
        b = rad(5.1 - 2.25 * leg)
        knee = hip - THIGH * (sin(a) * Y + cos(a) * Z)
        r["kneePoles"][s] = cos(a) * Y - sin(a) * Z
        ankle = knee + SHIN * (sin(b) * Z - cos(b) * Y)
        toe, r["soles"][s] = rotate_pair(Y, Z, -143 + 25 * leg)
        r["legs"].append((s, hip, knee, ankle, toe))

        arm = t if s == side else 0
        shoulder = r["hip"] + 0.528 * r["w"] + 0.195 * s * X
        drop = shoulder[2] - 0.027
        angle = mix(atan2(0.114, drop), rad(91), arm)
        distance = mix(sqrt(0.114**2 + drop**2), 0.644, arm)
        hand = shoulder + distance * (sin(angle) * Y - cos(angle) * Z)
        elbow = ik(shoulder, hand, UPPER, FORE, -cos(angle) * Y - sin(angle) * Z)
        r["arms"].append((s, shoulder, elbow, hand, X))
        r["palms"][s] = (Y, -Z)
    return r


def _superman(t):
    # Bilateral simultaneous posterior-chain extension off the floor.
    r = _floor_pose(V(0, -0.10, 0.135), 89.5 - 11.5 * t, -2 * t)
    for s in SIDES:
        hip = r["hip"] + s * 0.10 * X
        a = rad(-6.6 + 19.6 * t)
        b = rad(1.28 + 14.72 * t)
        knee = hip + THIGH * (sin(a) * Z - cos(a) * Y)
        ankle = knee + SHIN * (sin(b) * Z - cos(b) * Y)
        toe, r["soles"][s] = rotate_pair(Y, Z, -143 - 10 * t)
        r["legs"].append((s, hip, knee, ankle, toe))

        shoulder = r["hip"] + 0.195 * s * X + 0.528 * r["w"] + 0.008 * r["f"]
        yaw = 80 - 2 * t
        height = -5.5 + 20.5 * t
        upper = _reach(s, yaw - 3, height)
        fore = _reach(s, yaw + 3, height)
        elbow = shoulder + UPPER * upper
        hand = elbow + FORE * fore
        r["arms"].append((s, shoulder, elbow, hand, -Z))
        r["palms"][s] = (fore, -Z)
    return r


def pose(st, lift, t, side=1, returning=False):
    if lift in ("barbellRow", "reverseFly", "rearDeltRow"):
        r = _hinge(st, lift, t)
    elif lift in ("pullUp", "chinUp"):
        r = _pull_up(t, chin=lift == "chinUp")
    elif lift == "singleArmRow":
        r = _single_arm_row(t)
    elif lift == "concentrationCurl":
        r = _concentration_curl(t)
    elif lift in ("hammerCurl", "shrug", "selfResistedCurl", "reverseCurl", "crossBodyCurl"):
        r = _standing(st, lift, t, side, returning)
    elif lift == "pullover":
        r = _pullover(st, t)
    elif lift == "floorRow":
        r = _supine_row(t)
    elif lift == "birdDog":
        r = _bird_dog(t, side, returning)
    elif lift == "superman":
        r = _superman(t)
    elif lift in MOVES:
        r = _prone(lift, t, side, returning)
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
    if lift == "rearDeltRow":
        selected = arms[:1] if view == 1 else arms
        return [g + 0.15 * s * axis for s, _, _, g, axis in selected]
    if lift == "reverseCurl":
        selected = arms[:1] if view == 1 else arms
        return [g - 0.152 * s * axis for s, _, _, g, axis in selected]
    if lift in ("singleArmRow", "concentrationCurl", "crossBodyCurl"):
        _, _, _, g, axis = arms[int(r["side"] > 0)]
        end = 0.152 if lift == "singleArmRow" else 0.15
        return [g + end * axis]
    if lift == "selfResistedCurl":
        return [arms[0][3]]
    if lift in ("swimmer", "birdDog"):
        active = int(r["side"] > 0)
        return [arms[active][3], r["legs"][1 - active][3]]
    if lift == "superman":
        near = 1 - view
        return [arms[near][3], r["legs"][near][3]]
    if lift in ("floorRow", "pullUp", "chinUp"):
        return [arms[1 - view][1]]
    return [arm[3] for arm in arms]


def equipment(st, r):
    lift = r["lift"]
    if lift == "barbellRow":
        st.barbell(r["bar"])
    elif lift in ("pullUp", "chinUp"):
        st.pull_up_bar()
    elif lift == "pullover":
        st.bench()
        st.dumbbell(*r["bell"], radius=0.092, side=X)
    elif lift == "singleArmRow":
        _, _, _, grip, axis = r["arms"][1]
        st.dumbbell(grip, axis, radius=0.088, side=X)
    elif lift == "concentrationCurl":
        st.bench()
        _, _, _, grip, axis = r["arms"][1]
        st.dumbbell(grip, axis, radius=0.078, side=Z)
    elif lift in ("reverseFly", "hammerCurl", "shrug", "rearDeltRow", "reverseCurl", "crossBodyCurl"):
        radius = (
            0.078
            if lift in ("reverseFly", "rearDeltRow", "reverseCurl")
            else 0.081
            if lift == "crossBodyCurl"
            else 0.083
        )
        side = Z if lift in ("rearDeltRow", "reverseCurl") else X
        for _, _, _, grip, axis in r["arms"]:
            st.dumbbell(grip, axis, radius=radius, side=side)
