# Voronoi Launcher

A home screen where every app and widget owns one Voronoi cell. Kotlin, plain framework
Views, no dependencies, Android 15+ (minSdk 35), phone portrait only.

Designed to use very little resources, have a fun and unique look and still be usable as a daily driver. Fully supports widgets. 

## Build

Open the folder in Android Studio (Ladybug or newer) and press Run. Then pick
"Voronoi" as your home app (Settings → "Choose default home app" in the launcher, or the
system's Default apps screen). The Gradle wrapper jar isn't included; Android Studio uses
`gradle/wrapper/gradle-wrapper.properties` to fetch Gradle 8.9, or run `gradle wrapper` once.

## Using it

- Tap a cell: open the app. Long-press a cell: edit layout, cell color, app info, remove.
- **edit**: hold a cell for a moment, then drag. You are moving the cell's *core* (white dot);
  all cells re-tessellate live. A quick swipe still scrolls; dragging near the top/bottom edge
  auto-scrolls, and dragging below the last cell makes the surface longer.
  In edit mode the middle button becomes **+ widget**.
- **apps**: 4-column grid. Long-press an icon and drag it onto the surface.
- **settings**: label toggle and size, padding between cells, white/original icons,
  per-app cell colors, version.

## Code map

| File | What |
|---|---|
| `Geo.kt` | Voronoi cells by half-plane clipping (O(n²)), centroid, largest inscribed rect |
| `VoronoiView.kt` | Draws cells/icons, lays out widgets inside cells, edit-mode dragging, drop target |
| `Model.kt` | `Item`, `Store` (SharedPreferences + JSON), `Apps` (icon whitening, color extraction) |
| `MainActivity.kt` | Layout, bottom bar, app grid, widget binding, persistence glue |
| `SettingsActivity.kt`, `Ui.kt` | Settings page, squircle drawable, color picker |

## Behavior choices worth knowing

- Core positions are stored in units of screen width, so layouts survive resolution changes.
- Icons sit at the cell's area centroid; widgets get the largest rectangle (trying several
  aspect ratios) centered there. If none meets the widget's minimum size, the widget is hidden
  and the cell shows the app icon and "too small for widget".
- Padding is exact: each bisector is pushed back by half the gap, so the black lines are
  geometry, not strokes.
- A swipe that starts on a widget goes to the widget (so lists inside widgets scroll); swipe on
  a plain cell to scroll the home surface.
- White icons: the app's themed (monochrome) icon when it has one, otherwise a silhouette of the
  adaptive foreground, otherwise pixels whose brightness differs from the icon's background.
- Battery: geometry is recomputed only when something moves, is added/removed or a setting
  changes; scrolling just reuses the cached drawing. No animations, no wallpaper, widget host
  stops listening while the launcher is in the background.

## License

MIT (see the `LICENSE` file for details)
