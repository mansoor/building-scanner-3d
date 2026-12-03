# Building Scanner 3D

An Android app that turns a walk around a building into a 3D model you can explore and ask questions about.

Point the phone's camera at the rooms and the outside of a building. The app builds a coloured 3D model as you move, notes the floors, walls, ceilings and stairs it finds, and afterwards can find doors, windows, gates, balconies, wall plugs, switches, ducts, fixtures and furniture in the photos it kept. The result is saved as a standard 3D file with the list of everything found inside it.

- **Scan** indoors, outdoors or both, area by area ("Kitchen", "Backyard").
- **Explore** the model in 3D: orbit it, look straight down at the floor plan, cut the roof off, or walk through it.
- **Ask** questions: "How many windows are there?", "Where are the wall plugs in the kitchen?", "Is there room for a 2 m sofa on the long wall?"
- **Share** the model as a `.glb` file that opens in any 3D program, or open it on a computer with the [viewer page](https://github.com/mansoor/building-scanner-3d/releases/latest/download/building-scan-viewer.html), a single file that works offline.

> **Status: early.** How good a scan is depends heavily on the phone and on how it is moved. Phones with a depth sensor measure distance directly. Most phones have none and work depth out from the way the picture shifts as the phone moves, which is far less exact and needs slow, sideways movement; see [Scanning](#scanning) and [Limits](#limits). If a scan comes out badly, [the scan itself says why](#when-a-scan-comes-out-badly).

## Install

1. Download the latest `.apk` from the [Releases page](https://github.com/mansoor/building-scanner-3d/releases) on your phone and open it. Android will ask you to allow installing from your browser.
2. Open the app and tap **New scan**.

The phone needs:

- Android 8.0 or newer.
- [ARCore with depth support](https://developers.google.com/ar/devices). Most phones from 2020 onwards have it. The app tells you if yours does not.
- Google Play Services for AR, which the app asks to install the first time if it is missing.

## Scanning

1. Tap **New scan**, choose **Indoor**, **Outdoor** or **Both**, and name the first area.
2. Move slowly, about one step every two seconds, and keep stepping sideways as you look around. Hold the phone 1 to 3 metres from what you are scanning and cover walls, floor and ceiling. Green dots show what has been captured; where there are none, the phone has not measured anything yet.
3. Tap **Next area** when you walk into another room or step outside, and name it. Keep the camera running as you go so the areas stay joined.
4. Tap **Finish**. The app builds the model, which takes a few seconds to a minute.

For a good result:

- **Do not turn on the spot.** Most phones measure depth from the way the picture shifts as the phone travels, and a turn without a step shifts nothing. Walk along each wall facing it, or take a step to the side with every turn. The app tells you when you are turning on the spot or moving too fast, and leaves out what it sees while you do.
- Turn the lights on. Depth needs to see texture, and a dim room blurs the picture.
- Look at every wall plug, switch, vent and fitting from about a metre away, so there is a clear photo of it.
- Plain white walls, glass, mirrors and shiny surfaces are hard for the camera to measure. Scan them at an angle and include their edges.
- For a large building, make one scan per floor or wing. The progress bar shows how much of the scan's memory is used.

## Finding items and asking questions

The app does two kinds of understanding:

| | Works without internet | Needs your Anthropic API key |
|---|---|---|
| Floors, ground, walls, ceilings, table tops | ✓ | |
| Levels, ceiling heights, floor and wall areas | ✓ | |
| Staircases (from the shape of the steps) | ✓ | |
| Doors, windows, gates, balconies, roof, open space | | ✓ |
| Wall plugs, switches, ducts and vents, fixtures | | ✓ |
| Furniture and appliances | | ✓ |
| Simple questions (how many, where, how big, what area) | ✓ | |
| Free-form questions | | ✓ |

To use the second column, create an API key at [console.anthropic.com](https://console.anthropic.com/), then open **Settings** in the app and paste it in. Then open a scan, go to **Items** and tap **Find items with Claude**. The app sends a sample of the scan's photos to Claude, and uses the depth it stored with each photo to place every item Claude finds in the 3D model.

Things to know:

- Usage is billed to your Anthropic account. The cost depends on the model and on how many photos are sent; both can be changed in Settings.
- The key is stored encrypted on the phone and is sent only to Anthropic.
- Photos and questions leave the phone only when you tap **Find items with Claude** or ask a question with a key set.

## Viewing a scan

- **In the app:** the **3D** tab. Tap an item or surface for its details. **Top** shows the plan, **Cut** slices the model at any height, **Walk** puts you inside it.
- **On a computer:** download [`building-scan-viewer.html`](https://github.com/mansoor/building-scanner-3d/releases/latest/download/building-scan-viewer.html) and open it in a browser. Share the scan from the app (menu → **Share 3D model** or **Share whole scan**) and drop the file on the page. The page is a single file that works offline, and the scan is not uploaded anywhere. To try it without a phone, drop [`sample-room.glb`](https://github.com/mansoor/building-scanner-3d/releases/latest/download/sample-room.glb) on it, a made-up furnished room.
- **In other software:** `model.glb` is a standard glTF 2.0 file. Blender, Windows 3D Viewer, macOS Quick Look and most CAD tools open it.

## The scan format

A scan is a folder (the `.zip` export is the same folder zipped):

```
model.glb            the 3D model, with the description of the scan inside it
scene.json           the same description on its own
keyframes/kf_0001.jpg    photos kept during the scan
keyframes/kf_0001.depth  the depth image for each photo
recording.bin        the depth measurements the model was built from (can be switched off in Settings)
```

The description lists every area, level, surface and item with its position, size and attributes, in metres. It is documented for use by other tools in [docs/FORMAT.md](docs/FORMAT.md).

## How it works

1. **Depth.** ARCore gives a depth image, how sure it is of each pixel, and the phone's position. The app uses the unsmoothed depth, drops the pixels the phone is unsure of, skips moments when the phone moves too fast for a sharp picture, and places each depth image with the position the camera had at that image's own moment (depth arrives a little after its picture).
2. **Fusion.** The app merges the depth images into a voxel grid (a truncated signed distance field, 4 to 8 cm cells). Near and certain measurements count for more than far and uncertain ones, and a surface that later views look straight through is removed again, so one wrong depth image does not leave a ghost wall behind.
3. **Mesh.** Marching cubes turns the grid into a coloured triangle mesh, which is then cleaned and simplified.
4. **Surfaces.** ARCore's flat-surface detection gives floors, walls and ceilings; the app sorts them into levels and measures them.
5. **Items.** Claude marks items in the photos. The app projects each mark into 3D using that photo's depth and position, snaps wall items to their wall, and merges sightings of the same item from different photos.
6. **Questions.** Simple questions are answered on the phone from the lists. Others go to Claude along with the description of the scan and the photos that show the items in question.

## Limits

- **Accuracy** depends on the phone. Phones with a time-of-flight sensor measure depth directly and give a clean model. Most phones, including many recent flagships, have no such sensor and work depth out from motion: at best that is good to several centimetres at 1 to 2 metres and gets quickly worse beyond, plain walls come out patchy, and the model is rough compared with what a depth sensor gives.
- **Detail.** The mesh has 4 to 8 cm cells. Small things such as wall plugs appear in the item list at the right place but are not modelled in the mesh.
- **Drift.** On a long walk the phone's sense of position drifts, so a big loop may not close exactly.
- **Roofs** are captured only as far as they can be seen from where you stand.
- **Item positions** are usually right to within 10 to 30 cm; item sizes are estimates.
- Measurements are for planning, not for construction or legal documents.

## When a scan comes out badly

Open the scan's **Info** tab. It shows how many depth measurements went into the model, how many were left out because the phone moved too fast, and what share of the depth the phone was sure of, with advice when one of these explains the result.

To have a scan looked at, share the whole scan (menu → **Share whole scan**) and attach the `.zip` to an [issue](https://github.com/mansoor/building-scanner-3d/issues). It holds the photos, so share only what you are happy to show. With the source checked out, two tools read a scan folder on a computer:

```bash
cd core
../gradlew checkScan --args="<scan folder>"                    # how good the depth is, and how the phone was moved
../gradlew rebuildScan --args="<scan folder> <output folder>"  # builds the model again and draws pictures of it
```

## Building from source

You need JDK 17 or newer. The Android part also needs the Android SDK (API 37.2).

```bash
# Engine tests (no Android SDK needed)
cd core && ../gradlew test

# A made-up sample scan for trying the viewer
cd core && ../gradlew sampleScan --args="../web/sample"
python -m http.server 8000 --directory web      # then open http://localhost:8000/viewer/

# The app
./gradlew :app:assembleDebug

# The viewer as one file that opens from disk (needs Node)
node tools/build-standalone-viewer.mjs building-scan-viewer.html
```

Layout:

| Folder | What it holds |
|---|---|
| `core/` | The engine in plain Kotlin: depth fusion, meshing, the file format, surface and item logic, question answering, the Claude client. Has no Android code, so it is tested on a computer. Its tests also hold the tools that check and rebuild a saved scan. |
| `app/` | The Android app: camera and ARCore, the screens, storage. |
| `web/viewer/` | The 3D viewer, a web page used both inside the app and in the browser. |
| `tools/` | The script that packs the viewer into one file. |
| `docs/` | The file format. |

Releases are built by GitHub Actions when a `v*` tag is pushed: the signed APK, the single-file viewer and the sample room.

## Privacy

Scans stay on the phone unless you share them. The app has no account, no analytics and no server of its own. The only network use is the Claude features described above.

This application runs on [Google Play Services for AR](https://play.google.com/store/apps/details?id=com.google.ar.core) (ARCore), which is provided by Google LLC and governed by the [Google Privacy Policy](https://policies.google.com/privacy).

## Licence

[MIT](LICENSE). Third-party components are listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
