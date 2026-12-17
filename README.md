# ScalaISL

Scala bindings to the [Integer Set Library (ISL)](https://libisl.sourceforge.io/)

## **Disclaimer**

This project is in an **experimental state**, is **not intended for serious or production use at this stage**, and **might never be**. It was developed to support my own research and workflow. There are **no guarantees** of stability, maintenance, completeness, or particular direction.

## What is there

- Scala types for core ISL constructs: `isl_set`, `isl_map`, etc.
- Simple method syntax to call most functions.
- Scala-shaped mappings for `isl_bool`, `isl_stat`, `isl_size`, and nullable object results, with `IslError` for failures.
- Ownership-aware wrappers with best-effort `Cleaner` release, run on the thread
  calling ISL; contexts are never released. Use ScalaISL from one thread at a time.
- Generated Scaladoc recovered from ISL headers and implementation files.
- Callbacks as plain Scala closures; an exception thrown by a callback is rethrown by the ISL call.
- ISL lists as Scala `IndexedSeq`s; Scala collections convert to ISL lists.
- Identifiers carrying any Scala value, as ISL's C++ bindings do with `std::any`.
- A Scala 3/libclang binding generator.
- One public API on three platforms: the JVM, GraalVM Native Image, and Scala Native.

## Platforms

ScalaISL targets Linux x86-64, macOS on Apple Silicon (aarch64), and Windows x64.
The bundled macOS library targets macOS 13 and later. Use an ARM64 JDK on Apple Silicon.

| Platform | Requirements | ISL library |
|---|---|---|
| JVM | JDK 22 or later | Bundled `libisl.so`, `libisl.dylib`, or `isl.dll`, extracted on first use |
| GraalVM Native Image | Tested with GraalVM CE for JDK 25; no configuration | Bundled, kept as an image resource |
| Scala Native 0.5 | None | Compiled from bundled C sources when the application is linked |

- **JVM**: calls go through Java's Foreign Function & Memory (FFM) API, with no
  runtime dependency. The JDK warns about restricted methods unless the
  application runs with `--enable-native-access=ALL-UNNAMED`.
- **GraalVM Native Image**: the jar ships
  `META-INF/native-image/io.github.papychacal/scalaisl/reachability-metadata.json`,
  generated with the bindings. It registers every FFM downcall and upcall
  signature, the callback trampolines, and the bundled library. Its
  `native-image.properties` initializes two classes at run time: the one
  holding the `Cleaner` thread and the one holding the FFM linker. Images built
  with `--initialize-at-build-time` need no exemption for ScalaISL, and every
  other ScalaISL class may be initialized at build time.
- **Scala Native**: the raw layer is `@extern` declarations. The jar ships
  ISL's C sources under `scala-native/`, which Scala Native compiles and links
  into the application like its own native code. An application's first link
  compiles ISL (a few seconds; cached afterwards), with the optimisation level
  of its build mode: unoptimised in debug builds, `-O2` or `-O3` in release
  builds.

On Windows x64, ISL parameters and results of type C `long` and `unsigned long`
use 32 bits. ScalaISL exposes them as Scala `Long` on all platforms. On Windows,
arguments keep their low 32 bits. Use `Val("4294967296")` for integers outside
the range of C `long`. The `size_t` and `long long` types remain 64-bit.

## Current limitations

- The public mapping report still identifies declarations that need bespoke
  wrappers, such as by-value `isl_maybe_*` structs and consuming types without
  a native copy operation.
- Callbacks need ISL's `void *user` argument to reach their Scala closure.
  Functions whose callback has none, such as `isl_id_set_free_user`, are
  reported in the generation report and absent from the Scala API.

### Equality and hashing

ScalaISL currently uses JVM identity equality and hashing. Semantic equality
is available explicitly through `isEqual`, and `hash` remains a separate
operation from `hashCode`. A unified value-based equality and hashing policy is
future work.

## Examples

The [guides](docs/_docs/index.md) show usage; their snippets are compiled when
the Scaladoc site is built. The [test suite](test/src/) checks the runtime
behaviour.

The public API reports failures as `IslError`. Predicates return `Boolean`,
status operations return `Unit`, and sizes return `Int`. Callbacks return
`Unit` or `Boolean` and report failure by throwing.
Only documented optional answers return `Option`.

## How to

### Compile

The build downloads the official ISL 0.28 release archive from
[`libisl.sourceforge.io`](https://libisl.sourceforge.io/isl-0.28.tar.gz) and
builds it locally. The Scala/libclang generator parses this downloaded source
tree directly; the source tree is never patched or modified.
All platforms use ISL's `imath-32` backend, so consumers need neither a system
ISL installation nor GMP. To build on macOS, install the Xcode Command Line
Tools (`xcode-select --install`) and an ARM64 JDK 22 or later.

```bash
./mill compile
```

On Windows x64, use an x64 Visual Studio developer shell with LLVM on
`PATH` and [MSYS2](https://www.msys2.org/) installed. In the MSYS2 UCRT64
shell, install `make`, `diffutils`, and `mingw-w64-ucrt-x86_64-gcc` with
`pacman -S`. If MSYS2 is installed outside `C:\msys64`, set `MSYS2_ROOT`
to its installation directory. Run the Mill commands in the developer
shell using `.\mill.bat` in place of `./mill`.

### Run the tests

The same suites run on each platform.

```bash
./mill test                # JVM
./mill native.test         # Scala Native
./mill graal.nativeRun     # GraalVM Native Image with build-time initialization
```

`graal` takes JUnit's reflection metadata from the GraalVM tracing agent. It
discards what the agent records about ScalaISL itself, so the image relies on
the metadata shipped in the jar, as an application's image would.

### Check the generator fixtures

```bash
./mill bindgen.check
```

### Build Scaladoc

```bash
./mill docJar
```

The Scaladoc site combines the user guides in [`docs/_docs`](docs/_docs) with
the generated API reference. Its Scala examples are compiled during the build,
so documentation changes fail when a snippet no longer matches the public API.

Generated sources live only in Mill task output (`out/bindings.dest`). They are regenerated
from the downloaded ISL sources and are not committed.

### Publish locally

By default, local JVM builds bundle only the host library.

```bash
./mill publishLocal
```

### Package all platforms

Each entry in the publishing matrix builds and tests ScalaISL, then uploads
its JVM native resources. A separate job merges the uploads into
`native-libs/native/` and packages `libisl.so`, `libisl.dylib`, and `isl.dll` in
one JVM jar. Scala Native bundles C sources and needs no extra library.

To reproduce this locally, run `./mill nativeResources` at the same revision
on each platform. Copy the contents of all `out/nativeResources.dest/`
directories into `native-libs/` on the packaging machine, preserving the
`native/` subdirectory. Run `./mill jar`. While `native-libs/native/` exists,
Mill uses its contents as the complete set of JVM native libraries. Remove
the staging directory to resume host-only builds.
