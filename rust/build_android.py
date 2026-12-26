"""Build only the two Android JNI libraries from this workspace. No network needed."""
from pathlib import Path
import os
import platform
import shutil
import subprocess
import sys

ROOT = Path(__file__).resolve().parent
TARGETS = (
    ("arm64-v8a", "aarch64-linux-android", "aarch64-linux-android23"),
    ("armeabi-v7a", "armv7-linux-androideabi", "armv7a-linux-androideabi23"),
)


def main(ndk, output):
    host = {"Windows": "windows", "Linux": "linux", "Darwin": "darwin"}[platform.system()]
    tools = ndk / "toolchains/llvm/prebuilt" / (host + "-x86_64") / "bin"
    clang = tools / ("clang.exe" if os.name == "nt" else "clang")
    if not clang.is_file():
        raise SystemExit(f"Missing Android NDK compiler: {clang}")
    for abi, rust_target, clang_target in TARGETS:
        env = os.environ.copy()
        for key in ("RUSTFLAGS", "CARGO_ENCODED_RUSTFLAGS"):
            env.pop(key, None)
        key = "CARGO_TARGET_" + rust_target.upper().replace("-", "_")
        env[key + "_LINKER"] = str(clang)
        env[key + "_RUSTFLAGS"] = (
            f"-C link-arg=--target={clang_target} -C link-arg=-Wl,-z,max-page-size=16384 "
            "-C link-arg=-Wl,-soname,libdiplay_core.so"
        )
        subprocess.run(
            ["cargo", "build", "--locked", "--offline", "--release", "-p", "diplay-jni",
             "--target", rust_target, "--target-dir", str(ROOT / "target")],
            cwd=ROOT, env=env, check=True,
        )
        target = output / abi / "libdiplay_core.so"
        target.parent.mkdir(exist_ok=True, parents=True)
        shutil.copyfile(ROOT / "target" / rust_target / "release" / target.name, target)


if __name__ == "__main__":
    main(Path(sys.argv[1]).resolve(), Path(sys.argv[2]).resolve())
