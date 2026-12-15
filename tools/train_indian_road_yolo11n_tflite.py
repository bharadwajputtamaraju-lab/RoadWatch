"""
RoadWatch by CivicDrive Labs — Indian Road YOLOv11n INT8 TFLite Training & Export Pipeline
===========================================================================================
Run on Google Colab (T4/L4 GPU, Python 3.10/3.11) to fine-tune open-source Ultralytics YOLOv11n
on Indian traffic datasets (IIIT-H Indian Driving Dataset + Indian Helmet / Plate / Pothole sets)
and export an INT8 quantized `.tflite` candidate for evaluation. The exported file is not a
drop-in RoadWatch model until its contract has been validated against the app's runtime.

Usage (Colab):
  !pip install -q ultralytics>=8.3.0 tensorflow>=2.16.0 onnx>=1.16.0 onnx2tf
  !python train_indian_road_yolo11n_tflite.py --data idd_roadwatch.yaml --epochs 60 --imgsz 512

Recommended Unified Dataset Classes (`idd_roadwatch.yaml`):
  0: car
  1: motorcycle
  2: auto_rickshaw
  3: bus
  4: truck
  5: person
  6: rider_with_helmet
  7: rider_no_helmet
  8: license_plate
  9: traffic_light_red
  10: traffic_light_green
  11: pothole

Before any app integration, validate the exported model's input/output contract and required
metadata, map dataset class indices/names to an explicitly approved runtime class allowlist, and
confirm the app's runtime decoder supports the export's output format. Evaluate representative
INT8 accuracy (including on target devices) and review the licenses/terms for the base weights,
datasets, and resulting model. MediaPipe ObjectDetector IMAGE requires a compatible task/model
contract; an arbitrary YOLO TFLite export is not interchangeable and IMAGE mode does not produce
track IDs or speed.
"""

import argparse
from pathlib import Path


def main() -> None:
    parser = argparse.ArgumentParser(description="Train & export YOLOv11n INT8 TFLite for RoadWatch India")
    parser.add_argument("--data", type=str, default="idd_roadwatch.yaml", help="Path to YOLO data.yaml")
    parser.add_argument("--base-weights", type=str, default="yolo11n.pt", help="Pretrained YOLO11n checkpoint")
    parser.add_argument("--epochs", type=int, default=60, help="Training epochs")
    parser.add_argument("--imgsz", type=int, default=512, help="Input size (416 or 512 recommended for mobile)")
    parser.add_argument("--batch", type=int, default=32, help="Batch size")
    parser.add_argument("--project", type=str, default="runs/roadwatch_india", help="Output run directory")
    args = parser.parse_args()

    from ultralytics import YOLO

    print(f"[RoadWatch] Loading base weights: {args.base_weights}")
    model = YOLO(args.base_weights)

    print(f"[RoadWatch] Training on {args.data} for {args.epochs} epochs @ {args.imgsz}px...")
    model.train(
        data=args.data,
        epochs=args.epochs,
        imgsz=args.imgsz,
        batch=args.batch,
        project=args.project,
        name="yolo11n_indian_roads",
        hsv_h=0.015,
        hsv_s=0.6,
        hsv_v=0.4,
        degrees=3.0,
        translate=0.1,
        scale=0.4,
        fliplr=0.5,
        mosaic=0.8,
        patience=15,
    )

    best_pt = Path(args.project) / "yolo11n_indian_roads" / "weights" / "best.pt"
    print(f"[RoadWatch] Exporting INT8 quantized TFLite from {best_pt}...")
    trained = YOLO(str(best_pt))
    exported = trained.export(
        format="tflite",
        int8=True,
        imgsz=args.imgsz,
        data=args.data,
        nms=True,
    )
    print(f"[RoadWatch] Export complete: {exported}")
    print("[RoadWatch] This export is a candidate artifact, not a drop-in app model.")
    print("[RoadWatch] Before integration, validate model I/O and required metadata against the")
    print("[RoadWatch] runtime decoder; map class indices/names to an approved runtime allowlist;")
    print("[RoadWatch] evaluate representative INT8 accuracy on target devices; and review licenses")
    print("[RoadWatch] for the base weights, datasets, and resulting model.")
    print("[RoadWatch] MediaPipe ObjectDetector IMAGE expects a compatible task/model contract;")
    print("[RoadWatch] arbitrary YOLO TFLite exports are not interchangeable.")


if __name__ == "__main__":
    main()
