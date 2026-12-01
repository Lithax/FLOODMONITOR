import argparse
import asyncio
from datetime import datetime, timezone
import importlib
import os
from pathlib import Path
import shlex
import sys

import grpc
from google.protobuf.timestamp_pb2 import Timestamp

GENERATED_DIR = Path(__file__).resolve().parent / "generated"
if str(GENERATED_DIR) not in sys.path:
    sys.path.insert(0, str(GENERATED_DIR))

try:
    import flood_monitor_pb2 as pb
    import flood_monitor_pb2_grpc as pb_grpc
except ImportError:
    from generate_protos import main as generate_protos

    if generate_protos() != 0:
        raise SystemExit(1)
    importlib.invalidate_caches()
    import flood_monitor_pb2 as pb
    import flood_monitor_pb2_grpc as pb_grpc


def parse_bool(value: str) -> bool:
    lowered = value.strip().lower()
    if lowered in ("true", "1", "yes"):
        return True
    if lowered in ("false", "0", "no"):
        return False
    raise argparse.ArgumentTypeError(f"Expected boolean (true/false), got '{value}'")


def parse_warning_level(value: str) -> int:
    normalized = value.strip().upper()
    if not normalized.startswith("WARNING_LEVEL_"):
        normalized = f"WARNING_LEVEL_{normalized}"
    try:
        return pb.WarningLevel.Value(normalized)
    except ValueError as exc:
        raise argparse.ArgumentTypeError(f"Unknown warning level: '{value}'") from exc


def parse_timestamp(value: str) -> Timestamp:
    try:
        normalized = value.strip()
        if normalized.endswith("Z"):
            normalized = normalized[:-1] + "+00:00"
        dt = datetime.fromisoformat(normalized)
        if dt.tzinfo is None:
            dt = dt.replace(tzinfo=timezone.utc)
        ts = Timestamp()
        ts.FromDatetime(dt.astimezone(timezone.utc))
        return ts
    except ValueError as exc:
        raise argparse.ArgumentTypeError(f"Invalid ISO-8601 timestamp: '{value}'") from exc


def fmt_level(level: int) -> str:
    return pb.WarningLevel.Name(level).removeprefix("WARNING_LEVEL_")


def fmt_status(status: int) -> str:
    return pb.StationStatus.Name(status).removeprefix("STATION_STATUS_")


def fmt_timestamp(ts: Timestamp) -> str:
    dt = datetime.fromtimestamp(ts.seconds, tz=timezone.utc)
    if ts.nanos:
        return f"{dt.strftime('%Y-%m-%dT%H:%M:%S')}.{ts.nanos:09d}Z"
    return dt.strftime("%Y-%m-%dT%H:%M:%SZ")


def print_station(s: pb.Station) -> None:
    print(
        f"[{s.id}] {s.name} ({s.river}) | active={s.is_active} | status={fmt_status(s.status)} | "
        f"warning={fmt_level(s.current_warning_level)} | "
        f"loc=({s.location.latitude:.4f}, {s.location.longitude:.4f}) | "
        f"thresholds=({s.normal_water_level:.1f}/{s.warning_water_level:.1f}/{s.critical_water_level:.1f} cm)"
    )


def print_measurement(m: pb.Measurement) -> None:
    print(
        f"station={m.station_id} | time={fmt_timestamp(m.timestamp)} | "
        f"water={m.water_level:.1f} cm | flow={m.flow_rate:.1f} m3/s | "
        f"rain={m.rainfall:.1f} mm/h | temp={m.temperature:.1f} C | "
        f"battery={m.battery_level:.1f}% | status={fmt_status(m.status)} | "
        f"warning={fmt_level(m.warning_level)}"
    )


def print_rpc_error(err: grpc.RpcError) -> None:
    code = err.code()
    details = err.details() or ""
    if code == grpc.StatusCode.DEADLINE_EXCEEDED:
        print(f"Error [DEADLINE_EXCEEDED]: Request timed out ({details})", file=sys.stderr)
    elif code == grpc.StatusCode.UNAVAILABLE:
        print(f"Error [UNAVAILABLE]: Could not reach server ({details})", file=sys.stderr)
    else:
        print(f"Error [{code.name}]: {details}", file=sys.stderr)


class FloodMonitorClient:
    def __init__(self, target: str, deadline: float) -> None:
        self.target = target
        self.deadline = deadline
        self.channel = grpc.insecure_channel(target)
        self.stub = pb_grpc.FloodMonitorServiceStub(self.channel)
        self._aio_channel: grpc.aio.Channel | None = None
        self._aio_stub: pb_grpc.FloodMonitorServiceStub | None = None

    def close(self) -> None:
        self.channel.close()

    async def close_async(self) -> None:
        if self._aio_channel is not None:
            await self._aio_channel.close()
            self._aio_channel = None
            self._aio_stub = None

    def _get_aio_stub(self) -> pb_grpc.FloodMonitorServiceStub:
        if self._aio_channel is None:
            self._aio_channel = grpc.aio.insecure_channel(self.target)
            self._aio_stub = pb_grpc.FloodMonitorServiceStub(self._aio_channel)
        assert self._aio_stub is not None
        return self._aio_stub

    def list_stations(self, river: str | None, active: bool | None, warning_level: int | None) -> None:
        req = pb.ListStationsRequest()
        if river is not None:
            req.river = river
        if active is not None:
            req.is_active = active
        if warning_level is not None:
            req.warning_level = warning_level
        resp = self.stub.ListStations(req, timeout=self.deadline)
        if not resp.stations:
            print("No stations matched.")
            return
        for station in resp.stations:
            print_station(station)

    def get_station(self, station_id: str) -> None:
        resp = self.stub.GetStation(pb.GetStationRequest(station_id=station_id), timeout=self.deadline)
        print_station(resp)

    def get_latest(self, station_id: str) -> None:
        resp = self.stub.GetLatestMeasurement(
            pb.GetLatestMeasurementRequest(station_id=station_id),
            timeout=self.deadline,
        )
        print_measurement(resp)

    def list_measurements(
        self,
        station_id: str,
        from_ts: Timestamp | None,
        to_ts: Timestamp | None,
        limit: int | None,
        warning_level: int | None,
    ) -> None:
        req = pb.ListMeasurementsRequest(station_id=station_id)
        if from_ts is not None:
            req.from_.CopyFrom(from_ts) if hasattr(req, "from_") else getattr(req, "from").CopyFrom(from_ts)
        if to_ts is not None:
            req.to.CopyFrom(to_ts)
        if limit is not None:
            req.limit = limit
        if warning_level is not None:
            req.warning_level = warning_level
        resp = self.stub.ListMeasurements(req, timeout=self.deadline)
        if not resp.measurements:
            print("No measurements matched.")
            return
        for measurement in resp.measurements:
            print_measurement(measurement)

    def list_alerts(self, river: str | None, warning_level: int | None) -> None:
        req = pb.ListAlertsRequest()
        if river is not None:
            req.river = river
        if warning_level is not None:
            req.warning_level = warning_level
        resp = self.stub.ListAlerts(req, timeout=self.deadline)
        if not resp.alerts:
            print("No active alerts.")
            return
        for alert in resp.alerts:
            print(f"ALERT {alert.station.name} ({alert.station.river}): ", end="")
            print_measurement(alert.measurement)

    async def subscribe(
        self,
        station_id: str,
        warning_level: int | None,
        stream_deadline: float | None,
    ) -> None:
        req = pb.SubscribeMeasurementsRequest(station_id=station_id)
        if warning_level is not None:
            req.warning_level = warning_level
        stub = self._get_aio_stub()
        call = stub.SubscribeMeasurements(req, timeout=stream_deadline)
        print(f"Subscribed to station {station_id} (Ctrl+C to cancel)...")
        try:
            async for measurement in call:
                print_measurement(measurement)
        except asyncio.CancelledError:
            call.cancel()
            print("\nSubscription cancelled.")
        except grpc.aio.AioRpcError as err:
            if err.code() == grpc.StatusCode.CANCELLED:
                print("\nSubscription cancelled.")
            else:
                raise


def build_command_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(prog="flood-monitor", add_help=True)
    sub = parser.add_subparsers(dest="command")

    p_stations = sub.add_parser("stations", help="List monitoring stations")
    p_stations.add_argument("--river")
    p_stations.add_argument("--active", type=parse_bool)
    p_stations.add_argument("--warning-level", type=parse_warning_level)

    p_station = sub.add_parser("station", help="Show one station")
    p_station.add_argument("station_id")

    p_latest = sub.add_parser("latest", help="Show latest measurement of a station")
    p_latest.add_argument("station_id")

    p_meas = sub.add_parser("measurements", help="List historical measurements")
    p_meas.add_argument("station_id")
    p_meas.add_argument("--from", dest="from_ts", type=parse_timestamp)
    p_meas.add_argument("--to", dest="to_ts", type=parse_timestamp)
    p_meas.add_argument("--limit", type=int)
    p_meas.add_argument("--warning-level", type=parse_warning_level)

    p_alerts = sub.add_parser("alerts", help="List active alerts")
    p_alerts.add_argument("--river")
    p_alerts.add_argument("--warning-level", type=parse_warning_level)

    p_sub = sub.add_parser("subscribe", help="Subscribe to live measurements")
    p_sub.add_argument("station_id")
    p_sub.add_argument("--warning-level", type=parse_warning_level)
    p_sub.add_argument("--stream-deadline", type=float, default=None)

    sub.add_parser("interactive", help="Start interactive session reusing one channel")
    return parser


def run_command(client: FloodMonitorClient, loop: asyncio.AbstractEventLoop, args: argparse.Namespace) -> int:
    try:
        if args.command == "stations":
            client.list_stations(args.river, args.active, args.warning_level)
        elif args.command == "station":
            client.get_station(args.station_id)
        elif args.command == "latest":
            client.get_latest(args.station_id)
        elif args.command == "measurements":
            client.list_measurements(args.station_id, args.from_ts, args.to_ts, args.limit, args.warning_level)
        elif args.command == "alerts":
            client.list_alerts(args.river, args.warning_level)
        elif args.command == "subscribe":
            task = loop.create_task(client.subscribe(args.station_id, args.warning_level, args.stream_deadline))
            try:
                loop.run_until_complete(task)
            except KeyboardInterrupt:
                task.cancel()
                loop.run_until_complete(task)
        return 0
    except grpc.RpcError as err:
        print_rpc_error(err)
        return 1


def interactive_loop(client: FloodMonitorClient, loop: asyncio.AbstractEventLoop, cmd_parser: argparse.ArgumentParser) -> int:
    print(f"Connected to {client.target} (unary deadline={client.deadline}s). Type 'help' or 'quit'.")
    while True:
        try:
            line = input("flood> ").strip()
        except (EOFError, KeyboardInterrupt):
            print()
            return 0
        if not line:
            continue
        if line in ("quit", "exit"):
            return 0
        if line == "help":
            print("Commands: stations, station <id>, latest <id>, measurements <id>, alerts, subscribe <id>, quit")
            continue
        try:
            tokens = shlex.split(line)
            args = cmd_parser.parse_args(tokens)
        except SystemExit:
            continue
        if args.command is None or args.command == "interactive":
            continue
        run_command(client, loop, args)


def main(argv: list[str] | None = None) -> int:
    root = argparse.ArgumentParser(description="FloodMonitor gRPC CLI client", add_help=False)
    root.add_argument("--target", default=os.environ.get("FLOOD_MONITOR_GRPC_TARGET", "localhost:9090"))
    root.add_argument("--deadline", type=float, default=float(os.environ.get("FLOOD_MONITOR_DEADLINE", "5.0")))
    root_args, remaining = root.parse_known_args(argv)

    if root_args.deadline <= 0:
        print("Error: --deadline must be positive", file=sys.stderr)
        return 2

    cmd_parser = build_command_parser()
    if remaining and remaining[0] in ("-h", "--help"):
        root.print_help()
        print()
        cmd_parser.print_help()
        return 0

    args = cmd_parser.parse_args(remaining)
    client = FloodMonitorClient(root_args.target, root_args.deadline)
    loop = asyncio.new_event_loop()
    try:
        if args.command is None or args.command == "interactive":
            return interactive_loop(client, loop, cmd_parser)
        return run_command(client, loop, args)
    finally:
        loop.run_until_complete(client.close_async())
        loop.close()
        client.close()


if __name__ == "__main__":
    raise SystemExit(main())
