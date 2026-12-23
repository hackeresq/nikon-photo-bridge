# nikon-photo-bridge

A small Android app that receives photos from a Nikon Z5II as they are taken,
using the camera's built-in FTP upload. It replaces SnapBridge for photo transfer.

## How it works

- The camera hosts its own Wi-Fi network (access point mode) and uploads each new
  photo over FTP.
- The app joins the camera's network as a local-only link, so the phone keeps its
  normal internet connection, and rejoins when the camera wakes from sleep.
- A built-in FTP receiver accepts the files and saves them to `DCIM/Nikon`, where
  gallery apps pick them up immediately.

## Install

Every push to `main` builds an APK. Open the repository's **Releases** page on the
phone, download `photo-bridge.apk` from the latest release and install it. Builds are
signed with the same key, so each one installs over the last.

## Set up

In the app:

1. Tap **Choose from nearby networks** to pick the camera's Wi-Fi, or type its name,
   then enter its key (shown by the camera when creating the FTP profile in direct
   connection mode). Android does not let apps read saved networks or their keys, and
   listing nearby ones needs precise location access.
2. Enter an FTP username, password and port. Use the same values as in the camera's
   FTP profile.
3. Tap **Start bridge** and approve the camera's network when Android asks.

On the camera (**Network menu > Connect to FTP server**), the profile needs:

- Server type: FTP
- Server address: the address shown in the app once it has joined the camera's network
- Port, username and password: as entered in the app
- Options > Auto upload: ON
- Options > Upload RAW + JPEG as: JPEG only (recommended, keeps transfers fast)

If the camera and phone are both on another network, such as home Wi-Fi with the
camera in station mode, turn off **Join the camera's Wi-Fi automatically** and the app
only runs the receiver.

## Build

```
./gradlew assembleRelease testReleaseUnitTest
```

The signing key in `signing/` exists only so that builds install over each other.
It is not a secret worth protecting, but do not reuse it for anything else.
