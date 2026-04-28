import SwiftUI
import SharedUI

@main
struct ComposeApp: App {
    /// The VPN bridge lives at app scope — outlives any individual view controller.
    private let vpnBridge = VPNManagerBridge()

    var body: some Scene {
        WindowGroup {
            ContentView(vpnBridge: vpnBridge).ignoresSafeArea(.all)
        }
    }
}

struct ContentView: UIViewControllerRepresentable {
    let vpnBridge: VPNManagerBridge

    func makeUIViewController(context: Context) -> UIViewController {
        return MainKt.MainViewController(vpnBridge: vpnBridge)
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {
        // Updates will be handled by Compose
    }
}
