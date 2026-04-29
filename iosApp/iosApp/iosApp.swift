import SwiftUI
import SharedUI

@main
struct ComposeApp: App {
    /// The VPN bridge lives at app scope — outlives any individual view controller.
    private let vpnManager = VPNManagerBridge()

    var body: some Scene {
        WindowGroup {
            ContentView(bridge: vpnManager.bridge).ignoresSafeArea(.all)
        }
    }
}

struct ContentView: UIViewControllerRepresentable {
    let bridge: ExportedKotlinPackages.com.github.kvn.vpn.IosVpnBridgeImpl

    func makeUIViewController(context: Context) -> UIViewController {
        return MainViewController(vpnBridge: bridge)
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {
        // Updates will be handled by Compose
    }
}
