# Authentication

Desktop uses Supabase Auth with OS keyring storage through restricted Tauri commands. Browser previews retain sessions in memory only. Android uses AES-GCM with an Android Keystore key and a no-backup encrypted session file. Passwords are never persisted.

Email/password registration, email code verification, recovery codes, password changes, local sign-out and revocation of other refresh sessions are integrated. Configure verification and recovery email templates to display `{{ .Token }}`. Sign-in options on desktop: email + password, a passwordless email sign-in code (`signInWithOtp`, never creates accounts), and Continue with Google / GitHub. OAuth uses PKCE: the app asks Supabase for the authorize URL, opens it in the default browser, and a one-shot listener on `http://127.0.0.1:47821/auth/callback` (Rust command `account_oauth_start`) receives the code, which the app exchanges for a session. The listener only accepts loopback connections and closes after one callback or five minutes.

To enable the provider buttons in the Supabase dashboard:
1. Authentication → Providers: enable Google and/or GitHub with their OAuth client ID and secret. The provider console's redirect URI is `https://<project>.supabase.co/auth/v1/callback`.
2. Authentication → URL Configuration → Redirect URLs: add `http://127.0.0.1:47821/auth/callback`.
3. Email templates: the magic-link template should show `{{ .Token }}` so the code-entry screen works.
Until a provider is enabled, its button shows "This sign-in option is not enabled for the Hertix project yet."

Sessions are validated against the Auth user endpoint. Android may display an offline session only if it was previously validated. Local playback does not require authentication. Account deletion requires explicit confirmation and password reauthentication in the trusted account-files function.

Remote authentication flows have not been verified against a configured project. Configure email rate limits, SMTP, password policy and verification requirements before deployment.
