import AVFoundation
import UIKit

extension LiveConversation {
    func start(access: LiveAccess) {
        start(using: CoachServices(
            available: { access.configured && UIApplication.shared.applicationState == .active },
            permission: { await AVAudioApplication.requestRecordPermission() },
            connect: { try GeminiSocket(access: access) },
            microphone: { CoachAudio() }
        ))
    }
}
