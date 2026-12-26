# Wisian

An offline navigation app for Android. It plans and guides routes on foot, by bicycle, on horseback, by car, by bus and by train, using maps stored on the phone, and it keeps going when satellite positioning is lost.

Wisian has no accounts, no advertising and does not use Google Play Services. It never stores your last position or a track of where you have been. A track exists only when you choose to record a route or a log, and you can delete it.

## What it does

**Maps and routes**
- Offline vector maps (Mapsforge format), downloaded from within the app or imported from a file. Map themes, contour lines and hill shading from elevation tiles you download once.
- Directions for six ways of travelling: Walking, Cycling, Horse riding, Driving, Bus and Train. Each follows the paths and roads that suit it: footpaths for walking, cycle paths for cycling, bridleways for horse riding, roads for driving.
- Layers for footpaths, bridleways, cycle paths and routes (including the National Cycle Network), bus routes, railways, the London Underground and fuel stops, each with its own colour.
- Bus and train journeys planned from timetable data held on the phone, including changes, walking links and the Underground. For stations in London, the current line status is shown.
- Spoken turn-by-turn directions, using the phone's own speech engine.
- Places you mark on the map, with your own symbol and colour. Routes you save or record (GPX), which can be resumed, grouped and styled.

**When there is no GPS**
- Wisian carries on from the phone's own sensors: steps on foot, shaking on a bike, the compass and the gyroscope. The position is kept on the paths and roads of the map, so it does not wander across fields and buildings. A table of mobile masts helps place the phone roughly.
- Logs of a trip can be recorded and replayed to see how the tracking behaved.

**Sharing, with no internet needed**
- Maps, markers, saved routes and the app itself can be passed from phone to phone, over a private Wi-Fi network made by the sending phone or over a Wi-Fi network both phones are on. The receiving phone joins by scanning a QR code, and a phone without Wisian gets a plain web page with links to what is on offer.
- Your position can be shared with phones nearby, or sent as a link to someone who is not.
- An emergency signal flashes the screen or the torch and sounds a warble.

## Permissions

| Permission | Why |
|---|---|
| Location | Your position on the map. Also while the screen is off, when navigation or recording is running. |
| Camera | Scanning QR codes to receive shared items. |
| Nearby Wi-Fi devices | Sharing and receiving between phones. |
| Notifications | Showing that navigation or recording is running. |
| Install apps | Installing Wisian updates, after you allow it. |

## What it connects to

Wisian works without a connection once it has what it needs. It goes online only to:
- download maps and elevation tiles (Mapsforge servers, or a map link you add);
- fetch bus and train timetable data prepared by [Wisian-Data](https://github.com/TinkersNook/Wisian-Data), which is published on GitHub Pages;
- fetch National Cycle Network route data from public Overpass servers;
- ask Transport for London for the status of its lines;
- look for a newer Wisian on this page.

None of these requests carries your position or any identity.

## Data and credits

- Map data © [OpenStreetMap](https://www.openstreetmap.org/copyright) contributors (ODbL). Maps are built and served by [Mapsforge](https://download.mapsforge.org/).
- Mobile mast positions from [OpenCellID](https://opencellid.org/), © OpenCellID contributors, licensed [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/). Changes made: converted from CSV to a compact binary, LTE and NR only, positions rounded to 5 decimals, duplicates reduced.
- National rail timetable: contains Rail Delivery Group data, Open Government Licence v3.0, via the Rail Data Marketplace.
- Bus timetables: Bus Open Data Service, Department for Transport, Open Government Licence v3.0.
- London line status: powered by TfL Open Data.

Built with [Mapsforge](https://github.com/mapsforge/mapsforge) (LGPL-3.0), [AndroidSVG](https://github.com/BigBadaboom/androidsvg) (Apache-2.0), [ZXing](https://github.com/zxing/zxing) (Apache-2.0), CameraX and Jetpack Compose (Apache-2.0).


## Get the app

1. On your phone, open the [latest release](../../releases/latest) on this page and download `Wisian.apk`.
2. Open the file on your phone. Android will ask you to allow installing from that source the first time.
3. Wisian needs Android 12 or later.

Updates come from the same page. By default, about once a day and on Wi-Fi, Wisian checks for a newer release and offers it on the map; one tap installs it. How often it checks, and whether it may use mobile data, is set in Config under Updates. During the first install, Android asks you if you want to allow Wisian to install updates. 

Releases are signed with the Tinkers Nook key. Android will only accept an update signed with the same key as the copy already installed.

### With Obtainium (installs the app and keeps it up to date)

[Obtainium](https://github.com/ImranR98/Obtainium) is a free, open-source app that installs apps from their GitHub releases and tells you when a new version is out.

1. Install Obtainium from its releases page: [https://github.com/ImranR98/Obtainium/releases](https://github.com/ImranR98/Obtainium/releases).
2. Add UKVehicleChecker in either way:
   - In Obtainium tap **Add App**, paste `https://github.com/TinkersNook/UKVehicleChecker` and tap **Add**.
   - Or copy this link into your phone's browser (GitHub cannot show it as a clickable link): `obtainium://add/https://github.com/TinkersNook/UKVehicleChecker`
3. Tap **Install**. Android asks you to allow Obtainium to install apps; allow it.

Obtainium then shows an update whenever a new release is published.

## Build from source

1. Open the project in Android Studio. Use Java 17 to 21 (Android Studio's own Java is fine).
2. Build with Android Studio, or run `install-release.ps1` on Windows to build and install on a connected phone.

The code is Kotlin with Jetpack Compose. `engine/` holds the parts that need no Android (routing, the road tracker, the timetable planner) and is covered by unit tests.

## Licence

Wisian is free software, released under the [GNU General Public License, version 3](LICENSE). Copyright (C) 2026 Tinkers Nook.

You may use, study, share and change it. If you share a changed version, you must share its source under the same licence. The map, timetable and mast data it uses keep their own licences, listed above. There is no warranty, as the licence explains.
