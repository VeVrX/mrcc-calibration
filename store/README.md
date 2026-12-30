# Google Play: what to enter

Texts: `en-US/listing.txt`, `fr-FR/listing.txt`. Pictures: `icon-512.png`, and in each language folder
the banner (`feature-1024x500.png`) and four phone screenshots, taken in the demo.

| Play Console | Answer |
|---|---|
| App name, default language | MRCC Calibration, English (United States) |
| Type, price | App, free |
| Category | Auto & Vehicles |
| Contact | support@hdt-software.com |
| Privacy policy | https://github.com/VeVrX/mrcc-calibration/blob/main/PRIVACY.md |
| Ads | Yes: the OBDrift card on the first page is a house ad (Google counts it) |
| App access | No login. Without a car: "Look around without a car" on the first page |
| Data safety | Collects no data, shares no data (the app has no Internet permission) |
| Target audience | 18 and over |
| Government, financial, health, news app | No |

Package: `org.obdrift.garage.radar`, permanent after the first upload.

Build: `cd android && ./gradlew bundleRelease`, signed only when `android/keystore.properties` exists
(never committed). Raise `versionCode` before each upload.

Send to Play: `python tools/play_files.py`, then `./gradlew publishReleaseBundle` (internal test) or
`./gradlew publishReleaseListing --rerun` (texts and pictures in every language; without `--rerun` it skips what an
earlier refused attempt had sent). A new language: once with `play_files.py --texts`, then again with the pictures.

Start with the internal test: the USB cable, then a calibration, on the version installed from Play.
