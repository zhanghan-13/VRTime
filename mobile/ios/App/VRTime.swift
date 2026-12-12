import SwiftUI
import Security
import VRTimeKit

@main
struct VRTimeApp: App {
    var body: some Scene {
        WindowGroup {
            MobileScreen().ignoresSafeArea()
        }
    }
}

private struct MobileScreen: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        let host = AppleHost()
        let controller = EntryKt.makeController(host: host)
        host.controller = controller
        return controller
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}

private final class NoRedirects: NSObject, URLSessionTaskDelegate {
    func urlSession(_ session: URLSession, task: URLSessionTask,
                    willPerformHTTPRedirection response: HTTPURLResponse, newRequest request: URLRequest,
                    completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
}

private final class AppleHost: NSObject, MobileHost {
    weak var controller: UIViewController?
    private let session = URLSession(configuration: .ephemeral, delegate: NoRedirects(), delegateQueue: .main)
    private let key: [String: Any] = [
        kSecClass as String: kSecClassGenericPassword,
        kSecAttrService as String: "com.vrtime.mobile",
        kSecAttrAccount as String: "selected-server"
    ]

    deinit { session.invalidateAndCancel() }

    func request(url: String, method: String, token: String, body: String, callback: NetworkCallback) {
        guard let target = URL(string: url), target.scheme == "https" else {
            callback.finish(status: 0, base64: "")
            return
        }
        var req = URLRequest(url: target, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: 15)
        req.httpMethod = method
        req.httpShouldHandleCookies = false
        if !token.isEmpty { req.setValue("Bearer " + token, forHTTPHeaderField: "Authorization") }
        if !body.isEmpty {
            req.setValue("application/json", forHTTPHeaderField: "Content-Type")
            req.httpBody = Data(body.utf8)
        }
        session.dataTask(with: req) { data, response, error in
            let code = error == nil ? ((response as? HTTPURLResponse)?.statusCode ?? 0) : 0
            callback.finish(status: Int32(code), base64: data?.base64EncodedString() ?? "")
        }.resume()
    }

    func readSession() -> String {
        var query = key
        query[kSecReturnData as String] = true
        var result: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &result) == errSecSuccess,
              let data = result as? Data else { return "" }
        return String(decoding: data, as: UTF8.self)
    }

    func writeSession(value: String) -> Bool {
        if value.isEmpty {
            let status = SecItemDelete(key as CFDictionary)
            return status == errSecSuccess || status == errSecItemNotFound
        }
        let changes: [String: Any] = [
            kSecValueData as String: Data(value.utf8),
            kSecAttrAccessible as String: kSecAttrAccessibleWhenUnlockedThisDeviceOnly
        ]
        let status = SecItemUpdate(key as CFDictionary, changes as CFDictionary)
        if status == errSecItemNotFound {
            let item = key.merging(changes) { _, new in new }
            return SecItemAdd(item as CFDictionary, nil) == errSecSuccess
        }
        return status == errSecSuccess
    }

    func putLink(value: String) {
        UIPasteboard.general.string = value
    }

    func presentCard(png: String) -> Bool {
        guard let controller, let data = Data(base64Encoded: png), let image = UIImage(data: data) else {
            return false
        }
        let sheet = UIActivityViewController(activityItems: [image], applicationActivities: nil)
        if let popover = sheet.popoverPresentationController {
            popover.sourceView = controller.view
            let rect = controller.view.bounds
            popover.sourceRect = CGRect(x: rect.midX, y: rect.maxY - 80, width: 1, height: 1)
        }
        controller.present(sheet, animated: true)
        return true
    }
}
