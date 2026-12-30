# OBDrift Garage: MRCC Calibration

A free Android app that starts the front radar's own initialisation and
calibration (aiming) on Mazdas with a first-generation cruise control radar, including
when the radar reports a deviated axis (`C1A67-78`) and the usual tools are refused.

**[Get it on Google Play](https://play.google.com/store/apps/details?id=org.obdrift.garage.radar)** (the page opens
once Google has approved the app).

Independent tool, not affiliated with Mazda. No warranty.

## Safety

This radar also serves the emergency braking. Aimed at the wrong spot, it may brake
late, or for nothing. Calibrate only with a radar reflector placed as your car's
workshop manual says.

## Why the usual tools are refused

With a deviated axis, the radar logs `C1A67-78` again within 1.5 s of clearing it, and
then answers `7F 31 22` (conditions not correct) when a tool asks to start the
calibration. It does accept the start shortly after a clear. Tools that wait 15 s first
come too late.

| Mode | What is sent to the radar (764, answers on 76C) |
|---|---|
| Standard | 15 s of rest, `10 03`, `31 01 <routine>` |
| Direct | `14 FF FF FF`, `10 03`, `31 01 <routine>`, with nothing in between |

Routines: `30 21` initialisation, `20 2F` aiming. The result is read with `31 03`:
`20 00` is a pass, `21 xx` a failure with the radar's code.

## What it was proven on

One car: a 2014 Mazda 6 2.2D with vehicle control module `GHP9-67Y1X-G`, through an OBDLink MX. Aiming passed on
2026-12-29 in direct mode, at 12.2 V. The same radar refused every start made without a
recent clear, and accepted one 3.1 s after it. Code 7 came back when no target was in
front of the car, though the manual gives it another meaning.

The reflector's place (5 m ahead, 710 mm high, 8 x 4 m clear) and the failure codes come from
a Mazda 3 workshop manual. The 2014 Mazda 6 above was calibrated with them;
they were not checked for other models.

That run was made with the prototype this app was rebuilt from. Tell us how other radars answer: the
app can share its log, which holds no VIN.

## The software update from Mazda

On some 2014 Mazda 6 sold in the USA, the vehicle control module's software could set C1A67-78 on long
drives: bulletin [01-016/14](https://static.nhtsa.gov/odi/tsbs/2014/SB-10059443-0335.pdf) and service program
[SSPA1](https://static.nhtsa.gov/odi/tsbs/2016/MC-10117762-9999.pdf). The update stops the fault coming back;
it does not realign the radar, and Mazda asks for the aiming after it when C1A67-78 was stored. Its software
number then ends in 44 (`GHP9-67Y10---44`). The app reads it, and mentions the update unless it finds 44 or higher.
The car above had it, installed by its owner with FORScan, and its aiming was still refused: that refusal is what this app gets past.

## What the app will not do

- Write anything unless the part number is one of Mazda's for this system (`xxxx-67Yxx`).
- Start while the car moves, the engine runs, or either is unknown.
- Send a free command: `RadarCar.ALLOWED` lists every request to the car.

## Adapters

Bluetooth Classic (OBDLink MX, MX+, LX), Bluetooth LE (OBDLink CX, vLinker) and
USB cables with an ELM327 or STN chip (OBDLink EX, ELS27). The MX, CX and EX were tried on a car.
Close other OBD apps first: two apps on one adapter get each other's answers.

## Build

```
cd android
./gradlew assembleDebug testDebugUnitTest
```

"Look around without a car" in the app runs on a simulated radar.

## Privacy

No Internet permission, nothing collected: see [PRIVACY.md](PRIVACY.md).

## Licence

GNU AGPL v3 only, see [LICENSE](LICENSE) and [NOTICE](NOTICE). The OBDrift name and logo are not
licensed with the code.
