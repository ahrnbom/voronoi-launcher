# Voronoi Launcher

A home screen where every app and widget owns one Voronoi cell. Kotlin, plain framework
Views, no dependencies, Android 15+ (minSdk 35), phone portrait only.

Designed to use very little resources, have a fun and unique look and still be usable as a daily driver. Fully supports widgets. 

## Build

With the Android SDK installed (`ANDROID_HOME` set, or `sdk.dir` in `local.properties`) and JDK 17+:

```sh
./gradlew assembleDebug     # app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease   # unsigned unless the signing variables below are set
```

Then pick "Voronoi" as your home app (Settings → "Choose default home app" in the launcher, or
the system's Default apps screen). Android Studio works too: open the folder and press Run (it
needs a version that supports Android Gradle Plugin 9.5; the build uses Gradle 9.9 and AGP's
built-in Kotlin).

Release signing reads `VORONOI_KEYSTORE` (path to the keystore), `VORONOI_KEYSTORE_PASSWORD`,
`VORONOI_KEY_ALIAS` and `VORONOI_KEY_PASSWORD` from the environment.

### CI

`.github/workflows/build.yml` has two jobs:

- **Pull requests and manual runs:** an unsigned debug APK, uploaded as a workflow artifact.
  No secrets are involved.
- **Pushes to `main`:** a signed release APK. When `versionName` in `app/build.gradle.kts`
  has no GitHub release yet, a `v<versionName>` release is created with the APK attached.

The signing secrets go in an environment named `release` (Settings → Environments), not in
repository secrets. Under "Deployment branches and tags", allow only `main`; then no other
branch or pull request can read the key, even with an edited workflow file.

| Secret | Value |
|---|---|
| `KEYSTORE_BASE64` | `base64 -w0 release.jks` |
| `KEYSTORE_PASSWORD` | keystore password |
| `KEY_ALIAS` | key alias |
| `KEY_PASSWORD` | key password |

### F-Droid

Everything needed for F-Droid's main repository is in place: MIT license, no dependencies
besides the Android framework and the Kotlin stdlib, no network permission or tracking, the
dependency-info blob is turned off, and store metadata lives in `fastlane/metadata/android/`.
The one non-public API is opening the notification shade (see below); it uses no extra
binaries or services.

## Using it

- Tap a cell: the cell grows to fill the screen and the app opens; coming back plays it in reverse.
  Long-press a cell: edit layout, cell color, icon style, app info, remove.
- **Icon style…** shows the app's icon made white in every available way (themed icon, logo on a
  plate, logo on the background, silhouette, cut-out details, details only, details + outline,
  light/dark split, original colors) on the cell's
  color. Tap one to use it for that app. The note under the previews says what kind of icon it is
  and why "Automatic" chose what it did; it can be selected and copied for bug reports.
- **edit**: hold a cell for a moment, then drag. You are moving the cell's *core* (the dot);
  all cells re-tessellate live. A quick swipe still scrolls; dragging near the top/bottom edge
  auto-scrolls, and dragging below the last cell makes the surface longer.
  In edit mode the middle button becomes **+ widget**.
- **apps**: 4-column grid with a search field. Double-tap **apps** to open it with the keyboard
  up. The search ignores case and accents, and Enter opens the first match. Long-press an icon
  and drag it onto the surface.
- Swipe down while already at the top of the surface to open notifications.
- New widgets (edit → **+ widget**, which shows previews) go to the bottom of the surface, below
  every other cell; the view scrolls there and the cell pulses briefly.
- **Folders**: edit → **+ folder** adds one at the bottom, with a random color and a ⭐ icon.
  Tap a folder to open it: tap its icon to pick any emoji (made white like app icons), tap its
  name to rename it, tap an app to open it, long-press an app to remove it from the folder. To add
  apps, long-press them in the app drawer and drop them on the folder. A folder gets a white rim
  when an app inside it has notifications. Long-pressing a folder on the home screen offers the
  same changes (rename, emoji), plus **Icon style…** with the same styles as apps.
- **settings**: app names, padding between cells, white/original icons, theme color (one color
  for every cell; each cell's own color comes back when it's off), animation length,
  swipe-down for notifications, white rims for apps with notifications, tips on/off, per-app cell colors
  (swatches or any hex), layout export/import, version and a link to the source.

## Code map

| File | What |
|---|---|
| `Geo.kt` | Voronoi cells by half-plane clipping (O(n²)), centroid, largest inscribed rect |
| `VoronoiView.kt` | Draws cells/icons, lays out widgets inside cells, edit-mode dragging, drop target |
| `Model.kt` | `Item`, `Store` (SharedPreferences + JSON), `Apps` (icons, icon styles, color extraction) |
| `IconMath.kt` | Pixel math for white icons (plate peeling, brightness split), no Android graphics needed |
| `LaunchOverlay.kt` | The open/close animation layer |
| `NotifListener.kt` | Which apps have notifications (for the white rims) |
| `Folders.kt` | The folder pop-up: app grid, rename, emoji icon |
| `MainActivity.kt` | Layout, bottom bar, app grid + search, widget binding, layout import, persistence glue |
| `SettingsActivity.kt`, `Ui.kt` | Settings page, squircle drawable, color picker |

## Behavior choices worth knowing

- Core positions are stored in units of screen width, so layouts survive resolution changes.
- Icons sit at the cell's area centroid; widgets get the largest rectangle (trying several
  aspect ratios) centered there. If none meets the widget's minimum size, the widget is hidden
  and the cell shows the app icon and "too small for widget".
- Padding is exact: each bisector is pushed back by half the gap, so the black lines are
  geometry, not strokes.
- A swipe that starts on a widget goes to the widget. Once it's clearly vertical, the launcher
  checks whether anything in the widget under the finger can scroll that way (or is a stack that
  flips). If not, the home surface scrolls instead.
- White icons (`IconMath.kt`), automatic choice in order:
  1. the app's themed (monochrome) icon, unless it's just a solid shape;
  2. peel "plates": while the outline is a big square, circle or squircle of one color, keep only
     what differs from that color inside it (up to three nested plates). A rim band proportional
     to the icon size is skipped, so shadows and darker borders don't leave outlines, and a thin
     outline that belongs to the logo isn't mistaken for a plate;
  3. a silhouette of a mostly transparent icon, unless it's just a solid shape. If the silhouette
     is a blank box (like a card) with details drawn inside, those details are cut out as holes;
  4. peeling again with the background layer included;
  5. splitting by brightness.
- Notification rims use a notification listener, which is disabled unless the setting is on and
  needs notification access. Ongoing notifications (music, navigation…) don't count. On
  Android 13+, apps installed outside an app store may first need App info → ⋮ → "Allow
  restricted settings" before access can be granted.
- Battery: geometry is recomputed only when something moves, is added/removed or a setting
  changes (while dragging, at most once per frame); scrolling just reuses the cached drawing, and
  layout/draw passes allocate nothing.
- Icon work runs on one background thread. When an app is installed, updated or removed, only
  that app's icon is redone, and changes that happen while the launcher is hidden are handled
  together when it's shown again.
- Memory: icons are made at 56dp (the largest they're drawn), and white icons are alpha-only
  bitmaps (a quarter of the memory of full-color ones).
  The only animation runs when opening/closing an app. No wallpaper, and the widget host stops
  listening while the launcher is in the background.
- Open/close animation: the tapped cell is scaled about its centroid until it covers the screen
  while everything else fades to black, then the app fades in over that color. Its length
  is set in settings (0 = off) and also follows the system's animation scale.
  - Opening: Android ignores custom animations for launches that start a new task, so the app is
    launched with the classic "scale-up" option from a full-screen rectangle, which is just a
    fade. Apps opened from the drawer grow out of their icon.
  - Closing: going back home is animated by the system (including the predictive-back slide).
    Only the system's own launcher can take that over, because it needs a permission reserved
    for system apps. The reverse cell animation plays as the launcher reappears: once the
    launcher has been stopped after the launch (Android 17 may resume it while the app is still
    opening, so resuming alone doesn't count), or, as a fallback, when it regains focus more than a
    second after the launch.
  - Animation length 0 (or system animations off): no overlay at all, the app just opens.
- Opening notifications uses `StatusBarManager.expandNotificationsPanel()` via reflection. It's
  hidden but still allowed for apps, and other launchers use it the same way. If a future Android
  blocks it, you'll see a short message instead and can turn the gesture off.
- Layout files (JSON) hold cells, colors and settings. Widget ids only mean something to the
  install that created them. On import, a widget is kept if its id still matches, re-bound if the
  system allows that silently, and otherwise skipped with a note to add it again.

## License

MIT (see the `LICENSE` file for details)
