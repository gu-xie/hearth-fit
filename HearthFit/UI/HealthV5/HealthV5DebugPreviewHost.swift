#if DEBUG
import SwiftUI

/// DEBUG-only host for Health v5 Foundation visual verification:
/// - `-healthv5-preview specimen` -> Screenshot 21 (Components & Tokens)
/// - `-healthv5-preview lock`     -> Screenshot 03 (Privacy-Safe Lock Notification)
/// Strictly excluded from Release builds.
struct HealthV5DebugPreviewHost: View {
    let mode: HealthV5DebugPreviewMode

    var body: some View {
        switch mode {
        case .specimen:
            HealthV5ComponentSpecimenView()
        case .lock:
            HealthV5LockNotificationPreviewView()
        }
    }
}

// MARK: - Screenshot 21: Token & Component Specimen Sheet

private struct HealthV5ComponentSpecimenView: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @State private var alertsExpanded = false

    private struct TokenSwatch: Identifiable {
        let id: String
        let name: String
        let meta: String
        let color: Color
    }

    private var swatches: [TokenSwatch] {
        [
            TokenSwatch(id: "canvas", name: "canvas", meta: "#0B111B / #F0F4F8", color: HealthV5Colors.canvas),
            TokenSwatch(id: "surface", name: "surface", meta: "#151E2C / #FFFFFF", color: HealthV5Colors.surface),
            TokenSwatch(id: "rail-now", name: "rail.now", meta: "Day Rail live Now", color: HealthV5Colors.now),
            TokenSwatch(id: "bedtime", name: "bedtime", meta: "Bedtime token", color: HealthV5Colors.bedtimeTokenFg),
            TokenSwatch(id: "high", name: "readiness.high", meta: "▲ High · #72DDB6", color: HealthV5Colors.readinessHigh),
            TokenSwatch(id: "steady", name: "readiness.steady", meta: "● Steady · #69CEFF", color: HealthV5Colors.readinessModerate),
            TokenSwatch(id: "low", name: "readiness.low", meta: "▼ Lower · #F6C567", color: HealthV5Colors.readinessLow),
            TokenSwatch(id: "night", name: "night.filled", meta: "First-week night", color: HealthV5Colors.nightFilled)
        ]
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                headerSection
                swatchesSection
                readinessGaugeAndVerdictsSection
                alertsAndBedtimeSection
                dayRailSampleSection
                firstWeekSection
                reminderAndNotificationSection
            }
            .padding(.horizontal, 16)
            .padding(.top, 12)
            .padding(.bottom, HealthV5Layout.bottomClearanceTarget + 16)
            .frame(maxWidth: 680)
            .frame(maxWidth: .infinity)
        }
        .background(HealthV5Colors.canvas.ignoresSafeArea())
        .foregroundStyle(HealthV5Colors.text)
        .accessibilityIdentifier("healthv5.preview.specimen")
    }

    private var headerSection: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text("Hearth Fit Health v5 · Design System")
                .font(.caption.weight(.semibold))
                .foregroundStyle(HealthV5Colors.accent)
            Text("Token & Component Specimen")
                .font(.title2.bold())
                .tracking(-0.4)
            HealthV5StatusTag(text: "WCAG 2.1 AA · Dynamic Type & Color-Blind Safe", tone: .success)
                .padding(.top, 2)
        }
    }

    private var swatchesSection: some View {
        let columns = dynamicTypeSize.isAccessibilitySize
            ? [GridItem(.flexible(), spacing: 10)]
            : [GridItem(.adaptive(minimum: 150), spacing: 10)]
        return VStack(alignment: .leading, spacing: 10) {
            sectionHeader(index: "01 · Color & surface tokens", title: "Blue Steel + Day Rail + First Week")
            LazyVGrid(columns: columns, spacing: 10) {
                ForEach(swatches) { swatch in
                    VStack(alignment: .leading, spacing: 0) {
                        swatch.color
                            .frame(height: 36)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(swatch.name)
                                .font(.caption.monospaced().weight(.semibold))
                                .foregroundStyle(HealthV5Colors.text)
                            Text(swatch.meta)
                                .font(.caption2)
                                .foregroundStyle(HealthV5Colors.secondary)
                        }
                        .padding(8)
                    }
                    .background(HealthV5Colors.surface)
                    .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
                    .overlay(
                        RoundedRectangle(cornerRadius: 10, style: .continuous)
                            .stroke(HealthV5Colors.separator, lineWidth: 1)
                    )
                }
            }
        }
    }

    private var readinessGaugeAndVerdictsSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            sectionHeader(index: "02 · Non-colliding verdicts & gauge", title: "Zero Split Collisions + Color-Blind-Safe Badges")

            HealthV5ChamferCard(
                borderColor: HealthV5Colors.accentBorder,
                tintOverlay: HealthV5Colors.morningTint
            ) {
                VStack(alignment: .leading, spacing: 10) {
                    HealthV5AdaptiveRow {
                        Text("Wake · Training estimate")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.secondary)
                    } trailing: {
                        HStack(spacing: 8) {
                            HealthV5ReadinessBadge(band: .high)
                            Text("Why 82? ›")
                                .font(.caption.weight(.semibold).monospacedDigit())
                                .foregroundStyle(HealthV5Colors.accent)
                        }
                    }

                    Text(HealthV5Verdict.trainHard)
                        .font(.title2.bold())
                        .tracking(-0.5)

                    Text("Recovery above your usual range · lower resting pulse")
                        .font(.footnote)
                        .foregroundStyle(HealthV5Colors.secondary)

                    HealthV5ReadinessGauge(
                        score: 82,
                        band: .high,
                        usualRange: 68...84,
                        usualMedian: 76,
                        buildingNights: nil
                    )

                    Text("Readiness 82 · \(HealthV5Copy.notMedicalAdvice)")
                        .font(.caption)
                        .foregroundStyle(HealthV5Colors.secondary)
                }
            }

            HealthV5ChamferCard {
                VStack(alignment: .leading, spacing: 8) {
                    Text("All 5 Split-Safe Wake Verdicts")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(HealthV5Colors.secondary)

                    verdictRow(HealthV5Verdict.trainHard, badge: HealthV5ReadinessBadge(band: .high))
                    verdictRow(HealthV5Verdict.steadyTraining, badge: HealthV5ReadinessBadge(band: .steady))
                    verdictRow(HealthV5Verdict.lighterSuggested, badge: HealthV5ReadinessBadge(band: .lower))
                    verdictRow(HealthV5Verdict.timeToRecover, badge: HealthV5StatusTag(text: "Scheduled day off"))
                    verdictRow(HealthV5Verdict.followUsualPlan, badge: HealthV5ReadinessBadge(band: .building))
                }
            }
        }
    }

    private func verdictRow<Badge: View>(_ text: String, badge: Badge) -> some View {
        HealthV5AdaptiveRow(spacing: 6) {
            Text(text)
                .font(.subheadline.weight(.semibold))
                .foregroundStyle(HealthV5Colors.text)
        } trailing: {
            badge
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 8)
        .background(HealthV5Colors.canvas, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .stroke(HealthV5Colors.separator, lineWidth: 1)
        )
    }

    private var alertsAndBedtimeSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            sectionHeader(index: "03 · Compact alerts & bedtime token", title: "Collapsed 3+ Alerts Row & Plain Bedtime Copy")

            HealthV5ChamferCard(
                borderColor: HealthV5Colors.cautionBorder,
                background: HealthV5Colors.surface,
                tintOverlay: HealthV5Colors.cautionSubtle
            ) {
                VStack(alignment: .leading, spacing: 10) {
                    HealthV5AdaptiveRow {
                        VStack(alignment: .leading, spacing: 3) {
                            Text("3 things to review")
                                .font(.subheadline.weight(.bold))
                                .foregroundStyle(HealthV5Colors.caution)
                            Text("Duplicate Peloton ride · Possible duplicate workout · Fitbit sync out of date")
                                .font(.caption)
                                .foregroundStyle(HealthV5Colors.secondary)
                        }
                    } trailing: {
                        HealthV5CompactActionButton(
                            title: alertsExpanded ? "Collapse" : "Review",
                            emphasis: .secondary
                        ) {
                            withAnimation(HealthV5Motion.animation(reduceMotion: reduceMotion)) {
                                alertsExpanded.toggle()
                            }
                        }
                        .accessibilityIdentifier("specimen.alerts.review")
                    }

                    if alertsExpanded {
                        VStack(alignment: .leading, spacing: 6) {
                            alertItem(title: "Duplicate Peloton ride", detail: "Peloton (7:12–7:42 AM) overlaps Apple Watch (7:30–7:58 AM).", border: HealthV5Colors.separator)
                            alertItem(title: "Possible duplicate workout", detail: "iPhone chose Merge · Pixel chose Keep separate. Both stay saved.", border: HealthV5Colors.dangerBorder)
                            alertItem(title: "Fitbit Air sync is out of date", detail: "Fitbit Air last synced 2 days ago.", border: HealthV5Colors.separator)
                        }
                    }
                }
            }

            HealthV5ChamferCard(
                borderColor: HealthV5Colors.accentBorder,
                tintOverlay: HealthV5Colors.eveningTint
            ) {
                VStack(alignment: .leading, spacing: 8) {
                    HealthV5AdaptiveRow {
                        Text("Bedtime · Tonight")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.secondary)
                    } trailing: {
                        Text("Goal 8.0h")
                            .font(.caption.monospacedDigit())
                            .foregroundStyle(HealthV5Colors.secondary)
                    }

                    HealthV5AdaptiveRow {
                        HStack(spacing: 8) {
                            Text("Aim for")
                                .font(.subheadline.weight(.semibold))
                            HealthV5BedtimeToken(timeText: "11:02 pm")
                        }
                    } trailing: {
                        Text("Why this time? ›")
                            .font(.footnote.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.accent)
                    }

                    Text(HealthV5Copy.bedtimeSubtitle)
                        .font(.caption)
                        .foregroundStyle(HealthV5Colors.secondary)
                }
            }
        }
    }

    private func alertItem(title: String, detail: String, border: Color) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title)
                .font(.footnote.weight(.semibold))
            Text(detail)
                .font(.caption)
                .foregroundStyle(HealthV5Colors.secondary)
        }
        .padding(10)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(HealthV5Colors.canvas, in: RoundedRectangle(cornerRadius: 8, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .stroke(border, lineWidth: 1)
        )
    }

    private var dayRailSampleSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            sectionHeader(index: "04 · Day Rail primitives", title: "Chronological Spine & Live NOW Divider")
            DayRailSpineContainer {
                DayRailStopRow(timeText: "7:02", subTimeText: "AM", nodeTint: HealthV5Colors.readinessHigh) {
                    HealthV5ChamferCard(padding: 12) {
                        HStack {
                            Text(HealthV5Verdict.trainHard)
                                .font(.subheadline.weight(.bold))
                            Spacer(minLength: 8)
                            HealthV5ReadinessBadge(band: .high)
                        }
                    }
                }
                DayRailNowDivider(timeText: "7:45 AM")
                DayRailStopRow(timeText: "8:00", subTimeText: "AM", nodeTint: HealthV5Colors.accent) {
                    HealthV5ChamferCard(padding: 12) {
                        HealthV5AdaptiveRow {
                            VStack(alignment: .leading, spacing: 2) {
                                Text("Push A")
                                    .font(.subheadline.weight(.bold))
                                Text("52 min · 9 sets · 14,520 lb")
                                    .font(.caption.monospacedDigit())
                                    .foregroundStyle(HealthV5Colors.secondary)
                            }
                        } trailing: {
                            HealthV5EffortBadge(text: "5/10", isDefault: true)
                        }
                    }
                }
            }
        }
    }

    private var firstWeekSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            sectionHeader(index: "05 · First week (Days 1–7)", title: "7-Night Calibration Blocks & Honesty")
            HealthV5ChamferCard {
                VStack(alignment: .leading, spacing: 10) {
                    HealthV5AdaptiveRow {
                        Text("First-week progression")
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.secondary)
                    } trailing: {
                        Text(HealthV5Copy.whyNoScoreYet)
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(HealthV5Colors.accent)
                    }

                    HealthV5FirstWeekBar(recordedNights: 0, totalNights: 7, baselineReady: false)
                    HealthV5FirstWeekBar(recordedNights: 3, totalNights: 7, baselineReady: false)
                    HealthV5FirstWeekBar(recordedNights: 7, totalNights: 7, baselineReady: true)

                    Text(HealthV5Copy.firstWeekExplainer)
                        .font(.caption)
                        .foregroundStyle(HealthV5Colors.secondary)
                }
            }
        }
    }

    private var reminderAndNotificationSection: some View {
        VStack(alignment: .leading, spacing: 10) {
            sectionHeader(index: "06 · Local reminder", title: "Zero-Number Lock Notification")
            HealthV5ChamferCard(borderColor: HealthV5Colors.accentBorder) {
                VStack(alignment: .leading, spacing: 8) {
                    Text(HealthV5Copy.reminderHeadline)
                        .font(.subheadline.weight(.bold))
                    Text(HealthV5Copy.reminderBody)
                        .font(.caption)
                        .foregroundStyle(HealthV5Colors.secondary)

                    VStack(alignment: .leading, spacing: 4) {
                        HStack {
                            Text(MorningNotificationPayload.title)
                                .font(.caption.weight(.bold))
                                .foregroundStyle(HealthV5Colors.accent)
                            Spacer()
                            Text("now")
                                .font(.caption2)
                                .foregroundStyle(HealthV5Colors.secondary)
                        }
                        Text(MorningNotificationPayload.body)
                            .font(.headline)
                        Text("Local reminder · Open Today to check your training estimate and plan.")
                            .font(.caption)
                            .foregroundStyle(HealthV5Colors.secondary)
                    }
                    .padding(12)
                    .background(HealthV5Colors.raised, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                    .overlay(
                        RoundedRectangle(cornerRadius: 14, style: .continuous)
                            .stroke(HealthV5Colors.accentBorder, lineWidth: 1)
                    )
                }
            }
        }
    }

    private func sectionHeader(index: String, title: String) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(index)
                .font(.caption.weight(.semibold))
                .foregroundStyle(HealthV5Colors.secondary)
            Text(title)
                .font(.headline)
                .tracking(-0.2)
        }
    }
}

// MARK: - Screenshot 03: Privacy-Safe Lock-Screen Morning Notification

private struct HealthV5LockNotificationPreviewView: View {
    var body: some View {
        ZStack {
            LinearGradient(
                colors: [
                    Color(red: 0.08, green: 0.13, blue: 0.20),
                    Color(red: 0.04, green: 0.07, blue: 0.11)
                ],
                startPoint: .top,
                endPoint: .bottom
            )
            .ignoresSafeArea()

            VStack(spacing: 0) {
                // Lock clock header
                VStack(spacing: 6) {
                    Text("7:05")
                        .font(.system(size: 76, weight: .semibold, design: .default).monospacedDigit())
                        .foregroundStyle(Color(red: 0.96, green: 0.97, blue: 1.0))
                    Text("Wednesday, December 30")
                        .font(.title3.weight(.medium))
                        .foregroundStyle(Color(red: 0.67, green: 0.73, blue: 0.80))
                }
                .padding(.top, 52)

                // Minimalist blue-steel sunrise horizon
                SunriseHorizonIllustration()
                    .frame(height: 150)
                    .padding(.top, 26)

                // Privacy-safe local notification card
                VStack(alignment: .leading, spacing: 8) {
                    HStack {
                        Text(MorningNotificationPayload.title)
                            .font(.subheadline.weight(.bold))
                            .foregroundStyle(HealthV5Colors.accent)
                        Spacer()
                        Text("now")
                            .font(.footnote)
                            .foregroundStyle(HealthV5Colors.secondary)
                    }

                    Text(MorningNotificationPayload.body)
                        .font(.title3.weight(.bold))
                        .foregroundStyle(Color(red: 0.96, green: 0.97, blue: 1.0))
                        .accessibilityIdentifier("healthv5.lock.notification.body")

                    Text("Local reminder · Open Today to check your training estimate and plan.")
                        .font(.subheadline)
                        .foregroundStyle(Color(red: 0.67, green: 0.73, blue: 0.80))
                        .fixedSize(horizontal: false, vertical: true)
                }
                .padding(18)
                .background(
                    RoundedRectangle(cornerRadius: 22, style: .continuous)
                        .fill(Color(red: 0.09, green: 0.13, blue: 0.19).opacity(0.95))
                )
                .overlay(
                    RoundedRectangle(cornerRadius: 22, style: .continuous)
                        .stroke(Color(red: 0.41, green: 0.81, blue: 1.0).opacity(0.32), lineWidth: 1)
                )
                .padding(.horizontal, 22)
                .padding(.top, 24)

                Text("Privacy-safe local reminder · Zero health numbers on lock screen.")
                    .font(.footnote)
                    .foregroundStyle(Color(red: 0.67, green: 0.73, blue: 0.80))
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, 36)
                    .padding(.top, 18)

                Spacer(minLength: 24)
            }
        }
        .accessibilityIdentifier("healthv5.preview.lock")
    }
}

private struct SunriseHorizonIllustration: View {
    var body: some View {
        Canvas { context, size in
            let w = size.width
            let h = size.height

            // Rising blue-steel sun
            let sunRadius = min(w * 0.145, h * 0.48)
            let sunCenter = CGPoint(x: w * 0.5, y: h * 0.72)
            let sunRect = CGRect(
                x: sunCenter.x - sunRadius,
                y: sunCenter.y - sunRadius,
                width: sunRadius * 2,
                height: sunRadius * 2
            )
            context.fill(
                Path(ellipseIn: sunRect),
                with: .color(Color(red: 0.41, green: 0.81, blue: 1.0).opacity(0.92))
            )

            // Back mountain ridge
            var back = Path()
            back.move(to: CGPoint(x: 0, y: h * 0.64))
            back.addLine(to: CGPoint(x: w * 0.28, y: h * 0.74))
            back.addLine(to: CGPoint(x: w * 0.54, y: h * 0.67))
            back.addLine(to: CGPoint(x: w * 0.81, y: h * 0.57))
            back.addLine(to: CGPoint(x: w, y: h * 0.64))
            back.addLine(to: CGPoint(x: w, y: h))
            back.addLine(to: CGPoint(x: 0, y: h))
            back.closeSubpath()
            context.fill(back, with: .color(Color(red: 0.29, green: 0.37, blue: 0.46).opacity(0.75)))

            // Mid ridge
            var mid = Path()
            mid.move(to: CGPoint(x: 0, y: h * 0.72))
            mid.addLine(to: CGPoint(x: w * 0.22, y: h * 0.81))
            mid.addLine(to: CGPoint(x: w * 0.44, y: h * 0.78))
            mid.addLine(to: CGPoint(x: w * 0.74, y: h * 0.72))
            mid.addLine(to: CGPoint(x: w, y: h * 0.66))
            mid.addLine(to: CGPoint(x: w, y: h))
            mid.addLine(to: CGPoint(x: 0, y: h))
            mid.closeSubpath()
            context.fill(mid, with: .color(Color(red: 0.14, green: 0.20, blue: 0.29).opacity(0.95)))

            // Foreground ridge
            var front = Path()
            front.move(to: CGPoint(x: 0, y: h * 0.78))
            front.addLine(to: CGPoint(x: w * 0.35, y: h * 0.86))
            front.addLine(to: CGPoint(x: w * 0.68, y: h * 0.96))
            front.addLine(to: CGPoint(x: w, y: h * 0.90))
            front.addLine(to: CGPoint(x: w, y: h))
            front.addLine(to: CGPoint(x: 0, y: h))
            front.closeSubpath()
            context.fill(front, with: .color(Color(red: 0.05, green: 0.08, blue: 0.12)))
        }
        .accessibilityHidden(true)
    }
}
#endif
