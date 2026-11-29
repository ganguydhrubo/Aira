# Sandbox native programs: sources, licenses and source release

Aira's sandbox ships three executables, all in `app/src/main/jniLibs/arm64-v8a/`, installed with the APK into `nativeLibraryDir`.
Aira runs them only as child processes and does not link against them.

| File | What it is | Source | Version | License |
|---|---|---|---|---|
| `libproot.so` | PRoot itself, with talloc statically linked | PRoot: the `proot` source archive in `sources.lock`, plus `patches/proot-*.patch`; talloc: the `talloc` source archive in `sources.lock`, only `talloc.c` is compiled, unmodified | PRoot 5.4.0, talloc 2.4.3 | GPL-2.0-or-later (PRoot), LGPL-3.0-or-later (talloc) |
| `libproot_loader.so` | PRoot's loader (static, `-nostdlib`) | The same PRoot source archive | 5.4.0 | GPL-2.0-or-later |
| `libairarun.so` | Aira's sandbox launcher (timeout, offline mode, cleanup, pseudo-terminal) | `app/src/main/cpp/airarun/airarun.c` | Ships with Aira | MIT |

The full license texts and copyright notices (`licenses/THIRD_PARTY_NOTICES.md`) are all in `licenses/` at the repository root.

## Bundled runtime environment

The runtime environment (a minimal Alpine 3.22 root filesystem plus packages such as Python and Node) ships with the APK, in
`app/src/main/assets/runtime/rootfs.tar.xz`. When Aira first starts on the phone, it is unpacked in the background into `files/sandbox/rootfs`, without using the network.

- `runtime/sources.lock`: the address and SHA-256 of the minimal root filesystem, and for each package its repository, version, APKINDEX checksum and the SHA-256 of its `.apk`.
- `runtime/pip-requires.lock`: the wheels to bake into `site-packages` (name, version, file name, download address, SHA-256, license). At build time each SHA-256 is checked
  and the wheel is unpacked directly without running pip, so offline builds and rebuilds do not depend on PyPI; after changing the minor Python version, resolve again by the wheel's own tag. This file
  is a required build input just like `sources.lock`, and the build fails without it. Wheels are also code shipped with the APK, so `license` is a required build field (it records the license declared in the wheel's own
  `METADATA`): for a wheel licensed GPL/LGPL/MPL, `runtime-sources.py` fetches the sdist of the same version and puts it in the source package.
- `build-runtime.py`: downloads according to `sources.lock`, verifies, and assembles `rootfs.tar.xz`. It never runs apk: it unpacks packages according to the apk layout,
  and writes `/lib/apk/db/installed` from the signed package metadata, so the database seen by apk inside the runtime environment is consistent.
  Each `.apk` is checked for: the SHA-256 in the lock file, its own RSA signature (the public key comes from the pinned minimal root filesystem), the control segment checksum matching APKINDEX,
  and the data segment matching the `datahash` in the signed `.PKGINFO`. Install scripts and triggers that would run on the phone must each be listed in `SCRIPTS_NOT_RUN`
  (pinned by the SHA-256 of their content, with a note on why not running them is correct), otherwise the build fails.
  It also generates `app/src/main/java/com/ganguydhrubo/aira/cap/sandbox/BundledRuntime.kt` (version, SHA-256, size) and
  `app/src/main/assets/runtime/packages.json` (all packages, versions and licenses; the "Open-source licenses" page is generated from it).
- The output is reproducible byte for byte:

```bash
python3 tools/sandbox/build-runtime.py --resolve   # after changing the Alpine minor version or packages, resolve the dependencies again and rewrite runtime/sources.lock
python3 tools/sandbox/build-runtime.py             # generates rootfs.tar.xz, BundledRuntime.kt, packages.json
python3 tools/sandbox/build-runtime.py --check     # regenerates and compares with the artifacts in the repository; exits 1 on a mismatch or a missing artifact
```

`WANT` in `build-runtime.py` must match core's `SANDBOX_PACKAGES` (checked by `BundledRuntimeTest`).

`--resolve` resolves the dependency closure from the branch index. When the minimal root filesystem is older than the index, that package stays at the root filesystem's version in the runtime environment
(an `apk` entry in the lock file cannot replace a package that comes with the root filesystem), so when a package requires its exact version `--resolve` fails directly
and says which minirootfs version to switch to.

The runtime environment includes `tzdata`. Every time a command is started, `ProcRunner.env` writes the phone's current IANA time zone into `TZ`,
so the local time in the command line, Python and Node matches the phone, with daylight saving time and historical offset rules kept; after the phone changes its time zone, the next command follows.

## Files

- `sources.lock`: one line per source: `name version download-address SHA-256`. Both compiling and building the source package use only the source archives listed here, and the SHA-256 is checked after download.
- `patches/`: changes to the upstream source, named `<name>-<number>-<description>.patch`, applied with `patch -p1` in file name order. A patch follows the license of the component it modifies.
  - `proot-0001-exitkill.patch`: adds `PTRACE_O_EXITKILL` to PRoot's trace options. This way when PRoot exits (even if killed by SIGKILL), the kernel kills all traced processes, and commands in the sandbox do not keep running in the background.
  - `proot-0002-seccomp-trap-enosys.patch`: the seccomp policy Android installs for apps sends SIGSYS for new system calls (io_uring, clone3, faccessat2, epoll_pwait2, rseq and so on) and takes priority over any filter installed later, so a program in the sandbox is killed as soon as it probes. At the signal stop for such a SIGSYS (`si_code == SYS_SECCOMP`), PRoot changes the return value to `-ENOSYS` and cancels the signal, so the program takes its own fallback; on arm64 a faccessat2 that carries only `AT_EACCESS` is reissued as faccessat (an app process always has the same real and effective identity, so the two are equivalent), and the permission decision is still made by the kernel.
  - `proot-0003-arm64-new-path-syscalls.patch`: PRoot 5.4.0's arm64 syscall number table stops at statx(291), so PRoot does not recognize calls added after it; when the platform lets them through, they reach the kernel with an unconverted path and run against the host path (for example musl's `faccessat(..., AT_EACCESS)` tries faccessat2 first and judges the wrong file). These numbers are added and put in PRoot's seccomp trace list: faccessat2 and fchmodat2 convert paths just like faccessat and fchmodat; execveat (which would bypass execve handling), openat2 (its `RESOLVE_*` rules apply to the directory tree inside the sandbox), io_uring_setup (path operations do not go through system calls), the new mount interfaces (open_tree, move_mount, fspick, mount_setattr, open_tree_attr), the *xattrat calls such as setxattrat, and file_getattr/file_setattr all return `-ENOSYS`, so the caller falls back to the old calls, which PRoot converts normally. It also fixes the out-of-range check in the table lookup (`index > length` becomes `>=`).
  - `proot-0004-link2symlink-fstat-nonfile.patch`: when fstat returns, the link2symlink extension lstat's the descriptor's `/proc` link as a path; for pipes, sockets and the like (`pipe:[...]`) lstat fails, and the original code then went on to read an uninitialized stat structure, so depending on the leftover values on the stack it sometimes turned a successful fstat into -1 (EPERM). Programs that check the standard descriptors at startup (node simply aborts) therefore failed at random. It now does nothing when lstat fails; the `" (deleted)"` suffix is checked only after the link has been read; and when the link target is gone it returns -errno instead of -1.
- `build-native.sh`: downloads the sources from `sources.lock`, checks the SHA-256, applies the patches, and cross-compiles the three programs with NDK 28.2.13676358 (API 30).

## Reproducing the build

```bash
export ANDROID_NDK_HOME=$ANDROID_HOME/ndk/28.2.13676358
tools/sandbox/build-native.sh           # builds and overwrites the artifacts in app/src/main/jniLibs/arm64-v8a/
tools/sandbox/build-native.sh --check   # only rebuilds and compares the SHA-256 with the artifacts in the repository; exits 1 on a mismatch
```

The build applies a path prefix mapping and does not write a build-id, so artifacts built with the same NDK are byte-for-byte identical. `--check` confirms that the binaries in the repository really come from these sources.

## Publishing the source package together with the APK

Every time an APK is released, the source archives listed in `sources.lock`, `patches/`, the build scripts and the licenses must be packaged into `aira-<version>-gpl-sources.tar.gz` and placed on the same release page as the APK. Run from the repository root:

```bash
set -euo pipefail   # stop if any step fails, so no package with missing sources is produced
VERSION=$(sed -n 's/.*versionName = "\(.*\)".*/\1/p' app/build.gradle.kts)
NAME=aira-$VERSION-gpl-sources
OUT=build/gpl-sources/$NAME
rm -rf "$OUT" && mkdir -p "$OUT"
while read -r name version url sum; do
  case "$name" in ''|'#'*) continue ;; esac
  curl -fsSL "$url" -o "$OUT/$name-$version.tar.gz"
  echo "$sum  $OUT/$name-$version.tar.gz" | shasum -a 256 -c -
done < tools/sandbox/sources.lock
cp -R tools/sandbox/patches tools/sandbox/sources.lock tools/sandbox/build-native.sh tools/sandbox/README.md "$OUT/"
cp licenses/GPL-2.0.txt licenses/GPL-3.0.txt licenses/LGPL-3.0.txt "$OUT/"
# For every GPL/LGPL/MPL package in the runtime environment: Alpine's build recipe (pinned to the aports commit recorded for the package) and the upstream source, each checked by SHA-512;
# for the copyleft wheels baked into site-packages (the license is written in runtime/pip-requires.lock), take the sdist of the same version and check it by PyPI's SHA-256
python3 tools/sandbox/runtime-sources.py "$OUT/runtime"
cp tools/sandbox/build-runtime.py tools/sandbox/runtime-sources.py app/src/main/assets/runtime/packages.json "$OUT/runtime/"
cp -R tools/sandbox/runtime "$OUT/runtime/lock"
COPYFILE_DISABLE=1 tar -czf "build/gpl-sources/$NAME.tar.gz" -C build/gpl-sources "$NAME"
```

Running it produces `build/gpl-sources/aira-<version>-gpl-sources.tar.gz`. Before uploading, take a look with `tar -tzf` and confirm that it contains the two source archives, `patches/`,
and under `runtime/` a directory for every GPL/LGPL/MPL package, a directory for every copyleft wheel, and `runtime/SOURCES.txt` (sources such as gcc are large, so the whole package is a few hundred MB).
