import SwiftUI

struct SleepVitalsCard: View {
    let night: SleepNight
    @Binding var cursor: Double
    let showHeart: () -> Void
    @Environment(\.openURL) private var openURL
    private var data: [String: SleepVital] { night.vitals?.readings ?? [:] }
    private func reason(_ key: String) -> String {
        night.vitals?.missing[key] ?? "No recorded samples during sleep"
    }

    var body: some View {
        SleepCard {
            Text("Overnight vitals").font(.headline)
            if let pulse = data["heart_rate"] {
                HealthV5AdaptiveRow {
                    Text("Heart rate").bold()
                } trailing: {
                    Text("\(Int(pulse.value.rounded())) bpm avg").bold()
                }
                if let min = pulse.minimum, let max = pulse.maximum {
                    Text("Range \(Int(min.rounded()))–\(Int(max.rounded())) bpm").font(.caption)
                }
                SleepPlot(night: night, cursor: $cursor, heart: true)
                Text("5-min means · \(source(pulse)) · Synced to timeline").font(.caption).foregroundStyle(SleepColor.secondary)
            } else {
                Text("Heart rate —").bold()
                Text(reason("heart_rate")).font(.caption)
            }
            Divider()
            vital("sdnn", "HRV · SDNN", "%.0f ms", "Median during sleep")
            vital("rmssd", "HRV · RMSSD", "%.0f ms", "Median during sleep")
            vital("respiratory_rate", "Respiratory rate", "%.1f br/min", "Average breaths per minute during sleep")
            vital("oxygen_saturation", "SpO₂", "%.0f%%", "Average oxygen saturation during sleep")
            let kind = data["skin_temperature"]?.kind
            let wrist = kind == "wrist_change_28d" || kind == nil
            vital("skin_temperature", wrist ? "Wrist temperature" : kind == "recorded_skin_change" ?
                  "Recorded skin temperature change" : "Skin temperature", "%+.1f °C",
                  wrist ? "Change from the previous 28-day median on this device" :
                    kind == "recorded_skin_change" ? "Change reported by the device" : "Change from the device’s recorded baseline")
        }
    }

    private func source(_ reading: SleepVital) -> String {
        reading.source + (reading.fallback ? " · Other recording source" : "")
    }

    private func vital(_ key: String, _ name: String, _ format: String, _ description: String) -> some View {
        let reading = data[key]
        let value = reading.map { String(format: format, $0.value) } ?? "—"
        let note = reading.map(source) ?? reason(key)
        return DisclosureGroup {
            VStack(alignment: .leading, spacing: 6) {
                if reading != nil { Text(description) }
                else {
                    Button("Open Settings") {
                        if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) }
                    }
                }
                if key == "sdnn" || key == "rmssd" { Button("Open overnight heart details", action: showHeart) }
            }.font(.footnote).frame(maxWidth: .infinity, alignment: .leading)
        } label: {
            HealthV5AdaptiveRow(spacing: 4) {
                VStack(alignment: .leading, spacing: 3) {
                    Text(name).font(.footnote.bold())
                    Text(note).font(.caption).foregroundStyle(SleepColor.secondary)
                }
            } trailing: {
                Text(value).font(.footnote.monospaced().bold())
            }
        }
        .accessibilityIdentifier("sleep.vital.\(key)")
        .accessibilityLabel(name)
        .accessibilityValue("\(value) · \(note)")
        .padding(10).background(SleepColor.raised, in: RoundedRectangle(cornerRadius: 11))
    }
}
