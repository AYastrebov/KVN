import SwiftUI
import SharedUI

@main
struct ComposeApp: App {
    /// The VPN bridge lives at app scope — outlives any individual view controller.
    private let vpnManager = VPNManagerBridge()

    var body: some Scene {
        WindowGroup {
            ContentView(bridge: vpnManager.bridge)
                .ignoresSafeArea(.all)
                .onOpenURL { url in
                    deeplink.DeepLinkHandler.shared.submit(url: url.absoluteString)
                }
        }
    }
}

struct ContentView: UIViewControllerRepresentable {
    let bridge: any vpn.IosVpnBridge

    func makeUIViewController(context: Context) -> UIViewController {
        return MainViewController(vpnBridge: bridge)
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {
        // Updates will be handled by Compose
    }
}
