import SwiftUI
import WebKit

/// The document has a nonpersistent store, a bundle-only read grant and no network dependencies.
struct ReportDocument: UIViewRepresentable {
    @Environment(\.colorScheme) private var theme
    @Environment(\.dynamicTypeSize) private var size
    @Environment(\.accessibilityReduceMotion) private var reduce
    var payload: Data? = nil
    var origin = "today"
    var error = 0
    var revision = 0
    var fixture: String? = nil
    var command: (String, String) -> Void = { _, _ in }

    final class Coordinator: NSObject, WKScriptMessageHandler, WKNavigationDelegate {
        var parent: ReportDocument
        var ready = false
        var revision = 0
        init(_ parent: ReportDocument) { self.parent = parent }

        func userContentController(_ controller: WKUserContentController, didReceive message: WKScriptMessage) {
            guard message.frameInfo.isMainFrame, let text = message.body as? String else { return }
            let parts = text.components(separatedBy: ":")
            if parts.count == 2 { parent.command(parts[0], parts[1]) }
        }

        func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
            ready = true
            display(webView)
        }

        func webView(_ webView: WKWebView, decidePolicyFor navigationAction: WKNavigationAction,
                     decisionHandler: @escaping @MainActor @Sendable (WKNavigationActionPolicy) -> Void) {
            let index = Bundle.main.bundleURL.appending(path: "CardioReport.bundle/index.html")
            let local = navigationAction.request.url?.standardizedFileURL == index.standardizedFileURL
            decisionHandler(!ready && local ? .allow : .cancel)
        }

        func display(_ web: WKWebView) {
            guard ready else { return }
            let scale = parent.size >= .accessibility4 ? "200" : parent.size > .large ? "ax3" : "100"
            var options: [String: Any] = ["theme": parent.theme == .dark ? "dark" : "light", "scale": scale,
                                          "from": parent.origin, "reduce": parent.reduce]
#if DEBUG
            if let fixture = parent.fixture {
                let fields = fixture.components(separatedBy: ",")
                options["state"] = fields.first
                options["theme"] = fields.contains("light") ? "light" : "dark"
                if fields.contains("200") { options["scale"] = "200" }
                if fields.contains("km") { options["unit"] = "km" }
                web.callAsyncJavaScript("window.__setView(opts)", arguments: ["opts": options], in: nil, in: .page) { _ in }
                return
            }
#endif
            let object = parent.payload.flatMap { try? JSONSerialization.jsonObject(with: $0) } ?? ["id": "loading"]
            web.callAsyncJavaScript("window.showReport(model, opts)", arguments: ["model": object, "opts": options],
                                    in: nil, in: .page) { _ in }
        }
    }

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func makeUIView(context: Context) -> WKWebView {
        let config = WKWebViewConfiguration()
        config.websiteDataStore = .nonPersistent()
        config.userContentController.add(context.coordinator, name: "report")
        let root = Bundle.main.bundleURL.appending(path: "CardioReport.bundle")
#if DEBUG
        if fixture != nil, let script = try? String(contentsOf: root.appending(path: "fixtures.js"), encoding: .utf8) {
            config.userContentController.addUserScript(.init(source: script, injectionTime: .atDocumentEnd, forMainFrameOnly: true))
        }
#endif
        let web = WKWebView(frame: .zero, configuration: config)
        web.navigationDelegate = context.coordinator
        web.isOpaque = false
        web.scrollView.contentInsetAdjustmentBehavior = .never
        web.loadFileURL(root.appending(path: "index.html"), allowingReadAccessTo: root)
        return web
    }

    func updateUIView(_ web: WKWebView, context: Context) {
        let coordinator = context.coordinator
        let old = coordinator.parent
        coordinator.parent = self
        if error != coordinator.revision {
            coordinator.revision = error
            web.evaluateJavaScript("window.reportError()")
        } else if old.revision != revision || old.theme != theme || old.size != size || old.reduce != reduce {
            coordinator.display(web)
        }
    }

    static func dismantleUIView(_ web: WKWebView, coordinator: Coordinator) {
        web.configuration.userContentController.removeScriptMessageHandler(forName: "report")
        web.stopLoading()
    }
}
