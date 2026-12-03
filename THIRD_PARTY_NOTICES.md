# Third-party components

## Shipped in this repository

| Component | Where | Licence |
|---|---|---|
| [three.js](https://threejs.org/) 0.187.0 (core, GLTFLoader, OrbitControls, BufferGeometryUtils, SkeletonUtils) | `web/viewer/lib/three/` | MIT, see `web/viewer/lib/three/LICENSE` |
| [fflate](https://github.com/101arrowz/fflate) 0.8.3 | `web/viewer/lib/fflate/` | MIT, see `web/viewer/lib/fflate/LICENSE` |
| Marching cubes lookup tables, taken from three.js `examples/jsm/objects/MarchingCubes.js` (after Paul Bourke's public-domain tables) | `core/src/main/kotlin/com/buildingscanner/core/recon/McTables.kt` | MIT |

## Linked into the app at build time

| Component | Licence |
|---|---|
| [ARCore SDK for Android](https://github.com/google-ar/arcore-android-sdk) | Apache 2.0, with Google's [additional terms](https://developers.google.com/ar/develop/terms) |
| [Anthropic Java SDK](https://github.com/anthropics/anthropic-sdk-java) and its dependencies (OkHttp, Jackson, Kotlin standard library) | MIT / Apache 2.0 |
| AndroidX, Jetpack Compose, Material 3 | Apache 2.0 |
| Kotlin, kotlinx.coroutines, kotlinx.serialization | Apache 2.0 |

This application runs on Google Play Services for AR (ARCore), which is provided by Google LLC and governed by the [Google Privacy Policy](https://policies.google.com/privacy).
