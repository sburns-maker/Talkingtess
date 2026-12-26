# Third-Party Licenses & Asset Provenance

Starting in **Mini Tess v2.8.0**, the legacy 3D human avatar, Google Filament 1.70.0 renderer, ICT-FaceKit mesh (`tess_v2.glb`), and portrait/studio backdrop bitmaps have been retired and removed from the Android application. Mini Tess renders exclusively with native Jetpack Compose vector graphics. All bundled notices are packaged inside the Android APK at `assets/THIRD_PARTY_LICENSES.txt`.

---

## 1. On-Device AI & Hardware Acceleration

- **llama.cpp & ggml:** MIT License (Copyright 2023–2026 The ggml authors) — https://github.com/ggml-org/llama.cpp
- **ARM KleidiAI** (ARM64 NEON/dotprod/i8mm/SME quantized CPU kernels): Apache License 2.0 — https://github.com/ARM-software/kleidiai
- **Khronos Vulkan-Headers** (v1.3.275 headers used to compile `ggml-vulkan`): Apache License 2.0 / MIT — https://github.com/KhronosGroup/Vulkan-Headers
- **shaderc / glslang / SPIRV-Tools / SPIRV-Headers** (used to build `ggml-vulkan` shaders): Apache License 2.0 / BSD-3-Clause — https://github.com/google/shaderc
- **Qwen3 model weights** (optional runtime download, never bundled in APK): Apache License 2.0 (Alibaba Cloud / Qwen Team)

---

## 2. Offline Neural Speech

- **sherpa-onnx v2.0.4** (GPL-free Android static AAR): Apache License 2.0 (Copyright Xiaomi Corporation / Next-gen Kaldi team) — https://github.com/k2-fsa/sherpa-onnx
- **ONNX Runtime** (statically linked inside `libsherpa-onnx-jni.so`, includes CPU and XNNPACK execution providers): MIT License (Copyright Microsoft Corporation) — https://github.com/microsoft/onnxruntime
- **Kokoro-82M voice weights & English Text Normalization FST** (optional runtime download, never bundled in APK): Apache License 2.0 — https://huggingface.co/hexgrad/Kokoro-82M

---

## 3. Android Framework, Networking & Packaging

- **AndroidX / Jetpack Compose / Material 3 / CameraX:** Apache License 2.0 (Copyright The Android Open Source Project)
- **Kotlin Standard Library & Coroutines:** Apache License 2.0 (Copyright JetBrains s.r.o.)
- **OkHttp 4.12.0:** Apache License 2.0 (Copyright Square, Inc.)
- **Apache Commons Compress 1.27.1:** Apache License 2.0 (Copyright The Apache Software Foundation)
- **Google ML Kit Image Labeling 17.0.9:** On-demand local scene classification (no image upload)
