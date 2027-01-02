import SwiftUI

private extension SyncStatus {
    var tint: Color {
        switch tone {
        case .neutral: HealthV5Colors.secondary
        case .success: HealthV5Colors.success
        case .caution: HealthV5Colors.caution
        }
    }
}

struct SyncChip: View {
    @Environment(AppleHealthImport.self) private var importer
    @Environment(HealthV5Store.self) private var health
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var openSource = false
    var openReview: (() -> Void)? = nil

    var body: some View {
        TimelineView(.periodic(from: .now, by: 1)) { context in
            let status = importer.status(at: context.date)
            let count = health.snapshot.reviewCount
            let review = count > 0
            let label = review ? SyncCopy.reviewCount(count: String(count)) : status.chip
            let caution = review || status.tone == .caution
            Group {
                if let label {
                    Button {
                        if review {
                            if let openReview { openReview() } else { health.openDetail(.triage) }
                        } else { openSource = true }
                    } label: {
                        HStack(spacing: 4) {
                            Image(systemName: review ? "square.on.square" : status.icon)
                            Text(label).fixedSize(horizontal: false, vertical: true)
                        }
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(caution ? HealthV5Colors.caution : HealthV5Colors.secondary)
                        .padding(.horizontal, 8)
                        .frame(minHeight: 24)
                        .background(caution ? HealthV5Colors.cautionSubtle : HealthV5Colors.neutralSubtle, in: Capsule())
                        .frame(minWidth: 44, minHeight: 44)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(label)
                    .accessibilityIdentifier("sync.chip")
                    .transition(.opacity)
                }
            }
            .animation(reduceMotion ? nil : .easeOut(duration: 0.15), value: label)
        }
        .blocksWorkoutStart(openSource)
        .fullScreenCover(isPresented: $openSource) { HealthSettingsView() }
    }
}

struct HistorySyncStatus: View {
    @Environment(AppleHealthImport.self) private var importer
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    var source = true

    var body: some View {
        TimelineView(.periodic(from: .now, by: 1)) { context in
            let status = importer.status(at: context.date, source: source)
            VStack(alignment: .leading, spacing: 8) {
                HStack(spacing: 10) {
                    if source {
                        Image(systemName: status.icon)
                            .foregroundStyle(status.tint)
                            .frame(width: 32, height: 32)
                            .background(status.tint.opacity(0.12), in: RoundedRectangle(cornerRadius: 8))
                    }
                    VStack(alignment: .leading, spacing: 3) {
                        Text(status.title)
                            .font(source ? .subheadline.weight(.semibold) : .footnote)
                            .foregroundStyle(status.tone == .neutral && source ? HealthV5Colors.text : status.tint)
                        if let detail = status.detail {
                            Text(detail).font(.footnote).foregroundStyle(HealthV5Colors.secondary)
                        }
                    }
                    .fixedSize(horizontal: false, vertical: true)
                    .monospacedDigit()
                }
                if let percent = status.percent {
                    ProgressView(value: Double(percent), total: 100)
                        .tint(HealthV5Colors.accent)
                        .animation(reduceMotion ? nil : .easeOut(duration: 0.18), value: percent)
                        .accessibilityHidden(true)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("health.history.progress")
        }
    }
}

struct HealthSyncRows: View {
    @Environment(HealthV5Store.self) private var health
    @Environment(AppleHealthImport.self) private var importer
    @Environment(AccountVaultController.self) private var account
    @State private var openSource = false
    let openReview: () -> Void

    var body: some View {
        let count = health.snapshot.reviewCount
        VStack(spacing: 0) {
            if account.isPaired || importer.enabled {
                row(title: SyncCopy.sync, action: { openSource = true }) {
                    HistorySyncStatus(source: false)
                }
                .accessibilityIdentifier("health.history.open")
                Divider()
            }
            row(title: SyncCopy.review, action: openReview) {
                Text(count > 0 ? SyncCopy.reviewCount(count: String(count)) : SyncCopy.nothingToReview)
                    .font(.footnote).foregroundStyle(count > 0 ? HealthV5Colors.caution : HealthV5Colors.secondary)
            }
            .accessibilityIdentifier("healthv5.open.triage")
        }
        .background(HealthV5Colors.surface, in: RoundedRectangle(cornerRadius: 12))
        .overlay(RoundedRectangle(cornerRadius: 12).stroke(HealthV5Colors.separator))
        .blocksWorkoutStart(openSource)
        .fullScreenCover(isPresented: $openSource) { HealthSettingsView() }
    }

    private func row<Content: View>(title: String, action: @escaping () -> Void,
                                    @ViewBuilder content: () -> Content) -> some View {
        Button(action: action) {
            HStack {
                VStack(alignment: .leading, spacing: 4) {
                    Text(title).font(.subheadline.weight(.semibold)).foregroundStyle(HealthV5Colors.text)
                    content()
                }
                Spacer(minLength: 0)
                Image(systemName: "chevron.right").foregroundStyle(HealthV5Colors.secondary).font(.caption)
            }
            .multilineTextAlignment(.leading)
            .padding(.vertical, 12).padding(.horizontal, 16)
            .contentShape(Rectangle())
        }.buttonStyle(.plain)
    }
}
