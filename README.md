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

## Android Auto can't hear you?

If the USB camera has a microphone, Android may switch to it and stop using the head unit's own mic
input. On the test unit, Android Auto (through ZLink) was listening to the dash cam, so voice commands
failed. This fixed it:

    adb shell settings put secure usb_audio_automatic_routing_disabled 1
    adb reboot

It stops Android from switching to any USB audio device by itself, including USB headsets and
speakers. To undo it:

    adb shell settings delete secure usb_audio_automatic_routing_disabled
    adb reboot

Dash DVR records no sound, so this does not affect recordings.

Other microphone notes for the ATOTO S8 (S84G209P):

- **Single or Dual mic** (factory settings): Android Auto heard voice commands only on **Dual**, even
  with one external mic plugged in. On **Single** it heard nothing.
- **Built-in mics:** both work, but they seem to switch off while an external mic is plugged in, so
  they look dead if you test them that way.
- **External or built-in:** from the driver's seat, speech stood out from the background noise by about
  17-18 dB on the external mic and 10-15 dB on the built-in ones. This is a rough comparison, because
  they were not measured at the same time.

These notes come from one head unit, tested while parked. Phone calls and road noise were not tested.

## Status

Tested on one head unit with one camera. Recording to a USB drive has not been tested.

## Build

Needs JDK 17, Gradle 8.7 and an Android SDK with build-tools 34.0.0 and platform android-34. Set
`ANDROID_HOME`, then run:

    gradle assembleDebug

USB camera support comes from [UVCAndroid](https://github.com/shiyinghan/UVCAndroid).
