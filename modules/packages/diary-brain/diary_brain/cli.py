"""`diary-brain`: the service (`serve`) and the owner's commands (run with doas).

    doas diary-brain status
    doas diary-brain enrol list | approve CODE [--yes] | reject CODE
    doas diary-brain devices [revoke DEVICE_ID]
    doas diary-brain runs [activate RUN_ID]
    doas diary-brain rerun [--kind transcribe|analyse|index] [--model NAME]
                           [--from YYYY-MM-DD] [--to YYYY-MM-DD] [--note TEXT]
        (--kind defaults to transcribe, which needs --model; the others take none)
    doas diary-brain jobs [--retry-failed]
    doas diary-brain purge list | confirm ENTRY_ID [--yes]
"""

import argparse
import json
import logging
import signal
import sys
import threading
from datetime import datetime, timezone

from . import admin, config


def _when(ms):
    if ms is None:
        return "-"
    return datetime.fromtimestamp(ms / 1000, tz=timezone.utc).strftime("%Y-%m-%d %H:%M UTC")


def _confirm(prompt: str, yes: bool) -> bool:
    if yes:
        return True
    try:
        with open("/dev/tty") as tty:
            print(f"{prompt} [y/N] ", end="", flush=True)
            return tty.readline().strip().lower() in ("y", "yes")
    except OSError:
        print("no terminal to confirm on; pass --yes", file=sys.stderr)
        return False


def _held(run) -> str:
    for key, noun in (("transcripts", "transcripts"), ("analyses", "analyses"), ("index_entries", "index entries")):
        if key in run:
            return f"{run[key]} {noun}"


def _status_text(s: dict) -> str:
    lines = [f"{k}: {v}" for k, v in s.items() if k not in ("derive", "index_pending")]
    lines += [f"{kind} jobs: " + ", ".join(f"{n} {state}" for state, n in states.items()) for kind, states in s["derive"].items()]
    pending = s["index_pending"]
    if pending:
        lines.append(f"index run {pending['run_id']} pending: {pending['missing']} entries not in it yet")
    return "\n".join(lines)


def serve(cfg):
    from .api import MetricsServer, Server
    from .admin import AdminServer
    from .derive import DeriveWorker
    from .service import Brain
    from .worker import Worker

    logging.basicConfig(level=logging.INFO, format="%(levelname)s %(name)s: %(message)s", stream=sys.stderr)
    brain = Brain(cfg)
    workers = [Worker(brain)]
    if cfg.analysis_enabled:
        workers.append(DeriveWorker(brain))
    servers = [Server((cfg.listen_host, cfg.listen_port), brain), AdminServer(cfg.admin_socket, brain)]
    if cfg.metrics_port:
        servers.append(MetricsServer((cfg.metrics_host, cfg.metrics_port), brain))
    for s in servers:
        threading.Thread(target=s.serve_forever, daemon=True).start()
    for w in workers:
        w.start()
    logging.getLogger("diary_brain").info(
        "listening on %s:%d (%s); ingest run %s", cfg.listen_host, cfg.listen_port, brain.recipient_id, brain.ingest_run
    )
    done = threading.Event()
    for sig in (signal.SIGTERM, signal.SIGINT):
        signal.signal(sig, lambda *_: done.set())
    done.wait()
    for s in servers:
        s.shutdown()
    for w in workers:
        w.stop()
    brain.close()
    return 0


def main(argv=None) -> int:
    p = argparse.ArgumentParser(prog="diary-brain", description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--config", help=f"config file (default: $DIARY_BRAIN_CONFIG or {config.DEFAULT_PATH})")
    p.add_argument("--json", action="store_true", help="print raw JSON")
    sub = p.add_subparsers(dest="cmd", required=True)
    sub.add_parser("serve")
    sub.add_parser("status")
    enrol = sub.add_parser("enrol").add_subparsers(dest="action", required=True)
    enrol.add_parser("list")
    a = enrol.add_parser("approve")
    a.add_argument("code")
    a.add_argument("--yes", action="store_true")
    enrol.add_parser("reject").add_argument("code")
    dev = sub.add_parser("devices").add_subparsers(dest="action")
    dev.add_parser("list")
    dev.add_parser("revoke").add_argument("device_id")
    runs = sub.add_parser("runs").add_subparsers(dest="action")
    runs.add_parser("list")
    runs.add_parser("activate").add_argument("run_id")
    rerun = sub.add_parser("rerun")
    rerun.add_argument("--kind", choices=("transcribe", "analyse", "index"), default="transcribe")
    rerun.add_argument("--model")
    rerun.add_argument("--from", dest="date_from")
    rerun.add_argument("--to", dest="date_to")
    rerun.add_argument("--note")
    jobs = sub.add_parser("jobs")
    jobs.add_argument("--retry-failed", action="store_true")
    purge = sub.add_parser("purge").add_subparsers(dest="action", required=True)
    purge.add_parser("list")
    c = purge.add_parser("confirm")
    c.add_argument("entry_id")
    c.add_argument("--yes", action="store_true")
    args = p.parse_args(argv)
    if args.cmd == "rerun" and (args.model is None) == (args.kind == "transcribe"):
        rerun.error("--model is required with --kind transcribe" if args.model is None else "--model is only for --kind transcribe")

    cfg = config.load(args.config)
    if args.cmd == "serve":
        return serve(cfg)

    def call(cmd, **kw):
        try:
            return admin.call(cfg.admin_socket, cmd, **kw)
        except (FileNotFoundError, ConnectionRefusedError):
            sys.exit("diary-brain is not running (no admin socket)")
        except PermissionError:
            sys.exit("permission denied: run with doas")
        except RuntimeError as e:
            sys.exit(f"error: {e}")

    def out(result, text):
        print(json.dumps(result, indent=2, ensure_ascii=False) if args.json else text)

    action = getattr(args, "action", None)
    if args.cmd == "status":
        s = call("status")
        out(s, _status_text(s))
    elif args.cmd == "enrol" and action == "list":
        rows = call("enrol-list")
        out(rows, "\n".join(f"{r['code']}  {r['device_id']}  {r['name']}  (expires {_when(r['expires_at'])})" for r in rows) or "no pending enrolments")
    elif args.cmd == "enrol" and action == "approve":
        r = call("enrol-show", code=args.code)
        print(f"device:            {r['name']} ({r['app'] or '?'} {r['app_version'] or ''})")
        print(f"device id:         {r['device_id']}   (Grove shows the same)")
        print(f"brain fingerprint: {r['brain_fingerprint']}   (Grove shows the same)")
        if not _confirm("approve?", args.yes):
            print("not approved")
            return 1
        r = call("enrol-approve", code=args.code)
        out(r, f"enrolled {r['device_id']} ({r['name']})")
    elif args.cmd == "enrol" and action == "reject":
        out(call("enrol-reject", code=args.code), "rejected")
    elif args.cmd == "devices" and action == "revoke":
        out(call("revoke", device_id=args.device_id), f"revoked {args.device_id}")
    elif args.cmd == "devices":
        rows = call("devices")
        out(
            rows,
            "\n".join(
                f"{d['device_id']}  {d['name']}  enrolled {_when(d['enrolled_at'])}" + (f"  REVOKED {_when(d['revoked_at'])}" if d["revoked_at"] else "")
                for d in rows
            )
            or "no devices",
        )
    elif args.cmd == "runs" and action == "activate":
        out(call("activate", run_id=args.run_id), f"active run: {args.run_id}")
    elif args.cmd == "runs":
        rows = call("runs")
        out(
            rows,
            "\n".join(
                f"{'*' if r['active'] else ' '}{'i' if r['ingest'] else ' '} {r['run_id']}  {r['kind']:<10}  {r['model_id']}  "
                f"{_held(r)}, {r['pending']} pending"
                + (f"  ({r['note']})" if r["note"] else "")
                for r in rows
            )
            + "\n(* active: served to Grove, one per kind; i: new uploads go here)",
        )
    elif args.cmd == "rerun":
        r = call("rerun", kind=args.kind, model=args.model, date_from=args.date_from, date_to=args.date_to, note=args.note)
        then = "it serves search once it holds every entry" if args.kind == "index" else f"switch with `diary-brain runs activate {r['run_id']}`"
        out(r, f"run {r['run_id']}: {r['queued']} entries queued; {then}")
    elif args.cmd == "jobs":
        if args.retry_failed:
            r = call("retry-failed")
            out(r, f"requeued {r['requeued']} failed job(s)")
        else:
            rows = call("jobs")
            out(
                rows,
                "\n".join(f"{j['job_id']}  {j['state']}  attempts {j['attempts']}  run {j['run_id']}  {j['error'] or ''}" for j in rows) or "no open jobs",
            )
    elif args.cmd == "purge" and action == "list":
        rows = call("purge-list")
        out(rows, "\n".join(f"{r['entry_id']}  recorded {_when(r['recorded_at'])}  requested {_when(r['purge_requested_at'])}" for r in rows) or "no purge requests")
    elif args.cmd == "purge" and action == "confirm":
        if not _confirm(f"purge {args.entry_id} for good (sealed files, transcripts)?", args.yes):
            print("not purged")
            return 1
        out(call("purge", entry_id=args.entry_id), f"purged {args.entry_id}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
