import SwiftUI
import FrontsShared

/// Email-link sign-in. On Apple TV, text fields can be typed/pasted from an iPhone
/// (Continuity Keyboard), so the emailed link is simply pasted in.
struct SignInView: View {
    @EnvironmentObject var model: AppModel
    @Environment(\.dismiss) private var dismiss
    @State private var email = ""
    @State private var link = ""
    @State private var sent = false
    @State private var busy = false
    @State private var message: String?

    var body: some View {
        VStack(alignment: .leading, spacing: 28) {
            Text("FRONTS.CO TV").font(.headline).kerning(4).foregroundStyle(Theme.amber)
            if model.signedIn {
                Text("You're signed in.").font(.largeTitle.bold())
                Button("Sign out of this device") { model.core.session.signOut(); model.refreshAccount() }
                Button("Done") { dismiss() }
            } else if !sent {
                Text("Sign in with your Fronts email").font(.largeTitle.bold())
                Text("We'll ask Fronts to email you a sign-in link.").foregroundStyle(.secondary)
                TextField("you@example.com", text: $email)
                    .textContentType(.emailAddress)
                    .autocorrectionDisabled()
                Button(busy ? "Sending…" : "Email me a link") { Task { await send() } }.disabled(busy)
                Button("Browse without signing in") { dismiss() }
            } else {
                Text("Check your email").font(.largeTitle.bold())
                Text("Press and hold the link in the email from Fronts, choose Copy, and paste it here. Don't tap it — that signs in the phone instead.")
                    .foregroundStyle(.secondary)
                TextField("https://fronts.co/login/?mode=signIn&oobCode=…", text: $link)
                    .autocorrectionDisabled()
                Button(busy ? "Signing in…" : "Sign in") { Task { await complete() } }.disabled(busy)
                Button("Use a different email") { sent = false }
            }
            if let m = message { Text(m).foregroundStyle(.red) }
        }
        .padding(80)
        .frame(maxWidth: 1100, alignment: .leading)
    }

    private func send() async {
        busy = true; defer { busy = false }
        do { try await model.core.session.requestLink(email: email); sent = true; message = nil }
        catch { message = "Couldn't send the link: \(error.localizedDescription)" }
    }

    private func complete() async {
        busy = true; defer { busy = false }
        do {
            try await model.core.session.completeLink(email: email, linkOrCode: link)
            model.refreshAccount()
            dismiss()
        } catch { message = error.localizedDescription }
    }
}
