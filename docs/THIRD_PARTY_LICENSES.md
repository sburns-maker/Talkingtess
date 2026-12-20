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

## 2. Google Filament (`filament-android`, `gltfio-android`, `filament-utils-android` 1.70.0)

- **Source:** https://github.com/google/filament
- **License:** Apache License 2.0 (Copyright Google LLC)

---

## 3. AndroidX, Jetpack Compose, Material 3, Kotlin Coroutines, OkHttp & Commons Compress

- **AndroidX / Jetpack Compose / Material 3:** Apache License 2.0 (Copyright The Android Open Source Project)
- **Kotlin Standard Library & Coroutines:** Apache License 2.0 (Copyright JetBrains s.r.o.)
- **OkHttp 4.12.0:** Apache License 2.0 (Copyright Square, Inc.)
- **Apache Commons Compress 1.27.1:** Apache License 2.0 (Copyright The Apache Software Foundation)

---

## 4. On-Device AI & Offline Neural Speech

- **llama.cpp & ggml:** MIT License (Copyright 2023–2026 The ggml authors) — https://github.com/ggml-org/llama.cpp
- **Qwen3 model weights** (optional runtime download, not bundled in APK): Apache License 2.0 (Alibaba Cloud / Qwen Team)
- **sherpa-onnx v2.0.4** (GPL-free Android static AAR): Apache License 2.0 (Copyright Xiaomi Corporation / Next-gen Kaldi team) — https://github.com/k2-fsa/sherpa-onnx
- **ONNX Runtime** (statically linked inside `libsherpa-onnx-jni.so`): MIT License (Copyright Microsoft Corporation) — https://github.com/microsoft/onnxruntime
- **Kokoro-82M voice weights & English Text Normalization FST** (optional runtime download, not bundled in APK): Apache License 2.0 — https://huggingface.co/hexgrad/Kokoro-82M

---

## 5. Character Textures, Hair, Clothing & Studio Backdrop (v2.3.0 Living Avatar)

- **Canonical Tess Facial Appearance:** Projected PBR skin, blue-green slate-teal iris, platinum-champagne blonde hair card atlas, wispy flyaway layer, sculpted feminine charcoal ribbed knit sweater, shaded ivory teeth, and warm sunlit home-study backdrop (`studio_backdrop.jpg`) were procedurally built for TalkingTess v2.3.0 from the repository owner's authorized canonical Tess reference photographs (`tools/build_tess_textures_v3.py`, `tools/build_tess_canonical_glb.py`). No third-party stock photos or restricted commercial 3D assets are bundled.
