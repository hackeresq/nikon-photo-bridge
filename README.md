# Nikon Photo Bridge

A small Android app that copies photos from compatible Nikon cameras to a mobile phone as they are taken and enables remote control of the camera. It acts as a lightweight alternative to SnapBridge.

## How it works

- The camera hosts its own Wi-Fi network (**Network menu > Connect to smart device > Wi-Fi connection**).
  The app connects to the camera over it and copies each new photo in the background. Photos taken while
  the phone was away are copied when it reconnects, as long as receiving stayed on.
- For RAW + JPEG only the JPEG is copied. Videos stay on the card.
- The app joins the camera's network as a local-only link, so the phone keeps its
  normal internet connection, and rejoins when the camera wakes from sleep. After 15
  minutes without the camera it only checks when the screen turns on and about every ten minutes, to save battery.
- Photos go to `DCIM/Nikon` (configurable in settings).
- FTP is available as a backup, under **How photos get to this phone** in settings. The camera then sends the photos itself, which needs an FTP profile on the camera.

## Install

Open the repository's **Releases** page on the phone, download `photo-bridge.apk` from
the latest release and install it. It needs Android 12 or newer on a 64-bit ARM phone.

## Set up

The app walks you through this the first time it opens. To do it by hand, open settings with the gear icon:

1. Tap **Choose from nearby networks** to pick the camera's Wi-Fi, or type its name,
   then enter its key (the camera shows both when its Wi-Fi connection is on). Android does not let apps read saved networks or their keys, and
   listing nearby ones needs precise location access.
2. Go back, switch on **Receive photos** and approve the camera's network when Android asks.

To use FTP instead, choose it in settings and enter a username, password and port. On the camera (**Network menu > Connect to FTP server**), the profile needs:

- Server type: FTP
- Server address: the address shown in the app once it has joined the camera's network
- Port, username and password: as entered in the app
- Options > Auto upload: ON
- Options > Upload RAW + JPEG as: JPEG only (recommended, keeps transfers fast)

If the camera and phone are both on another network, such as home Wi-Fi with the camera in station mode, turn off **Join the camera's Wi-Fi automatically**. For the camera connection, also enter the camera's IP address.

## Past photos

**Past photos**, on the home screen, copies photos that were already on the camera, from the last minutes, hours or days. It
skips the ones this app has saved before, videos, and RAW files that have a JPEG. The time goes by the camera's clock.

If **Receive photos** is off it stays off: the app connects for this only, and disconnects afterwards.

It uses the same connection as remote control, also if you receive photos over FTP: with FTP only the camera can send photos.

## Location

There are two ways to get a location into your photos:

- **On the phone:** turn on **Add location to received photos** in settings. Received JPEGs get the phone's location from the moment they were taken. The originals on the card do not change.
- **In the camera:** **Share location** on the home screen sends the phone's location to the camera over
  Bluetooth, so RAW files get it too. It is on by default once the camera is paired. The camera keeps one connection at a time, so sharing pauses while photos are received. This works on a Z5II.

  This happens while the app is open. **Share location in the background**, in settings, also does it with the app
  closed: Android listens for the camera and wakes the app when it turns on. It needs location access all the time,
  and the camera linked to the app. The location is only looked up while connected to the camera.

## Remote control

**Remote control**, on the home screen, is built on
[libgphoto2](https://github.com/gphoto/libgphoto2). It shares the camera connection with photo
transfer, so switching between them needs nothing on the camera, unless you use FTP.

Tap the live view picture to focus on that spot. Shutter speed, aperture, ISO and exposure compensation can be
changed under it, as far as the camera allows in its current mode.

Live view disables the camera's own buttons. It stops when you turn it off or leave the screen, and
photos keep transferring.

Live view, tap to focus and the shutter work on a Z5II. On the camera, end any FTP
connection and turn on **Network menu > Connect to smart device > Wi-Fi connection**. If connecting fails, **Copy connection log** shows
what the camera answered.

## Build

```
git submodule update --init
./gradlew assembleDebug testDebugUnitTest
```

Release builds run on GitHub only when `version.txt` changes on `main`, or when started
from the **Actions** tab. Other pushes build nothing. They need two repository secrets:

- `SIGNING_KEY_BASE64`: the signing key file (alias `photobridge`), base64 encoded
- `SIGNING_PASSWORD`: its password

Keep a private backup of both. An update only installs over an app signed with the same key.

## Licenses

Photo Bridge is Copyright (C) 2026 hackerESQ and licensed under the
[GNU Affero General Public License, version 3](LICENSE).

The Bluetooth protocol code is adapted from [nsg](https://github.com/hurui200320/nsg) (AGPL 3.0),
which builds on [furble](https://github.com/gkoh/furble).

libgphoto2 is LGPL 2.1 and is built from unmodified source as separate shared libraries.
The [Barlow](https://github.com/jpt/barlow) font is under the SIL Open Font License 1.1.
All third-party licenses are in `app/src/main/assets` and in the app under
**Open source licenses**.

Photo Bridge is not affiliated with, endorsed by or sponsored by Nikon. Nikon and SnapBridge are trademarks of their owner.
