# Remote Camera (Android, Bluetooth)

One Android phone records video. A second Android phone controls it over Bluetooth:
**Start**, **Pause/Resume**, **Stop**, **Save**. No internet or Wi-Fi needed.

- **Stop** ends the recording and keeps it ready (not in the gallery yet).
- **Save** puts the video in the camera phone's gallery under *Movies/RemoteCamera*.
  Pressing Save while recording stops first, then saves.
- Starting a new recording discards a previous one that was never saved.

Requires Android 10 or newer on both phones.

## 1. Build the APK (pick one)

**A. Android Studio (on a computer)**
1. Install Android Studio (free) and open this folder (File > Open).
2. Wait for it to finish syncing, then choose **Build > Build App Bundle(s) / APK(s) > Build APK(s)**.
3. The file appears at `app/build/outputs/apk/debug/app-debug.apk`.
   (Or plug a phone in with USB debugging on and press Run to install directly.)

**B. GitHub, no software to install**
1. Create a new repository on github.com and upload everything in this folder
   (including the hidden `.github` folder).
2. Open the **Actions** tab. The "Build APK" job runs automatically (about 5 minutes).
3. Open the finished run and download **RemoteCamera-apk** under Artifacts. Unzip it to get `app-debug.apk`.

## 2. Install on both phones
Copy `app-debug.apk` to each phone (USB, email, Drive…), tap it, and allow
"Install unknown apps" for the app you opened it with when Android asks.

## 3. Use it
1. **Pair the phones once**: Settings > Connected devices > Pair new device, on both phones.
2. Camera phone: open Remote Camera > **This phone is the CAMERA**. Allow camera, microphone and Nearby devices.
3. Remote phone: open Remote Camera > **This phone is the REMOTE**, then tap the camera phone's name.
4. Use the four buttons. The remote shows status and a running timer.

## Tips
- Keep the camera app on screen while recording (the screen is kept awake automatically).
  Switching apps or locking the camera phone stops the recording.
- Bluetooth range is roughly 10 m / 30 ft, less through walls.
- If the remote disconnects, recording keeps going on the camera phone. Tap its name again to reconnect.
