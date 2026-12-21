# FilmColorLab — Android Pro Film Simulation & Color Science Camera

Ứng dụng Android (Kotlin + Jetpack Compose + CameraX/Camera2 Interop + OpenGL ES 3.0) tái tạo màu phim và đặc tính quang học của 5 hãng: **Fujifilm, Leica, Ricoh GR, Panasonic Lumix, và Kodak**.

## 1. Cấu Trúc Thư Mục Dự Án
```text
FilmColorLab/
├── settings.gradle.kts
├── build.gradle.kts
├── gradle.properties
└── app/
    ├── build.gradle.kts
    ├── proguard-rules.pro
    └── src/main/
        ├── AndroidManifest.xml
        ├── assets/
        │   ├── luts/
        │   │   └── neutral_filmic_17.cube
        │   ├── profiles/
        │   │   └── film_profiles.json        # 26 Film Profiles đầy đủ 5 hãng
        │   └── shaders/
        │       ├── vertex_quad.glsl
        │       ├── pass1_color_science.glsl  # Linear RGB, 3x3 Matrix, 8-band HSL, Tetrahedral 3D LUT, ACES Filmic Curve
        │       ├── pass2_optics_microcontrast.glsl # Bilateral Micro-Contrast (Leica 3D Pop) + ML Kit Bokeh
        │       ├── pass3_halation_bloom_extract.glsl
        │       ├── pass4_gaussian_blur.glsl
        │       └── pass5_composite_grain_vignette.glsl # Bloom, Halation, Luminance-masked Simplex Grain, Vignette
        └── java/com/filmcolorlab/
            ├── MainActivity.kt
            ├── camera/CameraManager.kt       # CameraX + Camera2 Interop (ISO, Shutter, Kelvin, AE/AF Lock, Horizon, Histogram)
            ├── data/ProfileRepository.kt     # Preset loader + Custom Recipe JSON + .cube importer
            ├── engine/
            │   ├── CubeLutParser.kt          # .cube (17/33/64) parser -> GL_TEXTURE_3D
            │   ├── DepthBokehEngine.kt       # ML Kit Subject Segmentation depth mask
            │   ├── ExifExporter.kt           # Full-res JPEG/PNG + EXIF Recipe writer
            │   ├── GlShaderUtils.kt          # GLSL compiler + GL_RGBA16F Linear FBOs
            │   └── ImageProcessor.kt         # 5-pass OpenGL ES 3.0 Renderer (60fps Live + Offscreen Full-Res)
            ├── model/FilmModels.kt
            └── ui/
                ├── camera/CameraScreen.kt
                ├── components/CameraDials.kt # Tactile Haptic Dials, RGB Histogram, Horizon Level
                ├── editor/EditorScreen.kt
                └── theme/Theme.kt
```

## 2. Hướng Dẫn Build File `.apk`
1. Mở thư mục `FilmColorLab/` bằng **Android Studio Ladybug (2024.2+)** (JDK 17, Android SDK 35).
2. Chờ Gradle Sync tải các thư viện (CameraX, Compose BOM, ML Kit, Coroutines, Serialization).
3. Chạy lệnh build APK từ Terminal của Android Studio:
   - **Debug APK (cài test trực tiếp):**
     ```bash
     ./gradlew assembleDebug
     ```
     File output: `app/build/outputs/apk/debug/app-debug.apk`
   - **Release APK (tối ưu R8/ProGuard):**
     ```bash
     ./gradlew assembleRelease
     ```
     (Ký số bằng keystore qua `Build -> Generate Signed Bundle / APK`).

## 3. Cách Thêm File `.cube` 3D LUT Thật (33x33x33 hoặc 64x64x64)
1. **Nhúng sẵn trong app:** Chép file `.cube` chuẩn (ví dụ: `fuji_classic_chrome_33.cube`, `kodak_portra_400_64.cube`) vào `app/src/main/assets/luts/`.
2. Mở `app/src/main/assets/profiles/film_profiles.json` và gán đường dẫn vào trường `"lutAssetPath"`:
   ```json
   "lutAssetPath": "luts/fuji_classic_chrome_33.cube"
   ```
3. **Import trực tiếp trên điện thoại (Lumix Real-Time LUT style):** Mở **Film Editor** -> nhấn biểu tượng **Upload (.cube)** trên thanh công cụ để nạp bất kỳ file `.cube` nào từ bộ nhớ máy, app sẽ tự parse sang `GL_TEXTURE_3D` (`GL_RGB16F`) và nội suy **Tetrahedral** theo thời gian thực.
