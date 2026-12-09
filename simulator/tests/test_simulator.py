"""Simulator tests over real loopback sockets (python -m unittest discover -s tests)."""
import json
import os
import socket
import sys
import tempfile
import time
import unittest
import urllib.error
import urllib.request

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

from skywatch_sim import mavlink2 as mav  # noqa: E402
from skywatch_sim.camera_sim import CameraSim  # noqa: E402
from skywatch_sim.events import EventLog  # noqa: E402
from skywatch_sim.fc_sim import FlightControllerSim, MODES  # noqa: E402
from skywatch_sim.video_sim import VideoSim  # noqa: E402


class MiniGcs:
    """Tiny MAVLink GCS used to drive the simulator in tests."""

    def __init__(self, fc_port):
        self.sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        self.sock.bind(("127.0.0.1", 0))
        self.sock.settimeout(0.2)
        self.dst = ("127.0.0.1", fc_port)
        self.enc = mav.Encoder(255, 190)
        self.parser = mav.Parser()

    def send(self, name, **v):
        self.sock.sendto(self.enc.encode(name, **v), self.dst)

    def drain(self, duration_s=0.4):
        """Discard datagrams queued in the OS buffer (and anything arriving) for duration_s."""
        end = time.time() + duration_s
        while time.time() < end:
            try:
                self.sock.recvfrom(4096)
            except socket.timeout:
                pass
        self.parser = mav.Parser()

    def heartbeat(self):
        self.send("HEARTBEAT", type=6, autopilot=8, base_mode=0, custom_mode=0, system_status=4, mavlink_version=3)

    def recv_until(self, pred, timeout=3.0):
        end = time.time() + timeout
        while time.time() < end:
            try:
                data, _ = self.sock.recvfrom(4096)
            except socket.timeout:
                continue
            for m in self.parser.feed(data):
                if pred(m):
                    return m
        return None

    def close(self):
        self.sock.close()


class MavlinkCodecTests(unittest.TestCase):
    def test_crc_extra_recomputed_matches_published(self):
        for m in mav.MESSAGES.values():
            self.assertEqual(m.crc_extra, m.published_crc_extra, m.name)

    def test_x25_check_value(self):
        self.assertEqual(0x6F91, mav.x25_accumulate(b"123456789"))

    def test_roundtrip_and_truncation(self):
        e = mav.Encoder(1, 1)
        f = e.encode("COMMAND_LONG", param1=1, param2=4, command=176, target_system=1, target_component=1)
        self.assertEqual(32, f[1])  # trailing zero byte truncated
        m = mav.Parser().feed(f)[0]
        self.assertEqual(176, m.command)
        self.assertEqual(4.0, m.param2)
        self.assertEqual(0, m.confirmation)

    def test_parser_rejects_bad_crc_and_resyncs(self):
        e = mav.Encoder(1, 1)
        good = e.encode("HEARTBEAT", custom_mode=4, type=2, autopilot=3, base_mode=1, system_status=4, mavlink_version=3)
        bad = bytearray(good)
        bad[-1] ^= 0xFF
        p = mav.Parser()
        msgs = p.feed(b"\x00\x11" + bytes(bad) + good)
        self.assertEqual(1, len(msgs))
        self.assertEqual(1, p.stats.crc_errors)

    def test_camera_fov_sentinel_roundtrip(self):
        e = mav.Encoder(1, 100)
        f = e.encode("CAMERA_FOV_STATUS", lat_image=2**31 - 1, lon_image=2**31 - 1, q=[1, 0, 0, 0])
        m = mav.Parser().feed(f)[0]
        self.assertEqual(2**31 - 1, m.lat_image)


class FlightControllerSimTests(unittest.TestCase):
    def setUp(self):
        self.ev = EventLog()
        self.fc = FlightControllerSim(self.ev, port=0, bind="127.0.0.1").start()
        self.gcs = MiniGcs(self.fc.port)
        self.gcs.heartbeat()

    def tearDown(self):
        self.gcs.close()
        self.fc.stop()

    def test_learns_gcs_and_streams_heartbeat_and_telemetry(self):
        hb = self.gcs.recv_until(lambda m: m.name == "HEARTBEAT" and m.compid == 1)
        self.assertIsNotNone(hb)
        self.assertEqual(3, hb.autopilot)
        gpi = self.gcs.recv_until(lambda m: m.name == "GLOBAL_POSITION_INT")
        self.assertAlmostEqual(47.397742, gpi.lat / 1e7, places=5)
        self.assertIsNotNone(self.gcs.recv_until(lambda m: m.name == "SYS_STATUS"))
        cam_hb = self.gcs.recv_until(lambda m: m.name == "HEARTBEAT" and m.compid == 100)
        self.assertEqual(30, cam_hb.type)

    def test_camera_fov_status_valid_then_sentinel(self):
        m = self.gcs.recv_until(lambda m: m.name == "CAMERA_FOV_STATUS")
        self.assertNotEqual(2**31 - 1, m.lat_image)
        self.assertTrue(47.0 < m.lat_image / 1e7 < 48.0)
        self.fc.target.mode = "sentinel"
        m = self.gcs.recv_until(lambda m: m.name == "CAMERA_FOV_STATUS" and m.lat_image == 2**31 - 1)
        self.assertIsNotNone(m)

    def test_stale_target_stops_fov_but_keeps_camera_heartbeat(self):
        self.fc.target.mode = "stale"
        self.gcs.drain()
        got_fov = self.gcs.recv_until(lambda m: m.name == "CAMERA_FOV_STATUS", timeout=1.0)
        self.assertIsNone(got_fov)
        self.assertIsNotNone(self.gcs.recv_until(lambda m: m.name == "HEARTBEAT" and m.compid == 100))

    def test_set_mode_ack_and_heartbeat_reflects_mode(self):
        self.gcs.recv_until(lambda m: m.name == "HEARTBEAT")
        self.gcs.send("COMMAND_LONG", target_system=1, target_component=1, command=176, param1=1, param2=MODES["RTL"])
        ack = self.gcs.recv_until(lambda m: m.name == "COMMAND_ACK" and m.command == 176)
        self.assertEqual(0, ack.result)
        hb = self.gcs.recv_until(lambda m: m.name == "HEARTBEAT" and m.compid == 1 and m.custom_mode == MODES["RTL"])
        self.assertIsNotNone(hb)

    def test_unknown_mode_denied_and_unknown_command_unsupported(self):
        self.gcs.send("COMMAND_LONG", target_system=1, target_component=1, command=176, param1=1, param2=99)
        self.assertEqual(2, self.gcs.recv_until(lambda m: m.name == "COMMAND_ACK").result)
        self.gcs.send("COMMAND_LONG", target_system=1, target_component=1, command=31000)
        self.assertEqual(3, self.gcs.recv_until(lambda m: m.name == "COMMAND_ACK" and m.command == 31000).result)

    def test_motor_test_only_when_disarmed(self):
        self.fc.v.armed = False
        self.gcs.send("COMMAND_LONG", target_system=1, target_component=1, command=209, param1=1, param3=5, param4=2, param5=4)
        self.assertEqual(0, self.gcs.recv_until(lambda m: m.name == "COMMAND_ACK" and m.command == 209).result)
        self.fc.v.armed = True
        self.gcs.send("COMMAND_LONG", target_system=1, target_component=1, command=209, param1=1, param3=5, param4=2, param5=1)
        self.assertEqual(4, self.gcs.recv_until(lambda m: m.name == "COMMAND_ACK" and m.command == 209).result)

    def test_no_ack_fault(self):
        self.fc.faults.no_ack = True
        self.gcs.send("COMMAND_LONG", target_system=1, target_component=1, command=176, param1=1, param2=5)
        self.assertIsNone(self.gcs.recv_until(lambda m: m.name == "COMMAND_ACK", timeout=1.0))

    def test_command_for_other_system_ignored(self):
        self.gcs.send("COMMAND_LONG", target_system=7, target_component=1, command=176, param1=1, param2=6)
        self.assertIsNone(self.gcs.recv_until(lambda m: m.name == "COMMAND_ACK", timeout=1.0))

    def test_guided_setpoint_moves_vehicle(self):
        self.fc.v.armed, self.fc.v.mode, self.fc.v.alt_rel = True, MODES["GUIDED"], 30.0
        lat0, lon0 = self.fc.v.lat, self.fc.v.lon
        self.gcs.send("SET_POSITION_TARGET_GLOBAL_INT", target_system=1, target_component=1, coordinate_frame=6,
                      type_mask=0x0DF8, lat_int=int((lat0 + 0.0005) * 1e7), lon_int=int(lon0 * 1e7), alt=30.0)
        time.sleep(1.0)
        self.assertGreater(self.fc.v.lat, lat0)

    def test_setpoint_ignored_when_not_guided(self):
        lat0 = self.fc.v.lat
        self.gcs.send("SET_POSITION_TARGET_GLOBAL_INT", target_system=1, target_component=1, coordinate_frame=6,
                      type_mask=0x0DF8, lat_int=int((lat0 + 0.001) * 1e7), lon_int=int(self.fc.v.lon * 1e7), alt=30.0)
        time.sleep(0.6)
        self.assertEqual(lat0, self.fc.v.lat)
        self.assertTrue(self.ev.snapshot(kind="setpoint_ignored"))

    def test_mission_download_and_upload(self):
        self.gcs.send("MISSION_REQUEST_LIST", target_system=1, target_component=1)
        count = self.gcs.recv_until(lambda m: m.name == "MISSION_COUNT").count
        self.assertEqual(4, count)
        items = []
        for s in range(count):
            self.gcs.send("MISSION_REQUEST_INT", seq=s, target_system=1, target_component=1)
            items.append(self.gcs.recv_until(lambda m, s=s: m.name == "MISSION_ITEM_INT" and m.seq == s))
        self.assertTrue(all(items))
        # upload 2 items
        self.gcs.send("MISSION_COUNT", count=2, target_system=1, target_component=1)
        for s in range(2):
            req = self.gcs.recv_until(lambda m: m.name == "MISSION_REQUEST_INT")
            self.assertEqual(s, req.seq)
            it = items[s].values
            self.gcs.send("MISSION_ITEM_INT", **dict(it, seq=s, target_system=1, target_component=1))
        ack = self.gcs.recv_until(lambda m: m.name == "MISSION_ACK")
        self.assertEqual(0, ack.type)
        self.assertEqual(2, len(self.fc.v.mission))

    def test_stale_and_disconnect_faults_stop_traffic(self):
        self.assertIsNotNone(self.gcs.recv_until(lambda m: m.name == "HEARTBEAT"))
        self.fc.faults.stale = True
        self.gcs.drain()
        self.assertIsNone(self.gcs.recv_until(lambda m: True, timeout=1.2))
        self.fc.faults.stale = False
        self.assertIsNotNone(self.gcs.recv_until(lambda m: m.name == "HEARTBEAT"))
        self.fc.faults.disconnect = True
        self.gcs.drain()
        self.assertIsNone(self.gcs.recv_until(lambda m: True, timeout=1.2))

    def test_invalid_fault_produces_crc_errors(self):
        self.fc.faults.invalid = True
        end = time.time() + 3
        while time.time() < end and self.gcs.parser.stats.crc_errors == 0:
            self.gcs.recv_until(lambda m: False, timeout=0.3)
        self.assertGreater(self.gcs.parser.stats.crc_errors, 0)

    def test_commands_are_logged(self):
        self.gcs.send("COMMAND_LONG", target_system=1, target_component=1, command=178, param1=1, param2=4)
        self.gcs.recv_until(lambda m: m.name == "COMMAND_ACK")
        self.assertTrue(any("COMMAND_LONG" in e.detail for e in self.ev.snapshot(source="FC", kind="rx")))
        self.assertEqual(4.0, self.fc.v.speed_limit)

    def test_extended_sys_state_reports_on_ground(self):
        m = self.gcs.recv_until(lambda m: m.name == "EXTENDED_SYS_STATE", timeout=3.0)
        self.assertIsNotNone(m)
        self.assertEqual(1, m.landed_state)  # MAV_LANDED_STATE_ON_GROUND

    def test_bridge_chunking_splits_frames_and_persistent_parser_recovers_all(self):
        """Reproduces the periodic STALE: a parser reset per datagram loses heartbeats that a
        serial-to-UDP bridge split across datagrams; a persistent parser loses none."""
        self.fc.faults.bridge_chunk = 64
        self.gcs.drain(0.3)
        persistent, per_datagram = mav.Parser(), mav.Parser()
        hb_ok = hb_reset = frames_ok = frames_reset = datagrams = 0
        end = time.time() + 6.0
        while time.time() < end:
            try:
                data, _ = self.gcs.sock.recvfrom(4096)
            except socket.timeout:
                continue
            datagrams += 1
            for m in persistent.feed(data):
                frames_ok += 1
                hb_ok += m.name == "HEARTBEAT" and m.compid == 1
            got = per_datagram.feed(data)
            frames_reset += len(got)
            hb_reset += sum(1 for m in got if m.name == "HEARTBEAT" and m.compid == 1)
            per_datagram.buf.clear()  # the old GCS behaviour
        self.assertGreater(datagrams, 20)
        self.assertGreaterEqual(hb_ok, 5)                # ~1 Hz for 6 s
        self.assertEqual(0, persistent.stats.crc_errors)
        self.assertLess(frames_reset, frames_ok * 0.9)   # old behaviour loses split frames
        self.assertLessEqual(hb_reset, hb_ok)
        print(f"  bridge 64 B: {datagrams} datagrams; frames persistent={frames_ok} reset-per-datagram={frames_reset}; "
              f"heartbeats persistent={hb_ok} reset-per-datagram={hb_reset}")


class CameraSimTests(unittest.TestCase):
    def setUp(self):
        self.ev = EventLog()
        self.cam = CameraSim(self.ev, port=0, bind="127.0.0.1", status_hz=10).start()
        self.c = socket.create_connection(("127.0.0.1", self.cam.port), timeout=2)
        self.c.settimeout(0.3)
        self.buf = b""

    def tearDown(self):
        self.c.close()
        self.cam.stop()

    def send(self, line):
        self.c.sendall((line + "\n").encode())

    def lines_until(self, pred, timeout=2.0):
        end = time.time() + timeout
        while time.time() < end:
            try:
                d = self.c.recv(4096)
                if not d:
                    return None
                self.buf += d
            except socket.timeout:
                pass
            while b"\n" in self.buf:
                line, self.buf = self.buf.split(b"\n", 1)
                s = line.decode(errors="replace")
                if pred(s):
                    return s
        return None

    def test_tracking_start_point_status_and_stop(self):
        self.send("TRACK START IR")
        self.assertIsNotNone(self.lines_until(lambda s: s.startswith("ACK TRACK START")))
        self.send("TRACK POINT -480 270")
        self.assertIsNotNone(self.lines_until(lambda s: "track=TRACKING" in s))
        self.assertEqual((-480, 270), self.cam.state.track_point)
        self.send("TRACK POINT 2000 0")
        self.assertIsNotNone(self.lines_until(lambda s: s.startswith("NAK TRACK")))
        self.send("TRACK STOP IR")
        self.assertIsNotNone(self.lines_until(lambda s: "track=STOPPED" in s))

    def test_rate_moves_and_stop_halts(self):
        self.send("RATE 20 -10")
        self.assertIsNotNone(self.lines_until(lambda s: s.startswith("ACK RATE")))
        time.sleep(0.5)
        self.send("STOP")
        self.lines_until(lambda s: s == "ACK STOP")
        p1 = self.cam.state.pan
        self.assertGreater(p1, 5.0)
        self.assertLess(self.cam.state.tilt, -45.0)
        time.sleep(0.4)
        self.assertAlmostEqual(p1, self.cam.state.pan, places=3)

    def test_zoom_in_and_limits(self):
        self.send("ZOOM IN")
        time.sleep(0.6)
        self.send("ZOOM STOP")
        self.lines_until(lambda s: s == "ACK ZOOM STOP")
        self.assertGreater(self.cam.state.zoom, 1.5)
        self.send("RATE 1000 0")
        time.sleep(0.5)
        self.assertLessEqual(self.cam.state.pan, CameraSim.PAN_LIMIT[1])

    def test_status_and_nak(self):
        self.send("STATUS?")
        self.assertIsNotNone(self.lines_until(lambda s: s.startswith("STATUS pan=")))
        self.send("FLY")
        self.assertIsNotNone(self.lines_until(lambda s: s.startswith("NAK FLY")))

    def test_disconnect_stops_motion(self):
        self.send("RATE 10 0")
        self.lines_until(lambda s: s.startswith("ACK"))
        self.c.close()
        time.sleep(0.6)
        self.assertEqual(0.0, self.cam.state.pan_rate)

    def test_malformed_fault_and_drop(self):
        self.cam.faults.malformed = True
        self.assertIsNotNone(self.lines_until(lambda s: "garbage" in s))
        self.cam.drop_clients()
        self.assertIsNone(self.lines_until(lambda s: False, timeout=0.8))
        self.assertTrue(self.ev.snapshot(kind="disconnect"))

    def test_commands_recorded(self):
        self.send("MODE IR_WHITE")
        self.lines_until(lambda s: s == "ACK MODE IR_WHITE")
        self.assertIn("MODE IR_WHITE", self.cam.commands)
        self.assertEqual("IR_WHITE", self.cam.state.mode)


class ViewproCameraSimTests(unittest.TestCase):
    """Feeds the operator-supplied A10T sample frames to the simulator in viewpro mode."""
    UP = "EB 90 14 55 AA DC 11 30 01 00 00 07 D0 00 00 00 00 00 00 00 00 00 F7 EB"
    RIGHT = "EB 90 14 55 AA DC 11 30 01 07 D0 00 00 00 00 00 00 00 00 00 00 00 F7 EB"
    STOP = "EB 90 14 55 AA DC 11 30 01 00 00 00 00 00 00 00 00 00 00 00 00 00 20 3D"
    ZOOM_IN = "EB 90 14 55 AA DC 11 30 0F 00 00 00 00 00 00 00 00 02 78 00 00 00 54 F9"
    ZOOM_STOP = "EB 90 14 55 AA DC 11 30 0F 00 00 00 00 00 00 00 00 00 40 00 00 00 6E D9"
    IR_BLACK = "EB 90 14 55 AA DC 11 30 0F 00 00 00 00 00 00 00 00 03 C2 00 00 00 EF DF"
    REC = "EB 90 14 55 AA DC 11 30 0F 00 00 00 00 00 00 00 00 05 10 00 00 00 3B 7B"
    OSD_OFF = "EB 90 08 55 AA DC 05 01 05 01 00 E7"

    def setUp(self):
        self.ev = EventLog()
        self.cam = CameraSim(self.ev, port=0, bind="127.0.0.1", protocol="viewpro").start()
        self.c = socket.create_connection(("127.0.0.1", self.cam.port), timeout=2)

    def tearDown(self):
        self.c.close()
        self.cam.stop()

    def send(self, *frames):
        self.c.sendall(b"".join(bytes.fromhex(f) for f in frames))

    def wait(self, pred, timeout=2.0):
        end = time.time() + timeout
        while time.time() < end:
            if pred():
                return True
            time.sleep(0.02)
        return False

    # Operator C# BuildTrackingCommand reference, centre of the image (x=0, y=0).
    TRACK_POINT_CENTRE = "EB 90 10 55 AA DC 0D 31 00 00 00 00 00 0A 00 00 00 00 36 59"
    TRACK_POINT = "EB 90 10 55 AA DC 0D 31 00 00 00 00 00 0A FE 20 01 0E E7 37"   # x=-480, y=270
    STOP_TRACK = "EB 90 14 55 AA DC 11 30 01 00 00 00 00 00 00 00 00 00 00 01 01 00 20 3F"
    HANDSHAKE = "EB 90 07 55 AA DC 04 00 00 04 E3"

    def status(self):
        """Sends a handshake and returns the decoded 0x40 status reply (data bytes)."""
        self.c.settimeout(2)
        self.send(self.HANDSHAKE)
        buf = b""
        end = time.time() + 2
        while time.time() < end:
            buf += self.c.recv(4096)
            i = buf.find(bytes([0xEB, 0x90]))
            if i >= 0 and len(buf) >= i + 4 and len(buf) >= i + 4 + buf[i + 2]:
                n = buf[i + 2]
                inner = buf[i + 3:i + 3 + n]
                self.assertEqual(sum(inner) & 0xFF, buf[i + 3 + n])
                self.assertEqual(0x40, inner[4])
                x = 0
                for b in inner[3:-1]:
                    x ^= b
                self.assertEqual(x, inner[-1])
                return inner[5:-1]
        self.fail("no status reply")

    def test_tracking_point_status_and_stop(self):
        self.assertEqual(0, (self.status()[22] >> 3) & 3)
        self.send(self.TRACK_POINT)
        self.assertTrue(self.wait(lambda: self.cam.state.track == 2))
        self.assertEqual((-480, 270), self.cam.state.track_point)
        self.assertEqual(2, (self.status()[22] >> 3) & 3)   # TRACKING
        self.send(self.STOP_TRACK)
        self.assertTrue(self.wait(lambda: self.cam.state.track == 0))
        self.assertEqual(0, (self.status()[22] >> 3) & 3)

    def test_manual_rate_cancels_tracking_and_lost_fault(self):
        self.send(self.TRACK_POINT_CENTRE)
        self.assertTrue(self.wait(lambda: self.cam.state.track == 2))
        self.send(self.RIGHT)
        self.assertTrue(self.wait(lambda: self.cam.state.track == 0))
        self.cam.faults.track_lost = True
        self.send(self.STOP, self.TRACK_POINT_CENTRE)
        self.assertTrue(self.wait(lambda: self.cam.state.track == 3))
        self.assertEqual(3, (self.status()[22] >> 3) & 3)    # LOST

    def test_rate_frames_move_and_stop(self):
        self.send(self.RIGHT)
        self.assertTrue(self.wait(lambda: self.cam.state.pan_rate > 0))
        self.send(self.UP)  # mode 01 frames replace the previous rate: pan 0, tilt up
        self.assertTrue(self.wait(lambda: self.cam.state.tilt_rate > 0 and self.cam.state.pan_rate == 0))
        self.send(self.STOP)
        self.assertTrue(self.wait(lambda: self.cam.state.tilt_rate == 0))

    def test_zoom_palette_record_osd_split_across_writes(self):
        data = b"".join(bytes.fromhex(f) for f in (self.ZOOM_IN, self.IR_BLACK, self.REC, self.OSD_OFF, self.ZOOM_STOP))
        for i in range(0, len(data), 7):
            self.c.sendall(data[i:i + 7])
            time.sleep(0.01)
        self.assertTrue(self.wait(lambda: self.cam.state.mode == "IR_BLACK" and self.cam.recording and not self.cam.osd))
        self.assertTrue(self.wait(lambda: self.cam.state.zoom_dir == 0))

    def test_corrupt_frame_rejected(self):
        bad = bytearray(bytes.fromhex(self.RIGHT))
        bad[-1] ^= 0xFF
        self.c.sendall(bytes(bad))
        self.assertTrue(self.wait(lambda: bool(self.ev.snapshot(kind="bad_frame"))))
        self.assertEqual(0.0, self.cam.state.pan_rate)


class VideoSimTests(unittest.TestCase):
    def test_serves_file_with_range_and_simulates_failure(self):
        ev = EventLog()
        with tempfile.NamedTemporaryFile(suffix=".mp4", delete=False) as f:
            f.write(b"\x00" * 1000)
            path = f.name
        v = VideoSim(ev, port=0, bind="127.0.0.1", video_path=path).start()
        try:
            url = f"http://127.0.0.1:{v.port}/video.mp4"
            self.assertEqual(1000, len(urllib.request.urlopen(url, timeout=3).read()))
            req = urllib.request.Request(url, headers={"Range": "bytes=100-199"})
            r = urllib.request.urlopen(req, timeout=3)
            self.assertEqual(206, r.status)
            self.assertEqual(100, len(r.read()))
            v.set_failing(True)
            with self.assertRaises(urllib.error.HTTPError) as cm:
                urllib.request.urlopen(url, timeout=3)
            self.assertEqual(503, cm.exception.code)
            v.set_failing(False)
            self.assertEqual(200, urllib.request.urlopen(url, timeout=3).status)
        finally:
            v.stop()
            os.unlink(path)


class EventLogTests(unittest.TestCase):
    def test_export(self):
        ev = EventLog(capacity=3)
        for i in range(5):
            ev.add("FC", "rx", str(i))
        self.assertEqual(3, len(ev.snapshot()))
        d = tempfile.mkdtemp()
        self.assertEqual(3, ev.export_csv(os.path.join(d, "e.csv")))
        self.assertEqual(3, ev.export_json(os.path.join(d, "e.json")))
        with open(os.path.join(d, "e.json")) as f:
            self.assertEqual("4", json.load(f)[-1]["detail"])


if __name__ == "__main__":
    unittest.main()
