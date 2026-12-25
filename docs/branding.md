# Hertix brand assets and migration

The logo is an H drawn as two joined music notes, with a cyan, violet and pink gradient. The supplied vector sources are in `docs/branding/`: the app icon, the mark (gradient, white, black) and the wordmark for dark and light surfaces.

Generated assets are in `public/`:

- `hertix-symbol.png` — transparent gradient mark used by web and desktop UI.
- `hertix-logo.png` and `hertix-logo-dark.png` — wordmark for dark surfaces.
- `hertix-logo-light.png` — wordmark for light surfaces.
- `hertix-icon.png` and `hertix-favicon.png` — app icon tile.
- `hertix-splash.png` — dark splash art with centered mark.

The in-app wordmarks leave out the "Feel every frequency" tagline because it is unreadable at header size.

The Windows Tauri package uses the multi-size platform artwork under `src-tauri/icons/`, including ICO and ICNS files. Android launcher resources are in `android/app/src/main/res/mipmap-*`; the adaptive icon uses `hertix_launcher_foreground` over `hertix_launcher_background`. Android 12+ clips splash icons to a circle two thirds of their width, so the splash uses `hertix_splash`, a smaller copy of the mark. Notifications and the Quick Settings tile use `hertix_notification.xml`, the same mark as a white vector. The terminal player uses `hertix_tui/hertix-symbol.png` and the ANSI copy in `hertix_tui/cloud.py`.

The brand palette is centralized in desktop CSS custom properties and `MobileUi` in `MusicDesign.kt`: violet `#702BFF`, purple `#9B35F5`, magenta `#E42BAF`, pink `#FF438A`, orange `#FF922E`, and near-black surfaces.

## Upgrade compatibility

The visible product name is now Hertix. The Android `applicationId` remains `dev.ravindran.ythub.mobile` and the Tauri identifier remains `dev.ravindran.ythub`. These identifiers, Android's encrypted account-session file, the `ythub-account-v1` Keystore alias, desktop application-data directory, local-storage keys, Supabase project/repository URLs and Rust package name remain stable so existing installs and user data can migrate in place. Existing `Downloads/YTHub` files are not renamed or moved; new Android exports use `Downloads/Hertix`.

The Android release workflow requires the stable signing secrets and the public Supabase build settings `SUPABASE_URL` and `SUPABASE_PUBLISHABLE_KEY`. The publishable key is client-safe; never use a service-role key in the application. A missing Supabase build setting disables cloud account features in the resulting APK, so the release workflow now checks that both values exist before building.
