# Privacy Policy — RoadWatch by CivicDrive Labs

**Effective Date:** December 14, 2026  
**Developer:** CivicDrive Labs  
**Package ID:** `com.civicdrivelabs.roadwatch`

## 1. 100% On-Device Architecture (Zero Servers, Zero Data Collection)
RoadWatch is engineered as a **strictly offline, on-device AI dashcam**. CivicDrive Labs does **not** operate cloud servers, does **not** collect personal information, does **not** track analytics or telemetry, and does **not** transmit your videos, photos, GPS coordinates, or contacts to CivicDrive Labs or any third party.

## 2. Permissions & How They Are Used Locally
- **Camera (`CAMERA`):** Used strictly while recording dashcam video segments into your phone's private temporary rolling buffer (`cacheDir`) and capturing evidence snapshots when an incident is flagged. RoadWatch records **silent video only** — cabin audio/microphone is never accessed or recorded.
- **Location (`ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION`):** Used locally on your device to stamp GPS coordinates, speed, and road direction onto evidence clips and to pause recording automatically inside your offline Home and Office Safe Zones. Location coordinates remain strictly on your device unless you explicitly choose to share a report via WhatsApp or open a pin in Google Maps.
- **Bluetooth (`BLUETOOTH_CONNECT`) & Activity Recognition (`ACTIVITY_RECOGNITION`):** Used locally to auto-arm recording when connected to your car stereo and pause recording when you park and walk away.
- **Wi-Fi State (`ACCESS_WIFI_STATE`):** Used locally to recognize your user-configured Home or Office Wi-Fi networks so dashcam recording stays paused indoors.
- **Phone (`CALL_PHONE` — Optional):** Used only if you explicitly opt in to the severe-collision emergency countdown feature to dial Indian emergency helplines (`108` / `112` / `1033`).
- **Notifications (`POST_NOTIFICATIONS`):** Used to display the required foreground dashcam status notification and crash alerts.

## 3. Data Storage, Retention & User Control
- Temporary rolling video footage is stored privately inside app cache and continuously overwritten once your chosen storage limit (1–16 GB) is reached.
- Flagged evidence clips are saved to your device's Photos (`Movies/RoadWatch`) and automatically deleted after your chosen retention period (default 7 days), unless you manually mark a clip as **Protected** (e.g., priority accident footage).
- Sharing any incident report to Traffic Police via WhatsApp or dialing emergency services is always under your direct control.
- You can delete any clip or clear all temporary storage anytime inside the app, or remove all data permanently by uninstalling RoadWatch.

## 4. Children's Privacy
RoadWatch is designed for licensed vehicle drivers and is not directed to children under 13.

## 5. Contact
For privacy questions or support, contact **CivicDrive Labs** via the developer contact email listed on the RoadWatch Google Play Store listing.
