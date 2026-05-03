# Smart Navigation System for Visually Impaired

A native Android app that combines **real-time obstacle detection** (YOLOv8n on-device) with **GPS navigation** (Google Maps + Directions) and a fully **TalkBack-accessible UI** designed for visually impaired users.

---

## Features

- **Real-time obstacle detection** with bounding boxes
  - YOLOv8n (highest-accuracy lite model, 80 COCO classes)
  - Color-coded boxes: 🔴 Close • 🟡 Medium • 🟢 Far (based on box-to-frame ratio)
  - Labels show object name + confidence (e.g., "Person 87%")
  - GPU delegate enabled (NNAPI fallback) for speed
- **Voice feedback (TTS)**
  - Position-aware: "Person on your left", "Chair ahead", "Car on your right"
  - 3-second cooldown per object class to prevent spam
  - **Urgency override** for close obstacles ("Warning! Person directly ahead")
- **GPS navigation**
  - Google Maps SDK with route polyline
  - Google Places Autocomplete for destination search
  - Turn-by-turn voice directions
  - Off-route detection + automatic recalculation
- **Accessible UI**
  - High contrast (pure black background, vivid accents)
  - All buttons ≥ 80dp with descriptive `contentDescription`
  - Voice greeting on launch
  - Full TalkBack support throughout

---

## Tech stack

| Component | Tech |
|-----------|------|
| Language | Kotlin |
| Min SDK | 26 (Android 8.0) |
| Camera | CameraX 1.3.1 |
| ML | TensorFlow Lite 2.14 + GPU/NNAPI delegate |
| Model | YOLOv8n (640×640 float32) |
| TTS | Android `TextToSpeech` API |
| Location | FusedLocationProviderClient |
| Maps | Google Maps SDK 18.2 |
| Places | Places SDK 3.4 |
| Networking | OkHttp 4.12 |
| Async | Kotlin Coroutines |

---

## Setup Instructions

### 1. Open in Android Studio

Open the project root folder in **Android Studio Hedgehog (2023.1)** or newer. Let Gradle sync.

> **Note about `gradle-wrapper.jar`:** This ZIP includes `gradlew`, `gradlew.bat`, and `gradle-wrapper.properties` but **not** the `gradle-wrapper.jar` (it's a binary file). When you open the project, Android Studio will automatically download it. If for some reason it doesn't, run `gradle wrapper` from the command line, or just open the project in Android Studio — it always handles this for you.

### 2. Add the YOLOv8n TFLite model

Place `yolov8n_float32.tflite` into:

```
app/src/main/assets/yolov8n_float32.tflite
```

**Easiest way to get the model:**

```bash
pip install ultralytics
python -c "from ultralytics import YOLO; YOLO('yolov8n.pt').export(format='tflite', imgsz=640)"
```

This produces `yolov8n_float32.tflite`. Copy it into `app/src/main/assets/`.

(Alternative: pre-converted models on Hugging Face — search "yolov8n tflite".)

### 3. Get a Google Maps API Key

1. Go to https://console.cloud.google.com/
2. Create a project (or pick an existing one)
3. Enable these APIs:
   - **Maps SDK for Android**
   - **Places API**
   - **Directions API**
4. Create an API key under **Credentials** → **Create credentials** → **API key**
5. (Recommended) restrict the key to your Android app's package name + SHA-1 fingerprint

### 4. Add the API key to `local.properties`

Open `local.properties` in the project root and replace the placeholder:

```properties
MAPS_API_KEY=AIzaSy...your_actual_key_here
```

The build script reads this and injects it into the manifest at build time, so the key never gets committed to git.

### 5. Run

Connect a physical Android device (camera + GPS won't work in the emulator) and hit **Run**.
On launch, the app will speak "Smart Navigation is ready..." and display two large buttons.

---

## Project Structure

```
app/src/main/
├── AndroidManifest.xml
├── assets/
│   ├── yolov8n_float32.tflite      ← YOU ADD THIS
│   └── coco_labels.txt
├── java/com/smartnav/
│   ├── SmartNavApp.kt              (Application class — initializes Places SDK)
│   ├── MainActivity.kt             (entry point, hosts NavHostFragment)
│   ├── detection/
│   │   ├── CameraFragment.kt       (CameraX + ImageAnalysis pipeline)
│   │   ├── ObjectDetector.kt       (YOLOv8 TFLite inference + NMS)
│   │   ├── BoundingBoxOverlay.kt   (custom Canvas View overlay)
│   │   └── DetectionResult.kt      (data class)
│   ├── navigation/
│   │   ├── NavigationFragment.kt   (Google Maps + voice directions)
│   │   ├── DirectionsHelper.kt     (Directions API + polyline decode)
│   │   └── LocationHelper.kt       (FusedLocationProvider wrapper)
│   ├── tts/
│   │   └── VoiceManager.kt         (TTS with cooldown + urgency)
│   └── ui/
│       ├── HomeFragment.kt         (landing screen)
│       └── SettingsFragment.kt     (TTS speed + confidence sliders)
└── res/
    ├── layout/                     (XML for all 4 screens)
    ├── values/colors.xml           (high-contrast palette)
    ├── values/themes.xml
    ├── values/strings.xml          (with TalkBack contentDescriptions)
    ├── navigation/nav_graph.xml
    └── xml/                        (backup rules)
```

---

## How the detection pipeline works

```
CameraX PreviewView          ← user sees this
       │
CameraX ImageAnalysis        ← runs on a single background executor
       │  (every frame, dropped if previous still processing)
       ▼
YUV → Bitmap → 640×640 float32 [0,1]
       │
TFLite Interpreter (GPU/NNAPI)
       │  output: [1, 84, 8400]
       ▼
Decode predictions, filter by confidence
       │
Non-Max Suppression (per class)
       │
Scale boxes to PreviewView coords
       ▼
   ┌────────┴─────────┐
   ▼                  ▼
BoundingBoxOverlay  VoiceManager
.setResults()       .announceObstacle()
   │                  │
invalidate()       TTS engine
   ▼                  ▼
Canvas redraw     "Chair ahead"
```

**Why YOLOv8n?**
Best-in-class accuracy among sub-10MB lite models. mAP 37.3 on COCO at 640×640 — significantly better than COCO-SSD MobileNet.

---

## Tuning Knobs

| Where | What | Default |
|-------|------|---------|
| `ObjectDetector.confidenceThreshold` | Minimum confidence to keep a detection | 0.50 |
| `ObjectDetector.IOU_THRESHOLD` | NMS overlap threshold | 0.45 |
| `ObjectDetector.MIN_BOX_PIXELS` | Filter tiny boxes (anti-noise) | 30 px |
| `VoiceManager.COOLDOWN_MS` | Per-class anti-spam cooldown | 3000 ms |
| Risk thresholds in `computeRisk` | Box area % thresholds for red/yellow/green | 25% / 8% |

The Settings screen lets the user adjust speech rate and confidence threshold at runtime.

---

## Permissions Requested at Runtime

- `CAMERA` — for obstacle detection
- `ACCESS_FINE_LOCATION` — for GPS navigation
- `INTERNET` — for Maps tiles + Directions API (declared in manifest, granted automatically)

---

## Performance Notes

- TFLite interpreter is created **once** in the fragment and reused across frames.
- `ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST` drops stale frames automatically.
- An additional `isProcessing` flag prevents queuing frames when inference is slow.
- The detector defaults to **GPU delegate**, falling back to **NNAPI**, then CPU.
- On a Snapdragon 7-series device, expect ~15-25 FPS end-to-end.

---

## Known Limitations

- COCO doesn't include "stairs" or "doors" as a class. To detect those, you'd need to fine-tune YOLOv8 on a custom dataset (e.g., `mit-indoor-scenes` or a custom collection) and replace `yolov8n_float32.tflite` + `coco_labels.txt`.
- The Directions API call is unauthenticated besides the API key — restrict your key in Google Cloud Console.
- Speech feedback is English. To localize, change `Locale.US` in `VoiceManager.kt` and translate `strings.xml`.

---

## License

This is a project skeleton for educational/research use. Google Maps usage is subject to Google's Terms of Service.
