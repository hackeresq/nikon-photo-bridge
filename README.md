# Nikon Photo Bridge

A small Android app that receives photos from a Nikon Z5II as they are taken,
using the camera's built-in FTP upload. It replaces SnapBridge for photo transfer.

Photo Bridge is an independent project. It is not affiliated with, endorsed by or
sponsored by Nikon. Nikon and SnapBridge are trademarks of their owner.

## How it works

- The camera hosts its own Wi-Fi network (access point mode) and uploads each new
  photo over FTP.
- The app joins the camera's network as a local-only link, so the phone keeps its
  normal internet connection, and rejoins when the camera wakes from sleep. After 15
  minutes without the camera it only checks when the screen turns on and about every ten
  minutes, to save battery.
- A built-in FTP receiver writes the files straight to `DCIM/Nikon` (changeable in settings) as they arrive. An
  interrupted upload can leave an incomplete photo there. If the camera sends it again
  while the bridge is still on, the incomplete one is replaced.

## Install

Open the repository's **Releases** page on the phone, download `photo-bridge.apk` from
the latest release and install it. It needs Android 12 or newer on a 64-bit ARM phone.

## Set up

The app walks you through this the first time it opens. To do it by hand, open settings
with the gear icon:

1. Tap **Choose from nearby networks** to pick the camera's Wi-Fi, or type its name,
   then enter its key (shown by the camera when creating the FTP profile in direct
   connection mode). Android does not let apps read saved networks or their keys, and
   listing nearby ones needs precise location access.
2. Enter an FTP username, password and port. Use the same values as in the camera's
   FTP profile.
3. Go back, tap **Start bridge** and approve the camera's network when Android asks.

On the camera (**Network menu > Connect to FTP server**), the profile needs:

- Server type: FTP
- Server address: the address shown in the app once it has joined the camera's network
- Port, username and password: as entered in the app
- Options > Auto upload: ON
- Options > Upload RAW + JPEG as: JPEG only (recommended, keeps transfers fast)

If the camera and phone are both on another network, such as home Wi-Fi with the
camera in station mode, turn off **Join the camera's Wi-Fi automatically** and the app
only runs the receiver.

## Remote control

**Remote control**, on the switch at the top of the app, is a separate mode built on
[libgphoto2](https://github.com/gphoto/libgphoto2). The camera only does one kind of
connection at a time, so FTP transfer is off while it runs. Photos are saved to the
camera's card and copied to the same folder on the phone; for RAW + JPEG only the JPEG is copied.

Both modes share the same Wi-Fi settings. Tap the live view picture to focus on that spot.

Live view, tap to focus and the shutter work on a Z5II. On the camera, end any FTP
connection, then turn on **Network menu > Connect to smart device > Wi-Fi connection**. If connecting fails, **Copy connection log** shows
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

libgphoto2 is LGPL 2.1 and is built from unmodified source as separate shared libraries.
All third-party licenses are in `app/src/main/assets/licenses.txt` and in the app under
**Open source licenses**.
