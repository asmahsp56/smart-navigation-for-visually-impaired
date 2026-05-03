PLACE THE YOLOV8N TFLITE MODEL FILE HERE
==========================================

Required filename: yolov8n_float32.tflite

How to obtain it
----------------

OPTION 1 (easiest) — Download a pre-converted model:
  Hugging Face mirror:
  https://huggingface.co/qualcomm/Yolo-v8-Detection-Quantized
  (or search "yolov8n tflite" on Hugging Face / Kaggle Models)

OPTION 2 — Convert yourself (recommended for highest accuracy):
  pip install ultralytics
  python -c "from ultralytics import YOLO; YOLO('yolov8n.pt').export(format='tflite', imgsz=640)"
  Then copy yolov8n_float32.tflite into this folder.

Expected input  : float32 [1, 640, 640, 3] normalized to [0,1]
Expected output : float32 [1, 84, 8400]
Trained on      : COCO (80 classes — see coco_labels.txt)

If your model is INT8 quantized, you'll need to adjust ObjectDetector.kt
to use INT8 input/output buffers — float32 is recommended for accuracy.
