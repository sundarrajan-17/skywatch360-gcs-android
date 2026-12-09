"""Tkinter control panel for the simulator (stdlib only)."""
from __future__ import annotations

import tkinter as tk
from tkinter import filedialog, ttk

from .fc_sim import MODE_NAMES

TARGET_MODES = ["moving", "static", "sentinel", "stale", "jump", "invalid"]


def run_gui(sim, events, scenarios):
    root = tk.Tk()
    root.title("XAG SKYWATCH GCS SIMULATOR — SIMULATION ONLY")
    root.geometry("1100x700")
    root.configure(bg="#0d1422")
    style = ttk.Style(root)
    style.theme_use("clam")

    tk.Label(root, text="SIMULATION ONLY — not connected to any real aircraft or camera", bg="#7b3fe4", fg="white",
             font=("Segoe UI", 10, "bold")).pack(fill="x")

    top = ttk.Frame(root, padding=6)
    top.pack(fill="x")

    def svc(label, start, stop, col):
        f = ttk.LabelFrame(top, text=label, padding=4)
        f.grid(row=0, column=col, padx=4, sticky="n")
        ttk.Button(f, text="Start", command=start).pack(side="left")
        ttk.Button(f, text="Stop", command=stop).pack(side="left")
        return f

    svc("Flight controller (UDP)", sim.start_fc, sim.stop_fc, 0)
    svc("Camera SKYSIM-CAM/1 (TCP)", sim.start_cam, sim.stop_cam, 1)
    svc("Video (HTTP)", sim.start_video, sim.stop_video, 2)

    faults = ttk.LabelFrame(top, text="FC faults", padding=4)
    faults.grid(row=0, column=3, padx=4, sticky="n")
    fvars = {}
    for name in ("stale", "disconnect", "invalid", "no_ack", "heartbeat_only_stop"):
        v = tk.BooleanVar()
        fvars[name] = v
        ttk.Checkbutton(faults, text=name, variable=v,
                        command=lambda n=name, var=v: sim.fc and setattr(sim.fc.faults, n, var.get())).pack(anchor="w")
    loss = tk.DoubleVar(value=0.0)
    ttk.Label(faults, text="packet loss").pack(anchor="w")
    ttk.Scale(faults, from_=0, to=0.9, variable=loss, command=lambda _=None: sim.fc and setattr(sim.fc.faults, "packet_loss", loss.get())).pack(fill="x")

    tgt = ttk.LabelFrame(top, text="Target (CAMERA_FOV_STATUS)", padding=4)
    tgt.grid(row=0, column=4, padx=4, sticky="n")
    tmode = tk.StringVar(value="moving")
    for m in TARGET_MODES:
        ttk.Radiobutton(tgt, text=m, value=m, variable=tmode, command=lambda: sim.fc and setattr(sim.fc.target, "mode", tmode.get())).pack(anchor="w")

    cam = ttk.LabelFrame(top, text="Camera faults", padding=4)
    cam.grid(row=0, column=5, padx=4, sticky="n")
    cvars = {}
    for name in ("malformed", "no_ack", "refuse"):
        v = tk.BooleanVar()
        cvars[name] = v
        ttk.Checkbutton(cam, text=name, variable=v, command=lambda n=name, var=v: sim.cam and setattr(sim.cam.faults, n, var.get())).pack(anchor="w")
    ttk.Button(cam, text="Drop clients", command=lambda: sim.cam and sim.cam.drop_clients()).pack(fill="x")
    vfail = tk.BooleanVar()
    ttk.Checkbutton(cam, text="video failure (503)", variable=vfail, command=lambda: sim.video and sim.video.set_failing(vfail.get())).pack(anchor="w")

    status = tk.StringVar()
    tk.Label(root, textvariable=status, bg="#0d1422", fg="#e3eaf6", font=("Consolas", 10), justify="left", anchor="w").pack(fill="x", padx=8)

    mid = ttk.Frame(root, padding=6)
    mid.pack(fill="both", expand=True)
    filt = tk.StringVar(value="ALL")
    bar = ttk.Frame(mid)
    bar.pack(fill="x")
    ttk.Label(bar, text="Log filter:").pack(side="left")
    ttk.Combobox(bar, textvariable=filt, values=["ALL", "FC", "CAM", "VIDEO", "SCENARIO"], width=10, state="readonly").pack(side="left")
    ttk.Button(bar, text="Export CSV", command=lambda: _export(events, "csv")).pack(side="right")
    ttk.Button(bar, text="Export JSON", command=lambda: _export(events, "json")).pack(side="right")
    lst = tk.Listbox(mid, bg="#070b14", fg="#c8d3e8", font=("Consolas", 9))
    lst.pack(fill="both", expand=True)

    def refresh():
        fc, c = sim.fc, sim.cam
        lines = []
        if fc:
            v = fc.v
            lines.append(f"FC udp/{fc.port} gcs={fc.gcs} mode={MODE_NAMES.get(v.mode)} armed={v.armed} "
                         f"pos={v.lat:.6f},{v.lon:.6f} alt={v.alt_rel:.1f}m gs={v.groundspeed:.1f} tx={fc.tx_count} rx={fc.rx_count}")
            lines.append(f"TARGET mode={fc.target.mode} {fc.target.lat:.6f},{fc.target.lon:.6f}")
        else:
            lines.append("FC stopped")
        if c:
            s = c.state
            lines.append(f"CAM tcp/{c.port} clients={len(c.clients)} pan={s.pan:.1f} tilt={s.tilt:.1f} zoom={s.zoom:.2f}x mode={s.mode} "
                         f"rate=({s.pan_rate:.1f},{s.tilt_rate:.1f}) zoomdir={s.zoom_dir}")
        else:
            lines.append("CAM stopped")
        lines.append(f"VIDEO {'http/' + str(sim.video.port) + (' FAILING' if sim.video.failing else '') if sim.video else 'stopped'}")
        status.set("\n".join(lines))
        evs = events.snapshot(None if filt.get() == "ALL" else filt.get())[-400:]
        lst.delete(0, "end")
        for e in reversed(evs):
            lst.insert("end", f"{e.iso[11:23]} {e.source:8} {e.kind:14} {e.detail}")
        root.after(300, refresh)

    refresh()
    root.mainloop()


def _export(events, kind):
    path = filedialog.asksaveasfilename(defaultextension="." + kind, filetypes=[(kind.upper(), "*." + kind)])
    if path:
        (events.export_csv if kind == "csv" else events.export_json)(path)
