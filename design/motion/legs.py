"""Lower-body motions for the Blue Steel studio, in metres and degrees.

Each rig receives a single 0→1 phase and is reversible. Hip and knee paths are
solved from the support points, while weights remain attached to the hands.
"""

from math import acos, asin, atan2, cos, degrees, pi, sin, sqrt

from studio import V, X, Y, Z, cap, ik, rad, rotate_pair, unit


def _move(
    muscle,
    phases,
    cues,
    angles,
    first,
    second,
    radius=None,
    *,
    primary,
    secondary=(),
    peak_t=1.0,
    sides=None,
):
    data = dict(
        muscle=muscle,
        primary=tuple(primary),
        secondary=tuple(secondary),
        peak_t=peak_t,
        angles=list(angles),
        phase=list(phases),
        cues=list(cues),
        shots=[first, second],
    )
    if radius is not None:
        data["radius"] = radius
    if sides is not None:
        data["sides"] = sides
    return data


MOVES = {
    "backSquat": _move(
        "Quads",
        ("Lower", "Stand"),
        ("Brace and sit down between your feet.", "Drive up with the bar over midfoot."),
        ("Angled", "Rear"),
        (36, 13, V(0, 0, 0.92), 2.59),
        (-130, 17, V(0, 0, 0.93), 2.61),
        primary=("quads", "glutes"),
        secondary=("hamstrings", "adductors", "lower_back", "abs"),
        peak_t=0.85,
    ),
    "deadlift": _move(
        "Hamstrings",
        ("Lift", "Lower"),
        ("Push through your feet, bar close.", "Hips back first, then bend your knees."),
        ("Angled", "Rear"),
        (44, 13, V(0, 0.01, 0.85), 2.60),
        (-121, 13, V(0, 0, 0.865), 2.69),
        primary=("hamstrings", "glutes", "lower_back"),
        secondary=("quads", "traps", "lats", "forearms"),
        peak_t=0.65,
    ),
    "dumbbellHinge": _move(
        "Hamstrings",
        ("Hinge", "Stand"),
        ("Send your hips back with soft knees.", "Keep the weights close as you rise."),
        ("Side", "Rear"),
        (66, 11, V(0, 0, 0.90), 2.50),
        (-142, 13, V(0, 0, 0.90), 2.54),
        primary=("hamstrings", "glutes"),
        secondary=("lower_back", "adductors", "forearms"),
        peak_t=0.9,
    ),
    "dumbbellBridge": _move(
        "Glutes",
        ("Lift", "Lower"),
        ("Steady the weight as your hips rise.", "Lower your hips under control."),
        ("Side", "Angled"),
        (75, 16, V(0, -0.047, 0.31), 1.80),
        (-127, 22, V(0, -0.052, 0.32), 1.80),
        primary=("glutes",),
        secondary=("hamstrings", "lower_back", "abs"),
        peak_t=1.0,
    ),
    "weightedCalfRaise": _move(
        "Calves",
        ("Rise", "Lower"),
        ("Rise onto the balls of both feet.", "Lower both heels slowly."),
        ("Rear", "Side"),
        (148, 9, V(0, 0.07, 0.97), 2.64),
        (-69, 10, V(0, 0.07, 0.95), 2.59),
        primary=("calves",),
        secondary=("forearms",),
        peak_t=1.0,
    ),
    "bodySquat": _move(
        "Quads",
        ("Lower", "Stand"),
        ("Sit back, knees tracking over toes.", "Press through both feet to stand."),
        ("Angled", "Side"),
        (36, 14, V(0, 0.105, 0.90), 2.52),
        (-83, 10, V(0, 0.14, 0.89), 2.48),
        primary=("quads", "glutes"),
        secondary=("hamstrings", "adductors", "abs"),
        peak_t=0.85,
    ),
    "lunge": _move(
        "Quads",
        ("Step back", "Return"),
        ("Lower the back knee toward the floor.", "Push through the front foot. Switch sides."),
        ("Side", "Front"),
        (62, 12, V(0, -0.32, 0.86), 2.56),
        (-18, 13, V(0, -0.26, 0.87), 2.53),
        primary=("quads", "glutes"),
        secondary=("hamstrings", "adductors", "calves", "abs"),
        peak_t=0.9,
        sides={
            "quads": "right",
            "glutes": "right",
            "hamstrings": "right",
            "adductors": "right",
            "calves": "both",
            "abs": "both",
        },
    ),
    "gluteBridge": _move(
        "Glutes",
        ("Lift", "Lower"),
        ("Press through your heels to lift.", "Ease down without arching your back."),
        ("Side", "Angled"),
        (78, 15, V(0, -0.055, 0.31), 1.82),
        (-124, 21, V(0, -0.05, 0.30), 1.85),
        primary=("glutes",),
        secondary=("hamstrings", "lower_back", "abs"),
        peak_t=1.0,
    ),
    "calfRaise": _move(
        "Calves",
        ("Rise", "Lower"),
        ("Lift your heels together.", "Lower slowly, keeping your balance."),
        ("Rear", "Side"),
        (155, 8, V(0, 0.07, 0.97), 2.64),
        (-78, 9, V(0, 0.07, 0.95), 2.59),
        primary=("calves",),
        secondary=(),
        peak_t=1.0,
    ),
    "lateralLunge": _move(
        "Quads",
        ("Step out", "Return"),
        ("Sit back over the stepping foot.", "Push back to center. Switch sides."),
        ("Front", "Angled"),
        (6, 9, V(0, 0, 0.665), 3.05),
        (41, 8, V(0, 0, 0.665), 3.08),
        primary=("quads", "glutes", "adductors"),
        secondary=("hamstrings", "abs"),
        peak_t=0.9,
        sides={
            "quads": "right",
            "glutes": "right",
            "adductors": "both",
            "hamstrings": "right",
            "abs": "both",
        },
    ),
    "hamstringWalkout": _move(
        "Hamstrings",
        ("Walk out", "Walk in"),
        ("Take small heel steps away from you.", "Step back in with hips raised."),
        ("Side", "Overhead"),
        (72, 21, V(0, 0.135, 0.29), 2.33),
        (-63, 53, V(0, 0.12, 0.25), 2.24),
        primary=("hamstrings", "glutes"),
        secondary=("lower_back", "abs", "calves"),
        peak_t=1.0,
    ),
    "singleLegHinge": _move(
        "Hamstrings",
        ("Hinge", "Stand"),
        ("Reach one leg back, hips level.", "Rise on the planted leg. Switch sides."),
        ("Side", "Rear"),
        (75, 12, V(0, -0.09, 0.89), 2.54),
        (-130, 12, V(0, -0.09, 0.90), 2.56),
        primary=("hamstrings", "glutes"),
        secondary=("lower_back", "adductors", "abs"),
        peak_t=0.9,
        sides={
            "hamstrings": "right",
            "glutes": "right",
            "adductors": "right",
            "lower_back": "both",
            "abs": "both",
        },
    ),
    "donkeyKick": _move(
        "Glutes",
        ("Lift", "Return"),
        ("Lift one bent leg, keeping hips level.", "Bring the knee down. Switch sides."),
        ("Side", "Rear"),
        (76, 14, V(0, -0.206, 0.54), 2.08),
        (132, 22, V(0, -0.142, 0.49), 2.02),
        primary=("glutes",),
        secondary=("hamstrings", "lower_back", "abs"),
        peak_t=1.0,
        sides={
            "glutes": "right",
            "hamstrings": "right",
            "lower_back": "both",
            "abs": "both",
        },
    ),
    "frontSquat": _move(
        "Quads",
        ("Lower", "Stand"),
        ("Keep your elbows high and torso upright as you squat.", "Drive straight up through both feet."),
        ("Angled", "Side"),
        (38, 12, V(0, 0.04, 0.92), 2.60),
        (-76, 11, V(0, 0.04, 0.92), 2.60),
        radius=0.64,
        primary=("quads", "glutes"),
        secondary=("adductors", "upper_back", "abs", "lower_back"),
        peak_t=0.85,
    ),
    "barbellRDL": _move(
        "Hamstrings",
        ("Hinge", "Stand"),
        ("Push your hips back and slide the bar close along your legs.", "Drive your hips forward to stand tall."),
        ("Side", "Rear"),
        (72, 11, V(0, 0.0, 0.88), 2.62),
        (-136, 13, V(0, 0.0, 0.89), 2.66),
        radius=0.64,
        primary=("hamstrings", "glutes"),
        secondary=("lower_back", "lats", "forearms", "adductors"),
        peak_t=0.9,
    ),
    "barbellHipThrust": _move(
        "Glutes",
        ("Thrust", "Lower"),
        (
            "Drive through your heels to lift your hips level with your knees.",
            "Lower your hips smoothly while keeping your ribs tucked.",
        ),
        ("Rear", "Angled"),
        (116, 15, V(0, 0.45, 0.46), 2.84),
        (-48, 19, V(0, 0.45, 0.46), 2.85),
        radius=0.95,
        primary=("glutes",),
        secondary=("hamstrings", "quads", "abs"),
        peak_t=1.0,
    ),
    "bulgarianSplitSquat": _move(
        "Quads",
        ("Lower", "Stand"),
        (
            "Drop your back knee down while keeping weight on the front foot.",
            "Drive through your front leg to stand. Switch legs.",
        ),
        ("Side", "Angled"),
        (76, 12, V(0, 0.44, 0.86), 2.75),
        (-36, 14, V(0, 0.44, 0.86), 2.75),
        radius=0.92,
        primary=("quads", "glutes"),
        secondary=("hamstrings", "adductors", "forearms", "abs"),
        peak_t=0.9,
        sides={
            "quads": "right",
            "glutes": "right",
            "hamstrings": "right",
            "adductors": "right",
            "forearms": "both",
            "abs": "both",
        },
    ),
    "dumbbellLunge": _move(
        "Quads",
        ("Step back", "Return"),
        (
            "Step back and lower your knee with weights steady at your sides.",
            "Push through your front foot to stand. Switch sides.",
        ),
        ("Side", "Front"),
        (64, 12, V(0, -0.30, 0.86), 2.58),
        (-20, 13, V(0, -0.24, 0.87), 2.55),
        radius=0.78,
        primary=("quads", "glutes"),
        secondary=("hamstrings", "adductors", "forearms", "abs"),
        peak_t=0.9,
        sides={
            "quads": "right",
            "glutes": "right",
            "hamstrings": "right",
            "adductors": "right",
            "forearms": "both",
            "abs": "both",
        },
    ),
    "dumbbellSingleLegRDL": _move(
        "Hamstrings",
        ("Hinge", "Stand"),
        (
            "Hinge with the weight in the opposite hand as your back leg lifts.",
            "Drive your hip forward to stand. Switch sides.",
        ),
        ("Side", "Rear"),
        (-76, 12, V(0, -0.09, 0.89), 2.56),
        (138, 13, V(0, -0.09, 0.90), 2.60),
        radius=0.72,
        primary=("hamstrings", "glutes"),
        secondary=("lower_back", "adductors", "abs", "forearms"),
        peak_t=0.9,
        sides={
            "hamstrings": "right",
            "glutes": "right",
            "adductors": "right",
            "lower_back": "both",
            "abs": "both",
            "forearms": "left",
        },
    ),
    "seatedCalfRaise": _move(
        "Calves",
        ("Rise", "Lower"),
        (
            "Press onto the balls of your feet, lifting the weights on your knees.",
            "Lower your heels slowly under control.",
        ),
        ("Side", "Rear"),
        (78, 11, V(0, 0.20, 0.58), 2.25),
        (-124, 15, V(0, 0.22, 0.56), 2.30),
        radius=0.85,
        primary=("calves",),
        secondary=(),
        peak_t=1.0,
    ),
}

THIGH, SHIN = 0.451, 0.453
UPPER, FORE = 0.325, 0.321
SIDES = (-1, 1)


def _ease(t):
    t = cap(t, 0, 1)
    return t * t * (3 - 2 * t)


def _clock(t):
    """Uniform time for sequential footfalls within the cosine-eased phase."""
    return acos(cap(1 - 2 * t, -1, 1)) / pi


def _frame(lift, t, hip, tilt, gaze=None):
    f, w = rotate_pair(Y, Z, -tilt)
    hf, hw = rotate_pair(Y, Z, -(tilt if gaze is None else gaze))
    return dict(lift=lift, t=t, hip=hip, f=f, w=w, hf=hf, hw=hw, arms=[], legs=[], palms={}, soles={})


def _leg(r, s, ankle, toe, pole, sole=Z):
    h = r["hip"] + 0.10 * s * X
    knee = ik(h, ankle, THIGH, SHIN, pole)
    r["legs"].append((s, h, knee, ankle, toe))
    r["soles"][s] = sole


def _stance(r, width=0.16, turnout=9, y=0):
    for s in SIDES:
        direction = Y * cos(rad(turnout)) + s * X * sin(rad(turnout))
        _leg(r, s, V(s * width, y, 0.104), direction, direction + 0.05 * s * X)


def _shoulder(r, s):
    return r["hip"] + 0.195 * s * X + 0.528 * r["w"] + 0.012 * r["f"]


def _reach(r, s, grip, axis, pole, palm=None):
    shoulder = _shoulder(r, s)
    elbow = ik(shoulder, grip, UPPER, FORE, pole)
    r["arms"].append((s, shoulder, elbow, grip, axis))
    if palm is not None:
        r["palms"][s] = palm


def _balance(r):
    """Hands together in front of the chest, elbows clear of the ribs."""
    for s in SIDES:
        f, w = r["f"], r["w"]
        grip = r["hip"] + 0.441 * w + 0.254 * f + 0.028 * s * X
        _reach(r, s, grip, X, 0.36 * s * X - w, (w + 0.5 * f, -s * X))


def _hang(r, weighted=False):
    for s in SIDES:
        shoulder = _shoulder(r, s)
        direction = unit(V(s * (0.16 if weighted else 0.085), 0.025, -1))
        grip = shoulder + 0.643 * direction
        _reach(r, s, grip, Y, -Y, None if weighted else (direction, -s * X))


def _squat(st, lift, t):
    drop = sqrt(t * (1.72 - 0.72 * t))
    if lift == "backSquat":
        # Keep the bar on the upper traps over midfoot throughout the squat
        # with an upright starting stance and below-parallel depth.
        hip = V(0, 0.032 - 0.272 * drop, 0.988 - 0.488 * t)
        up, back = 0.555, 0.090
        tilt = degrees(asin((0.025 - hip[1]) / sqrt(up * up + back * back)) + atan2(back, up))
        r = _frame(lift, t, hip, tilt, tilt * 0.55)
        r["bar"] = hip + up * r["w"] - back * r["f"]
        for s in SIDES:
            _reach(r, s, r["bar"] + s * 0.389 * X, X, -r["w"] - 0.55 * r["f"])
    else:
        hip = V(0, -0.008 - 0.236 * drop, 0.988 - 0.486 * t)
        r = _frame(lift, t, hip, 3 + 27 * t, 3 + 14 * t)
        for s in SIDES:
            # Raise the arms gradually as a counterbalance.
            angle = rad(5 + 79 * t)
            shoulder = _shoulder(r, s)
            upper = unit(V(s * 0.096, sin(angle), -cos(angle)))
            lower = unit(V(-s * 0.07, sin(angle + 0.19), -cos(angle + 0.19)))
            elbow = shoulder + UPPER * upper
            grip = elbow + FORE * lower
            r["arms"].append((s, shoulder, elbow, grip, X))
            r["palms"][s] = (lower, -s * X * (1 - t) - Z * t)
    for s in SIDES:
        direction = Y * cos(rad(18)) + s * X * sin(rad(18))
        _leg(r, s, V(s * 0.225, 0, 0.104), direction, direction + 0.10 * s * X)
    return r


def _deadlift(lift, t):
    # Solve the trunk from a continuous two-handed bar path. The knees
    # extend first on ascent and clear the shaft before the hips lock out tall.
    u = 1 - t
    angle = rad(68.7) * sin(pi * u * 0.5) ** 0.73
    bar = V(0, 0.150 - 0.049 * _ease(u / 0.66), 0.900 - 0.693 * u)
    y = -0.006 - 0.357 * sin(angle) / sin(rad(68.7))
    shoulderY = y + 0.528 * sin(angle) + 0.012 * cos(angle)
    deltaZ = sqrt(0.642**2 - 0.09**2 - (bar[1] - shoulderY) ** 2)
    z = bar[2] + deltaZ - 0.528 * cos(angle) + 0.012 * sin(angle)
    r = _frame(lift, t, V(0, y, z), degrees(angle), degrees(angle) * 0.84)
    _stance(r)
    r["bar"] = bar
    for s in SIDES:
        _reach(r, s, bar + s * 0.285 * X, X, -Y)
    return r


def _romanian(lift, t):
    # Pure hip hinge with soft knees (~16-26 deg) and weights skimming the legs.
    angle = rad(73 * t)
    hip = V(0, -0.006 - 0.285 * (sin(angle) / sin(rad(73))) ** 1.28, 0.996 - 0.072 * t)
    r = _frame(lift, t, hip, degrees(angle), degrees(angle) * 0.90)
    _stance(r)
    for s in SIDES:
        shoulder = _shoulder(r, s)
        grip = V(s * 0.238, 0.176 - 0.068 * t, 0)
        grip[2] = shoulder[2] - sqrt(0.642**2 - 0.043**2 - (grip[1] - shoulder[1]) ** 2)
        _reach(r, s, grip, unit(X - 0.36 * s * Y), -Y)
    return r


def _toe_roll(angle):
    """Roll the curved outsole over the floor without sliding the toes."""
    a = rad(angle)
    f, n = rotate_pair(Y, Z, -angle)
    height = max(
        y * sin(a) + z * cos(a)
        for y, z in (
            (0, 0.104),
            (0.134, 0.104),
            (0.181, 0.102),
            (0.203, 0.097),
            (0.213, 0.090),
            (0.220, 0.078),
            (0.223, 0.065),
        )
    )
    travel = 0.181 * (1 - cos(a)) + 0.064 * sin(a) + 0.037 * a
    return f, n, height, travel


def _calves(lift, t):
    f, n, h, dy = _toe_roll(40 * t)
    r = _frame(lift, t, V(0, dy + 0.050 * t - 0.004, 0.898 + h), 0)
    for s in SIDES:
        _leg(r, s, V(s * 0.141, dy, h), f, Y + 0.08 * s * X, n)
    _hang(r, weighted=lift == "weightedCalfRaise")
    return r


def _stride(t):
    """A short acceleration and deceleration separated by steady travel."""
    ramp = 0.20
    t = cap(t, 0, 1)

    def start(z):
        u = z / ramp
        return ramp * u**3 * (1 - 0.5 * u) / (1 - ramp)

    if t < ramp:
        return start(t)
    if t > 1 - ramp:
        return 1 - start(1 - t)
    return (t - 0.5 * ramp) / (1 - ramp)


def _reverse_lunge_base(lift, t):
    u = _clock(t)
    hip = V(0.036 * sin(pi * t) + 0.020 * t, -0.433 * t, 0.992 - 0.468 * t)
    r = _frame(lift, t, hip, 2 + 13 * t, 2 + 7 * t)
    _leg(r, 1, V(0.136, 0, 0.104), Y, Y + 0.02 * X)
    stride = _stride(u / 0.70)
    f, n, h, roll = _toe_roll(54 * stride + 24 * _ease((u - 0.70) / 0.30))
    travel = 0.87 + _toe_roll(78)[3]
    ankle = V(-0.136, roll - travel * stride, h + 0.050 * sin(pi * stride))
    _leg(r, -1, ankle, f, Y - 0.04 * X, n)
    return r


def _reverse_lunge(lift, t):
    r = _reverse_lunge_base(lift, t)
    _balance(r)
    return r


def _lateral_lunge(lift, t, side, returning):
    # Plant the stepping foot before sinking into the lunge. Push up
    # over that foot before drawing it back beside the planted foot.
    stride = _ease(_clock(t) / (0.64 if returning else 0.68))
    hx = 0.651 * (0.25 * stride + 0.75 * t)
    hy = -0.204 * (t ** 1.15)
    target_d = 0.890 + 0.004 * t
    hz = 0.104 + sqrt(max(0.25, target_d**2 - (hx + 0.045) ** 2 - hy**2))
    hip = V(side * hx, hy, hz)
    r = _frame(lift, t, hip, 3 + 28 * t, 3 + 13 * t)
    for s in SIDES:
        step = stride if s == side else 0
        step_turn = rad(8 * step)
        direction = Y * cos(step_turn) + s * X * sin(step_turn)
        ankle = V(s * (0.145 + 0.767 * step), 0, 0.104 + 0.062 * sin(pi * step))
        _leg(r, s, ankle, direction, direction + s * (0.14 + 0.18 * step) * X)
    _balance(r)
    return r


def _single_hinge_base(lift, t):
    hip = V(0.034, -0.010 - 0.155 * t, 0.996 - 0.028 * t)
    r = _frame(lift, t, hip, 4 + 70 * t, 3 + 62 * t)
    _leg(r, 1, V(0.134, 0, 0.104), Y, Y + 0.05 * X)
    h = hip - 0.10 * X
    k = h - THIGH * rotate_pair(Y, Z, -(3 + 70 * t))[1]
    a = k - SHIN * rotate_pair(Y, Z, -(28 + 58 * t))[1]
    direction, normal = rotate_pair(Y, Z, -(10 + 78 * t))
    r["legs"].append((-1, h, k, a, direction))
    r["soles"][-1] = normal
    return r


def _single_hinge(lift, t):
    r = _single_hinge_base(lift, t)
    _hang(r)
    return r


def _bridge_sole(s, t, walking):
    # Two alternating steps per heel. The return plays these in reverse.
    if not walking:
        return V(s * 0.15, 0.461, 0.104), Y, Z
    steps = _clock(t) * 4
    progress = _ease(steps - (s < 0)) + _ease(steps - 2 - (s < 0))
    lift = 0.036 * sin(pi * steps) ** 2 if int(steps) % 2 == (s < 0) else 0
    toe, sole = rotate_pair(Y, Z, 13 * _ease(steps))
    ankle = V(s * 0.15, 0.461 + progress * 0.219 - 0.024 * toe[2], 0.104 + 0.060 * toe[2] + lift)
    return ankle, toe, sole


def _bridge(lift, t):
    walking = lift == "hamstringWalkout"
    feet = [_bridge_sole(s, t, walking) for s in SIDES]
    # Pivot on the shoulder blades. At the top the shoulder, hips and
    # knees share a line; let the hips descend as the heels walk farther.
    shoulder = V(0, -0.451, 0.118)
    span = 0.528 + THIGH
    reach = sum(a[1] - shoulder[1] for a, _, _ in feet) * 0.5
    theta = acos((reach * reach + span * span - SHIN * SHIN) / (2 * reach * span)) - 0.016
    tilt = degrees(theta) if walking else 1.91 + (degrees(theta) - 1.91) * t
    _, w = rotate_pair(Y, Z, 90 + tilt)
    r = _frame(lift, t, shoulder - 0.528 * w, -90 - tilt, -90)
    r["headBase"] = V(0, -0.545, 0.112)
    if lift == "dumbbellBridge":
        # Both end plates rest against the crease of the hips. As the
        # thighs open, the point of contact rolls toward the knees.
        r["bell"] = r["hip"] + V(0, -0.120 + 0.076 * t, 0.217 - 0.004 * t)
    for s, (a, toe, normal) in zip(SIDES, feet):
        _leg(r, s, a, toe, Z, normal)
        if lift == "dumbbellBridge":
            grip = r["bell"] + V(s * 0.114, -0.073, 0.078)
            _reach(r, s, grip, X, 0.72 * s * X - Z, (Y + 0.75 * Z, 0.75 * Y - Z))
        else:
            # Palms rest against the floor while the pelvis rotates.
            S = _shoulder(r, s)
            E = V(s * 0.252, 0, 0.049)
            E[1] = S[1] + sqrt(UPPER**2 - 0.057**2 - (S[2] - E[2]) ** 2)
            G = V(s * 0.301, 0, 0.029)
            G[1] = E[1] + sqrt(FORE**2 - 0.049**2 - (G[2] - E[2]) ** 2)
            r["arms"].append((s, S, E, G, X))
            r["palms"][s] = (Y, -Z)
    return r


def _donkey(lift, t):
    hip = V(0, -0.205, 0.514)
    r = _frame(lift, t, hip, 72.0, 82.0)
    r["kneePoles"] = {}
    for s in SIDES:
        moving = t if s == 1 else 0
        angle = 82 * moving
        h = hip + 0.10 * s * X
        k = h - THIGH * rotate_pair(Y, Z, -angle)[1]
        a = k - SHIN * rotate_pair(Y, Z, -(8.2 + angle))[0]
        d, n = rotate_pair(Y, Z, -(132 + 52 * moving))
        r["legs"].append((s, h, k, a, d))
        r["soles"][s] = n
        r["kneePoles"][s] = rotate_pair(Y, Z, -angle)[0]
        grip = V(s * 0.202, 0.315, 0.027)
        _reach(r, s, grip, X, -Y + 0.28 * s * X, (Y, -Z))
    return r


def _side_bells(r, flare=0.195):
    for s in SIDES:
        shoulder = _shoulder(r, s)
        direction = unit(V(s * flare, 0.025, -1))
        grip = shoulder + 0.643 * direction
        _reach(r, s, grip, Y, -Y)


def _front_squat(lift, t):
    # Keep the barbell squarely over midfoot on the anterior-delt shelf with high parallel elbows.
    tilt = 2 + 12 * t
    f, w = rotate_pair(Y, Z, -tilt)
    up, front = 0.572, 0.106
    hip = V(0, 0.075 - up * w[1] - front * f[1], 0.986 - 0.504 * t)
    r = _frame(lift, t, hip, tilt, tilt * 0.35)
    for s in SIDES:
        direction = Y * cos(rad(18)) + s * X * sin(rad(18))
        _leg(r, s, V(s * 0.215, 0, 0.104), direction, direction + 0.14 * s * X)
    r["bar"] = hip + up * r["w"] + front * r["f"]
    for s in SIDES:
        _reach(r, s, r["bar"] + s * 0.275 * X, X, Y + 0.16 * Z)
    return r


def _barbell_rdl(lift, t):
    # Soft-knee hip hinge with bar tracking close along thighs and shins.
    angle = rad(75 * t)
    hip = V(0, -0.006 - 0.295 * (sin(angle) / sin(rad(75))) ** 1.28, 0.996 - 0.080 * t)
    r = _frame(lift, t, hip, degrees(angle), degrees(angle) * 0.90)
    _stance(r)
    shoulder = _shoulder(r, 1)
    bar_y = 0.142 - 0.052 * t
    bar_z = shoulder[2] - sqrt(0.642**2 - 0.090**2 - (bar_y - shoulder[1]) ** 2)
    r["bar"] = V(0, bar_y, bar_z)
    for s in SIDES:
        _reach(r, s, r["bar"] + s * 0.285 * X, X, -Y)
    return r


def _barbell_hip_thrust(lift, t):
    # Pivot upper back tangent to the rounded front edge of the bench pad.
    tilt = -52 - 38 * t
    gaze = -36 - 26 * t
    f, w = rotate_pair(Y, Z, -tilt)
    pivot = V(0, 0.558, 0.4225) + 0.144 * f
    hip = pivot - 0.42 * w
    r = _frame(lift, t, hip, tilt, gaze)
    for s in SIDES:
        direction = Y * cos(rad(10)) + s * X * sin(rad(10))
        _leg(r, s, V(s * 0.185, 1.427, 0.104), direction, Z + 0.08 * s * X)
    r["bar"] = hip + V(0, 0.070, 0.152 - 0.012 * t)
    for s in SIDES:
        _reach(r, s, r["bar"] + s * 0.32 * X, X, 0.55 * s * X - Z)
    return r


def _bulgarian_split_squat(lift, t):
    hip = V(0.04, 1.07 - 0.11 * t, 0.974 - 0.414 * t)
    r = _frame(lift, t, hip, 4 + 12 * t, 3 + 6 * t)
    r["kneePoles"] = {-1: Y}
    pitch = rad(19 + 3 * t)
    toe_rear = -cos(pitch) * Y - sin(pitch) * Z
    sole_rear = sin(pitch) * Y - cos(pitch) * Z
    _leg(r, -1, V(-0.095, 0.562 + 0.014 * t, 0.487 + 0.004 * t), toe_rear, Y - Z, sole_rear)
    dir_front = Y * cos(rad(6)) + X * sin(rad(6))
    _leg(r, 1, V(0.15, 1.28, 0.104), dir_front, dir_front)
    _side_bells(r, flare=0.21)
    return r


def _dumbbell_lunge(lift, t):
    r = _reverse_lunge_base(lift, t)
    _side_bells(r, flare=0.21)
    return r


def _dumbbell_single_leg_rdl(lift, t):
    r = _single_hinge_base(lift, t)
    left_s = _shoulder(r, -1)
    left_dir = unit(V(0.05 + 0.04 * t, 0.15 - 0.23 * t, -1))
    _reach(r, -1, left_s + 0.643 * left_dir, unit(X + 0.24 * Y), -Y)
    right_s = _shoulder(r, 1)
    right_dir = unit(V(0.20 + 0.42 * t, -0.04 - 0.48 * t, -1))
    _reach(r, 1, right_s + 0.643 * right_dir, Y, -Y + 0.20 * X, (right_dir, -X))
    return r


def _seated_calf_raise(lift, t):
    f, n, h, dy = _toe_roll(42 * t)
    r = _frame(lift, t, V(0, 0.32, 0.550), 7, 5)
    for s in SIDES:
        _leg(r, s, V(s * 0.155, 0.75 + dy, h), f, Z + 0.08 * s * X, n)
    for s, hip_j, knee, _, _ in r["legs"]:
        thigh = unit(knee - hip_j)
        axis = unit(Z - thigh * (thigh[2]))
        grip = knee - 0.11 * thigh + 0.230 * axis
        _reach(r, s, grip, axis, 0.35 * s * X - Y - 0.5 * Z)
    return r


def pose(st, lift, t, side=1, returning=False):
    if lift == "lateralLunge":
        return _lateral_lunge(lift, t, side, returning)
    if lift in ("bodySquat", "backSquat"):
        return _squat(st, lift, t)
    if lift in ("weightedCalfRaise", "calfRaise"):
        return _calves(lift, t)
    if lift in ("gluteBridge", "dumbbellBridge", "hamstringWalkout"):
        return _bridge(lift, t)
    return {
        "deadlift": _deadlift,
        "dumbbellHinge": _romanian,
        "lunge": _reverse_lunge,
        "singleLegHinge": _single_hinge,
        "donkeyKick": _donkey,
        "frontSquat": _front_squat,
        "barbellRDL": _barbell_rdl,
        "barbellHipThrust": _barbell_hip_thrust,
        "bulgarianSplitSquat": _bulgarian_split_squat,
        "dumbbellLunge": _dumbbell_lunge,
        "dumbbellSingleLegRDL": _dumbbell_single_leg_rdl,
        "seatedCalfRaise": _seated_calf_raise,
    }[lift](lift, t)


def equipment(st, r):
    lift = r["lift"]
    if lift in ("barbellHipThrust", "bulgarianSplitSquat", "seatedCalfRaise"):
        st.bench()
    if "bar" in r:
        st.barbell(r["bar"])
    elif "bell" in r:
        st.dumbbell(r["bell"], X, 0.084)
    elif lift == "dumbbellSingleLegRDL":
        _, _, _, grip, axis = r["arms"][0]
        st.dumbbell(grip, axis, 0.084)
    elif lift == "seatedCalfRaise":
        for _, _, _, grip, axis in r["arms"]:
            st.dumbbell(grip, axis, 0.082, side=X)
    elif lift == "bulgarianSplitSquat":
        for _, _, _, grip, axis in r["arms"]:
            st.dumbbell(grip, axis, 0.082)
    elif lift in ("weightedCalfRaise", "dumbbellHinge", "dumbbellLunge"):
        for _, _, _, grip, axis in r["arms"]:
            st.dumbbell(grip, axis, 0.084)


def points(r, view):
    """Follow the visible end of each weight or the moving body landmark."""
    lift = r["lift"]
    yaw = MOVES[lift]["shots"][view][0]
    near = 1 if yaw > 0 else -1
    if "bar" in r:
        return [r["bar"] + s * 1.06 * X for s in SIDES]
    if "bell" in r:
        return [r["bell"] + near * 0.151 * X]
    if lift == "dumbbellSingleLegRDL":
        _, _, _, grip, axis = r["arms"][0]
        face = 1 if axis[0] * sin(rad(yaw)) + axis[1] * cos(rad(yaw)) >= 0 else -1
        return [grip + face * 0.151 * axis]
    if lift in ("weightedCalfRaise", "dumbbellHinge", "bulgarianSplitSquat", "dumbbellLunge"):
        result = []
        for s, _, _, grip, axis in r["arms"]:
            if s == near:
                face = 1 if axis[0] * sin(rad(yaw)) + axis[1] * cos(rad(yaw)) >= 0 else -1
                result.append(grip + face * 0.151 * axis)
        return result
    if lift in ("calfRaise", "hamstringWalkout", "seatedCalfRaise"):
        return [
            a - 0.067 * d - 0.053 * r["soles"][s]
            for s, _, _, a, d in r["legs"]
            if s == near or lift == "hamstringWalkout"
        ]
    if lift == "donkeyKick":
        return [r["legs"][1][3] - 0.051 * r["soles"][1]]
    if lift == "singleLegHinge":
        return [r["legs"][1][3]]
    return [r["hip"] + near * 0.16 * X + (0.037 if abs(yaw) < 25 else 0) * r["f"]]
