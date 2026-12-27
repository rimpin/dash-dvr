# Dash DVR

A loop-recording dash cam app for an Android head unit, using a USB camera. Written for an ATOTO S8
(S84G209P, Android 13).

- Starts recording when the head unit boots or the camera is plugged in
- Records 3-minute H.264 clips as MPEG-TS, so a clip cut off by a power loss still plays
- Stamps the date, time and GPS position on the video
- Deletes the oldest clips when space runs low; **Lock clip** protects the current one
- Saves to the head unit, a microSD card or a USB drive, in `DashDVR` (`Movies/DashDVR` on the head unit)

Clips contain your GPS position. Keep that in mind before sharing one.

## Camera

Only one camera is recognized: USB ID `0c45:6366` (Sonix). For another one, change the IDs in
`RecorderService.java` and `res/xml/device_filter.xml`.

## Status

Tested on one head unit with one camera. Recording to a USB drive has not been tested.

## Build

Needs JDK 17, Gradle 8.7 and an Android SDK with build-tools 34.0.0 and platform android-34. Set
`ANDROID_HOME`, then run:

    gradle assembleDebug

USB camera support comes from [UVCAndroid](https://github.com/shiyinghan/UVCAndroid).
