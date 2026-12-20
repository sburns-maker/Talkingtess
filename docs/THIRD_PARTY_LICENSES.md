# Third-Party Licenses & Asset Provenance

TalkingTess v2 (`antigravity-avatar-v2`) bundles and derives from the following open-source software, 3D facial topology, and authorized character assets. All bundled notices are also packaged inside the Android APK at `assets/THIRD_PARTY_LICENSES.txt`.

---

## 1. USC ICT-FaceKit (FaceXModel Light Topology & 53 Expression Blendshapes)

- **Source:** https://github.com/ICT-VGL/ICT-FaceKit (`FaceXModel` — Light version)
- **Usage:** Base facial topology (`generic_neutral_mesh.obj`), Light Stage identity PCA modes, and 53 ARKit-compatible facial expression blendshapes used to build `android/app/src/main/assets/models/tess_v2.glb`.
- **License:** MIT License (full redistribution, modification, and binary distribution permitted with the notice below retained).

```text
MIT License

Copyright (c) 2020 USC Institute for Creative Technologies

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

---

## 2. Google Filament (`filament-android`, `gltfio-android`, `filament-utils-android` 1.56.0)

- **Source:** https://github.com/google/filament
- **License:** Apache License 2.0 (Copyright Google LLC)

---

## 3. AndroidX, Jetpack Compose, Material 3, Kotlin Coroutines & OkHttp

- **AndroidX / Jetpack Compose / Material 3:** Apache License 2.0 (Copyright The Android Open Source Project)
- **Kotlin Standard Library & Coroutines:** Apache License 2.0 (Copyright JetBrains s.r.o.)
- **OkHttp 4.12.0:** Apache License 2.0 (Copyright Square, Inc.)

---

## 4. Character Textures, Hair, Clothing & Studio Backdrop

- **Canonical Tess Facial Appearance:** Projected PBR skin, blue-green iris, platinum-champagne blonde hair strand atlas, charcoal knit sweater, and sunlit bokeh backdrop (`studio_backdrop.jpg`) were generated specifically for TalkingTess v2 from the repository owner's authorized canonical Tess reference photographs. No third-party stock photos or restricted commercial 3D assets are bundled.
