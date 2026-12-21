import SwiftUI
import FrontsShared

@main
struct FrontsTVApp: App {
    @StateObject private var model = AppModel()

    var body: some Scene {
        WindowGroup {
            RootView()
                .environmentObject(model)
                .preferredColorScheme(.dark)
        }
    }
}

/// App-wide state around the shared Kotlin core.
@MainActor
final class AppModel: ObservableObject {
    let core = AppleCore()
    @Published var signedIn: Bool
    @Published var showSignIn: Bool

    init() {
        let s = core.session.signedIn
        signedIn = s
        showSignIn = !s
    }

    func refreshAccount() { signedIn = core.session.signedIn }
}

struct RootView: View {
    @EnvironmentObject var model: AppModel

    var body: some View {
        NavigationStack {
            HomeView()
                .navigationDestination(for: FeedItem.self) { item in
                    if item.type == "article" { ReaderView(item: item) } else { PlayerScreen(start: item) }
                }
                .navigationDestination(for: SeriesRoute.self) { r in SeriesView(path: r.path) }
        }
        .fullScreenCover(isPresented: $model.showSignIn) { SignInView() }
    }
}

struct SeriesRoute: Hashable { let path: String }
