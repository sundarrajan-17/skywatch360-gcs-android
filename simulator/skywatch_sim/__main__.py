"""Entry point: python -m skywatch_sim [--headless] [options]

Starts the flight-controller/target simulator (UDP), camera simulator (TCP) and optional
video server (HTTP). With --headless an optional --scenario runs a scripted timeline.
"""
from __future__ import annotations

import argparse
import sys
import threading
import time

from .camera_sim import CameraSim
from .events import EventLog
from .fc_sim import FlightControllerSim
from .video_sim import VideoSim

SCENARIOS = {
    # name: list of (seconds, action, value)
    "nominal": [],
    "stale-target": [(10, "target", "stale"), (20, "target", "moving")],
    "sentinel-target": [(10, "target", "sentinel"), (20, "target", "moving")],
    "target-jump": [(10, "target", "jump"), (15, "target", "moving")],
    "link-loss": [(10, "fc_disconnect", True), (20, "fc_disconnect", False)],
    "telemetry-stale": [(10, "fc_stale", True), (20, "fc_stale", False)],
    "camera-drop": [(10, "cam_drop", True)],
    "invalid-data": [(5, "fc_invalid", True), (15, "fc_invalid", False)],
    "video-loss": [(10, "video_fail", True), (20, "video_fail", False)],
}


class Simulator:
    def __init__(self, args, events: EventLog):
        self.args, self.events = args, events
        self.fc = self.cam = self.video = None

    def start_fc(self):
        if self.fc is None:
            gcs = None
            if self.args.gcs_addr:
                h, p = self.args.gcs_addr.rsplit(":", 1)
                gcs = (h, int(p))
            self.fc = FlightControllerSim(self.events, port=self.args.fc_port, bind=self.args.bind, sysid=self.args.sysid,
                                          gcs_addr=gcs, start_armed_guided=self.args.armed_guided,
                                          target_hz=self.args.target_hz)
            self.fc.faults.bridge_chunk = max(0, getattr(self.args, "bridge_chunk", 0))
            self.fc.start()

    def stop_fc(self):
        if self.fc:
            self.fc.stop()
            self.fc = None

    def start_cam(self):
        if self.cam is None:
            self.cam = CameraSim(self.events, port=self.args.cam_port, bind=self.args.bind, protocol=self.args.cam_protocol).start()

    def stop_cam(self):
        if self.cam:
            self.cam.stop()
            self.cam = None

    def start_video(self):
        if self.video is None:
            self.video = VideoSim(self.events, port=self.args.video_port, bind=self.args.bind, video_path=self.args.video_file).start()

    def stop_video(self):
        if self.video:
            self.video.stop()
            self.video = None

    def apply(self, action, value):
        self.events.add("SCENARIO", action, str(value))
        if action == "target" and self.fc:
            self.fc.target.mode = value
        elif action == "fc_disconnect" and self.fc:
            self.fc.faults.disconnect = value
        elif action == "fc_stale" and self.fc:
            self.fc.faults.stale = value
        elif action == "fc_invalid" and self.fc:
            self.fc.faults.invalid = value
        elif action == "cam_drop" and self.cam:
            self.cam.drop_clients()
        elif action == "video_fail" and self.video:
            self.video.set_failing(value)

    def stop_all(self):
        self.stop_fc()
        self.stop_cam()
        self.stop_video()


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(prog="skywatch_sim", description="XAG SKYWATCH GCS Windows simulator (SIMULATION ONLY)")
    ap.add_argument("--headless", action="store_true", help="no GUI")
    ap.add_argument("--bind", default="0.0.0.0", help="bind address (use 127.0.0.1 to keep it local)")
    ap.add_argument("--fc-port", type=int, default=14560, help="UDP port the simulated FC listens on")
    ap.add_argument("--gcs-addr", default="", help="host:port to stream to without waiting for the GCS (e.g. 127.0.0.1:14550)")
    ap.add_argument("--sysid", type=int, default=1)
    ap.add_argument("--cam-port", type=int, default=5760, help="TCP port of the simulated camera")
    ap.add_argument("--cam-protocol", choices=["skysim", "viewpro"], default="skysim",
                    help="skysim = SKYSIM-CAM/1 text protocol; viewpro = A10T EB90 command frames (no replies)")
    ap.add_argument("--video-port", type=int, default=8090)
    ap.add_argument("--video-file", default="", help="sample MP4 to serve at /video.mp4")
    ap.add_argument("--no-video", action="store_true")
    ap.add_argument("--target-hz", type=float, default=5.0)
    ap.add_argument("--armed-guided", action="store_true", help="start armed in GUIDED at 30 m (follow testing)")
    ap.add_argument("--scenario", choices=sorted(SCENARIOS), default="nominal")
    ap.add_argument("--duration", type=float, default=0, help="seconds to run headless (0 = until Ctrl+C)")
    ap.add_argument("--export", default="", help="export events at exit (.csv or .json)")
    ap.add_argument("--quiet", action="store_true")
    ap.add_argument("--bridge-chunk", type=int, default=0,
                    help="send telemetry like a serial-to-UDP bridge: fixed-size datagrams of N bytes (frames split across datagrams)")
    args = ap.parse_args(argv)

    echo = None if (args.quiet or not args.headless) else (lambda e: print(f"{e.iso} {e.source:8} {e.kind:14} {e.detail}", flush=True))
    events = EventLog(echo=echo)
    sim = Simulator(args, events)
    try:
        sim.start_fc()
        sim.start_cam()
        if not args.no_video:
            sim.start_video()
    except OSError as e:
        print(f"ERROR: cannot open simulator port: {e}", file=sys.stderr)
        sim.stop_all()
        return 2
    print(f"SKYWATCH SIM ready: FC udp/{sim.fc.port} CAM tcp/{sim.cam.port}" + (f" VIDEO http/{sim.video.port}" if sim.video else ""), flush=True)

    rc = 0
    try:
        if args.headless:
            t0 = time.time()
            pending = list(SCENARIOS[args.scenario])
            while args.duration <= 0 or time.time() - t0 < args.duration:
                el = time.time() - t0
                while pending and pending[0][0] <= el:
                    _, a, v = pending.pop(0)
                    sim.apply(a, v)
                time.sleep(0.1)
        else:
            from .gui import run_gui
            run_gui(sim, events, SCENARIOS)
    except KeyboardInterrupt:
        pass
    finally:
        if args.export:
            n = events.export_json(args.export) if args.export.endswith(".json") else events.export_csv(args.export)
            print(f"exported {n} events to {args.export}")
        sim.stop_all()
    return rc


if __name__ == "__main__":
    sys.exit(main())
