from pathlib import Path
import sys
import grpc_tools
from grpc_tools import protoc

ROOT = Path(__file__).resolve().parent
PROTO_DIR = ROOT.parent / "app" / "src" / "main" / "proto"
WELL_KNOWN_DIR = Path(grpc_tools.__file__).resolve().parent / "_proto"
OUT_DIR = ROOT / "generated"


def main() -> int:
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    (OUT_DIR / "__init__.py").touch(exist_ok=True)
    proto_file = PROTO_DIR / "flood_monitor.proto"
    args = [
        "grpc_tools.protoc",
        f"-I{PROTO_DIR}",
        f"-I{WELL_KNOWN_DIR}",
        f"--python_out={OUT_DIR}",
        f"--grpc_python_out={OUT_DIR}",
        str(proto_file),
    ]
    code = protoc.main(args)
    if code != 0:
        print(f"protoc failed with exit code {code}", file=sys.stderr)
    return code


if __name__ == "__main__":
    raise SystemExit(main())
