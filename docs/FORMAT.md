# The scan format (`building-scan/1`)

A scan is a folder. The app's "Share whole scan" export is the same folder as a `.zip`.

```
model.glb                 3D model with the scene description embedded
scene.json                the scene description on its own (same content)
keyframes/kf_0001.jpg     a photo kept during the scan
keyframes/kf_0001.depth   the depth image that goes with it
...
recording.bin             optional: the depth images the model was built from
```

`model.glb` on its own is enough to view a scan and to answer questions about it. The keyframes are only needed to look for more items in the photos, and the recording only to build the model again or to examine a scan that came out badly.

## Conventions

- Lengths are **metres**. Areas are square metres.
- Positions are in one world frame per scan: right-handed, **+Y up**, origin where the scan started. This matches glTF, so no conversion is needed.
- Ids are unique within a scan and stable once written.

## `model.glb`

A glTF 2.0 binary file that any glTF viewer can open.

- **Mesh** (node `scan`): one triangle mesh.
  - `POSITION`: float32 `VEC3`.
  - `COLOR_0`: normalised uint16 `VEC4`, linear RGB, alpha 1.
  - Indices: uint32.
  - Material: `KHR_materials_unlit`, so the scanned colours show as captured.
  - Triangles face the side the camera saw them from.
- **Objects** (node `objects`): one empty child node per recognised item, named `"<category>: <label>"`, translated to the item's centre. Each has `extras` with `id`, `category`, `label`, `area`, `size` and one `attr_<name>` entry per attribute. This makes the items visible in the outliner of tools such as Blender.
- **Scene description**: the full JSON described below, under `scenes[0].extras.buildingScan`.

To read the description without a glTF library: a GLB file is a 12-byte header, then chunks of `[uint32 length][uint32 type][data]`. The first chunk (type `JSON`) is UTF-8 JSON.

```python
import json, struct
with open("model.glb", "rb") as f:
    magic, version, total = struct.unpack("<III", f.read(12))
    length, kind = struct.unpack("<II", f.read(8))
    gltf = json.loads(f.read(length))
scan = gltf["scenes"][0]["extras"]["buildingScan"]
print(scan["name"], scan["stats"])
```

## The scene description

```jsonc
{
  "schema": "building-scan/1",
  "id": "scan_mb1x2y3z",
  "name": "Our house",
  "createdAt": "2026-12-03T10:15:00Z",   // ISO 8601, when the scan was finished
  "mode": "indoor",                      // "indoor", "outdoor" or "mixed"
  "units": "m",
  "upAxis": "Y",
  "voxelSize": 0.04,                     // size of the cells the model was built from
  "device": "Google Pixel 8",
  "appVersion": "0.1.0",
  "areas": [ ... ],
  "storeys": [ ... ],
  "planes": [ ... ],
  "objects": [ ... ],
  "keyframes": [ ... ],
  "mesh": { "file": "model.glb", "vertexCount": 39138, "triangleCount": 77963 },
  "bounds": { "min": [x, y, z], "max": [x, y, z] },
  "stats": { ... },
  "analysis": { ... },                   // absent until items have been searched for
  "capture": { ... }                     // how the scan was captured; absent before app version 0.2
}
```

Readers should ignore fields they do not know.

### `areas`

The named parts of the building, in the order they were scanned.

```json
{ "id": "area_1", "name": "Living room", "kind": "indoor" }
```

`kind` is `"indoor"` or `"outdoor"`.

### `storeys`

Levels of the building, found from the heights of the large floor surfaces.

```json
{ "id": "storey_0", "index": 0, "floorY": 0.0, "ceilingY": 2.6, "ceilingHeight": 2.6, "floorArea": 12.0 }
```

`index` 0 is the lowest level that was scanned. `ceilingY` and `ceilingHeight` are absent when no ceiling was seen.

### `planes`

Flat surfaces.

```json
{
  "id": "wall_3",
  "kind": "wall",
  "areaId": "area_1",
  "storeyId": "storey_0",
  "center": [0.0, 1.3, 1.5],
  "normal": [1.0, 0.0, 0.0],
  "polygon": [[0, 0, 0], [0, 0, 3], [0, 2.6, 3], [0, 2.6, 0]],
  "area": 7.8,
  "width": 3.0,
  "height": 2.6
}
```

| `kind` | Meaning |
|---|---|
| `floor` | A walkable indoor surface |
| `ground` | A walkable outdoor surface: yard, path, driveway |
| `ceiling` | A surface facing down above a floor |
| `wall` | A vertical surface |
| `surface` | Another horizontal surface: table top, counter, shelf |
| `stair_step` | One step of a staircase |

`polygon` is the outline in world space. For a wall, `width` is its length and `height` its height; for a horizontal surface they are its two horizontal extents.

### `objects`

Things with a position.

```json
{
  "id": "outlet_2",
  "category": "outlet",
  "label": "double wall plug",
  "areaId": "area_1",
  "storeyId": "storey_0",
  "center": [3.99, 0.3, 1.1],
  "size": [0.15, 0.09, 0.03],
  "normal": [-1.0, 0.0, 0.0],
  "confidence": 0.86,
  "attributes": { "color": "white", "count": "2" },
  "observations": 3,
  "keyframes": ["kf_0012", "kf_0013", "kf_0019"],
  "source": "ai"
}
```

| Field | Meaning |
|---|---|
| `category` | One of `door`, `window`, `stairs`, `gate`, `balcony`, `roof`, `open_space`, `fixture`, `outlet`, `switch`, `duct`, `furniture`, `appliance`, `other` |
| `label` | A short name in plain words |
| `center` | Centre of the item |
| `size` | Approximate width, height and depth |
| `normal` | The direction the item faces, when known. For an item on a wall this is the wall's normal |
| `confidence` | 0 to 1 |
| `attributes` | Free-form details as strings: colour, material, state, count |
| `observations` | How many photos the item was seen in |
| `keyframes` | Ids of those photos |
| `source` | `"ai"` if found in the photos, `"geometry"` if found from the shape alone (staircases) |

### `keyframes`

Photos kept during the scan, with what is needed to place their pixels in 3D.

```json
{
  "id": "kf_0001",
  "file": "keyframes/kf_0001.jpg",
  "depthFile": "keyframes/kf_0001.depth",
  "width": 1280, "height": 720,
  "depthWidth": 160, "depthHeight": 90,
  "fx": 123.4, "fy": 123.4, "cx": 80.0, "cy": 45.0,
  "pose": [ /* 16 numbers */ ],
  "areaId": "area_1",
  "rotation": 90,
  "timestampMs": 1500,
  "imageToDepth": [1, 0, 0, 0, 1, 0]
}
```

- The **photo** is stored as the camera sensor saw it. `rotation` is the clockwise turn in degrees (0, 90, 180 or 270) that makes it upright.
- The **depth file** is raw: `depthWidth × depthHeight` little-endian unsigned 16-bit values, row by row, each the distance along the camera's viewing axis in **millimetres**. 0 means no measurement.
- `fx`, `fy`, `cx`, `cy` are pinhole intrinsics at the depth image's resolution.
- `pose` is the camera-to-world transform as a column-major 4×4 matrix. The camera looks along its local **−Z**, with +X to the right and +Y up in the stored image.
- `imageToDepth` maps a position in the photo to the same spot in the depth image, both as 0 to 1 fractions: `u = a·x + b·y + c`, `v = d·x + e·y + f`, stored as `[a, b, c, d, e, f]`. When absent, the two images cover the same view.

A depth pixel `(u, v)` with depth `z` metres is at this point in world space:

```
camera = ( (u − cx) / fx · z,  −(v − cy) / fy · z,  −z )
world  = pose · (camera, 1)
```

### `stats`

Numbers worked out from the lists above, so simple tools need no geometry code.

```json
{
  "floorArea": 12.0,
  "groundArea": 0.0,
  "wallArea": 36.4,
  "wallCount": 4,
  "areaFloorAreas": { "area_1": 12.0 },
  "objectCounts": { "door": 1, "outlet": 2, "window": 1 }
}
```

### `analysis`

A record of the search for items in the photos.

```json
{ "model": "claude-opus-5-5", "analyzedAt": "2026-12-03T10:20:00Z", "keyframesAnalyzed": 40, "summary": "A furnished living room…" }
```

### `capture`

How the scan was captured. It explains a scan that came out badly: moved too fast, or too little depth the phone was sure of.

```json
{
  "depthSource": "raw",
  "depthFrames": 412,
  "skippedFast": 37,
  "skippedUnplaced": 0,
  "depthLagMs": 66,
  "usableDepth": 0.41,
  "durationSeconds": 95,
  "recording": "recording.bin"
}
```

| Field | Meaning |
|---|---|
| `depthSource` | `"raw"` when the phone's unsmoothed depth with a confidence per pixel was used |
| `depthFrames` | Depth images that went into the model |
| `skippedFast` | Depth images left out because the phone was moving too fast for a sharp picture |
| `skippedUnplaced` | Depth images left out because the camera position at their moment was not known |
| `depthLagMs` | Typical delay between a camera picture and the depth image worked out from it |
| `usableDepth` | Share of all depth pixels that were certain enough to use, 0 to 1 |
| `durationSeconds` | How long the scan took |
| `recording` | The recording's file name, when one was kept |

## `recording.bin`

Every depth image the model was built from, in the order they were taken, without colour. The app keeps it unless "Keep depth recording" is switched off in Settings.

The file starts with the 8 bytes `BSREC1\n\0`, followed by one record per depth image. A record is a 4-byte big-endian length and then that many bytes of zlib-compressed data. Unpacked, a record is (little-endian):

| Bytes | Type | Meaning |
|---|---|---|
| 8 | int64 | Time of the depth image, nanoseconds |
| 8 | int64 | Time of the camera frame it arrived with, nanoseconds |
| 4 + 4 | int32 × 2 | Width and height |
| 16 | float32 × 4 | `fx`, `fy`, `cx`, `cy` at this size |
| 64 | float32 × 16 | Camera-to-world pose at the depth image's time, column-major, as for keyframes |
| 4 | int32 | Flags; bit 0 set means confidence follows the depth |
| 2 × width × height | uint16 | Depth in millimetres along the viewing axis, row by row; 0 means none |
| width × height | uint8 | Confidence, 0 (none) to 255 (certain), row by row; only when flagged |

A recording that ends in the middle of a record (the app was closed during a scan) is valid up to its last complete record.
