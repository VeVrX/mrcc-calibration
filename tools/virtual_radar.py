"""A virtual Mazda 6 with a radar stuck on C1A67-78, behind OBDrift's virtual adapter.

    python tools/virtual_radar.py                            # reflector in place: the aiming passes
    python tools/virtual_radar.py --port 35001 --no-target   # nothing in front: code 7
    python tools/virtual_radar.py --healthy                  # no axis fault

A debug build in the Android emulator has a button for each of the first two on its first page. A calibrated car stays
calibrated until this script is started again.

Needs the OBDrift repository beside this one (or --obdrift PATH): its fake adapter and its virtual car answer
everything but the radar. Debug builds of the app only.

From the logs of the owner's car (2026-12-29 and 30): every answer's bytes and delay, the 16.5 s of a passed aiming and
the 4.4 s of a failed one, the part numbers, the codes kept afterwards. The rule is what those logs and the refusals
before them showed: with C1A67-78 active, a start is accepted 3.1 s after the clear and refused 33 s after it; the limit
used here, 5 s, lies between and was not measured. NOT from a log: the target's distance and angle, the refusals outside
the extended session, the session's end after 5 s of silence. So a pass here says that the app talks as the car
expects, not that a real radar will accept.
"""
import argparse
import sys
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent.parent
ap = argparse.ArgumentParser(description=__doc__.split("\n")[0])
ap.add_argument("--obdrift", type=Path, default=HERE.parent / "OBDrift")
ap.add_argument("--port", type=int, default=35000)
ap.add_argument("--no-target", action="store_true")
ap.add_argument("--healthy", action="store_true")
ap.add_argument("--volts", type=float, default=12.2)
ap.add_argument("--rpm", type=float, default=0)
a = ap.parse_args()
sys.path.insert(0, str(a.obdrift))
from obdrift import fakeadapter  # noqa: E402
from obdrift.fakecar import FakeCar, Scenario  # noqa: E402

RADAR, RX = "764", "76C"
WINDOW_S, SESSION_S = 5.0, 5.0
PASS_S, FAIL_S = 16.0, 4.35     # still busy at 12.4 s and done at 16.5; busy at 4.29 and done at 4.47
DELAY = {"14FFFFFF": 1.0, "1003": 0.7, "3101": 0.7, "3103": 0.1, "1001": 0.2}


class IgnitionOn(Scenario):
    def at(self, t):
        return {"rpm": a.rpm, "speed_kph": 0.0, "voltage": a.volts}


class Radar:
    def __init__(self):
        self.fault = not a.healthy
        self.kept = []              # codes only kept in memory
        self.cleared = self.session = self.started = None
        self.routine = b""

    def answer(self, req: bytes) -> list[bytes]:
        now, q = time.monotonic(), req.hex().upper()
        if self.session and now - self.session > SESSION_S:
            print("the extended session closed: nothing was heard for 5 s", flush=True)
            self.session = self.started = None
        if self.session:
            self.session = now
        if q == "3E80":
            return []
        time.sleep(next((s for k, s in DELAY.items() if q.startswith(k)), 0.03))
        now = time.monotonic()
        no = lambda nrc: [bytes([0x7F, req[0], nrc])]
        part = lambda t: [bytes([0x62]) + req[1:] + t.encode().ljust(24, b"\0")]
        if q == "22F113":
            return part("GHP9-67Y1X-G")
        if q == "22F188":
            return part("GHP9-67Y10---44")
        if q == "22D111":
            return [bytes([0x62, 0xD1, 0x11, round(a.volts * 10)])]
        if q == "22DC74":
            return [bytes.fromhex("62DC74" + ("0CCC" if a.no_target else "0032"))]
        if q in ("22DC76", "22DC77"):
            return [bytes.fromhex("62" + q[2:] + "02")]
        if q == "1902FF":
            return [bytes.fromhex("5902CA" + ("5A67788A" if self.fault else "") + "".join(self.kept))]
        if q == "14FFFFFF":
            self.cleared, self.kept = now, []
            return [bytes.fromhex("7F1478"), b"\x54"]
        if q in ("1003", "1001"):
            self.session = now if q == "1003" else None
            return [bytes([0x50, req[1]]) + bytes.fromhex("003201F4")]
        if q in ("3101202F", "31013021"):
            since = now - self.cleared if self.cleared else None
            print(f"start asked {f'{since:.1f} s after a clear' if since else 'without a clear'}", flush=True)
            if not self.session:
                return no(0x7F)
            if self.fault and (since is None or since > WINDOW_S):
                return no(0x22)
            self.started, self.routine = now, req[2:]
            return [bytes([0x71, 0x01]) + req[2:] + b"\x22"]
        if q in ("3103202F", "31033021"):
            if not self.session or not self.started or self.routine != req[2:]:
                return no(0x24)
            aiming = q == "3103202F"
            if now - self.started < (FAIL_S if a.no_target or not aiming else PASS_S):
                return no(0x21)
            if aiming and a.no_target:
                return [bytes.fromhex("7103202F2107")]
            if aiming:
                self.fault, self.kept = False, ["40635408", "5A675408"]
            return [bytes([0x71, 0x03]) + req[2:] + b"\x20\x00"]
        return no(0x31)


class Mazda(FakeCar):
    radar = Radar()

    def answer(self, hdr, req, sample, proto=None):
        if hdr.strip().upper() != RADAR:
            return super().answer(hdr, req, sample, proto)
        out = [(RX, p) for p in self.radar.answer(req)]
        print(f"radar < {req.hex(' ').upper()}  > {' | '.join(p.hex(' ').upper() for _, p in out) or '-'}", flush=True)
        return out


class Elm(fakeadapter.Elm):
    def obd(self, c):
        # "3E 80 0" asks for no answer: a real adapter gives its prompt at once, not NO DATA.
        lines = super().obd(c)
        return [] if c.endswith("0") and len(c) % 2 and lines == ["NO DATA"] else lines


fakeadapter.Elm = Elm
fakeadapter.STN_VERSION = "STN1151 v5.6.19"
bench = fakeadapter.Bench(Mazda("vehicle/mazda/6/gj-2013-2017", a.obdrift / "profiles"), IgnitionOn())
fakeadapter.serve(bench, "127.0.0.1", a.port, True, 15.0, False, interactive=False)
