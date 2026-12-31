import CryptoKit
import Foundation
import SimplioKit
import SwiftUI

@main
struct SimplioApp: App {
  @UIApplicationDelegateAdaptor(AppDelegate.self) private var appDelegate

  var body: some Scene {
    WindowGroup {
      SimplioContent()
        .ignoresSafeArea()
    }
  }
}

private final class AppDelegate: NSObject, UIApplicationDelegate {
  func application(
    _ application: UIApplication,
    didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil
  ) -> Bool {
    AppControllerKt.installNotificationCenter()
    return true
  }
}

private struct SimplioContent: UIViewControllerRepresentable {
  func makeUIViewController(context: Context) -> UIViewController {
    #if DEBUG
      let diagnostics = true
    #else
      let diagnostics = false
    #endif
    return AppControllerKt.makeAppController(
      apiKey: Bundle.main.object(forInfoDictionaryKey: "FirebaseAPIKey") as? String ?? "",
      projectId: Bundle.main.object(forInfoDictionaryKey: "FirebaseProjectID") as? String ?? "",
      databasePath: attendanceDatabasePath,
      diagnostics: diagnostics
    )
  }

  func updateUIViewController(_ controller: UIViewController, context: Context) {}
}

private func attendanceDatabasePath(projectId: String, userId: String) -> String? {
  let files = FileManager.default
  let account = SHA256.hash(data: Data("\(projectId)/\(userId)".utf8))
    .map { String(format: "%02x", $0) }.joined()
  do {
    let support = try files.url(
      for: .applicationSupportDirectory, in: .userDomainMask, appropriateFor: nil, create: true)
    var directory = support.appending(
      path: "Simplio/accounts/\(account)", directoryHint: .isDirectory)
    let protection: [FileAttributeKey: Any] = [
      .protectionKey: FileProtectionType.completeUnlessOpen
    ]
    try files.createDirectory(
      at: directory, withIntermediateDirectories: true, attributes: protection)
    try files.setAttributes(protection, ofItemAtPath: directory.path)
    var resourceValues = URLResourceValues()
    resourceValues.isExcludedFromBackup = true
    try directory.setResourceValues(resourceValues)
    let databaseURL = directory.appending(path: "simplio.db")
    if files.fileExists(atPath: databaseURL.path) {
      try files.setAttributes(protection, ofItemAtPath: databaseURL.path)
    }
    return databaseURL.path
  } catch {
    return nil
  }
}
