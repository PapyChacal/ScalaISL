# Scala ISL binding generator

The generator has three deliberately separate pieces:

1. `ClangExtractor` reads `isl/all.h` through libclang, including comments,
   callback types, source locations, and ISL ownership annotations.
2. `IslModel` is the semantic Scala representation used by later stages.
3. `ScalaRenderer` emits the public Scala API once, a raw layer per platform,
   and GraalVM Native Image metadata. Fixed runtime support, result
   conventions, and native library loading live in committed sources: `src`
   (shared), `src-jvm`, and `src-native`. `ScaladocFormatter` only formats
   ordinary comments embedded in generated definitions; Mill remains
   responsible for Scaladoc.

For declarations without useful header prose, `SourceDocumentation` locates
commented production definitions and matches them by canonical C signature.
Each implementation translation unit is parsed in a short-lived worker JVM so
a native libclang failure can be reported without taking down the build.

`generation-report.txt` is emitted beside the generated `.scala` files. Every
header declaration is either present in the raw layer or reported there as
unsupported. Public-layer omissions and ambiguous source-comment matches are
also explicit. The report is a diagnostic build artifact, not a checked-in
drift file.

JavaCPP/libclang is a build-only dependency. Published runtime code has no
dependency beyond the Scala library. The generator currently runs interpreted (`-Xint`) because the
LLVM 21 JavaCPP bindings have shown JIT-dependent native-memory corruption on
JDK 25 while repeatedly traversing large ISL translation units.

## Generated files

| File | Contents |
|---|---|
| `shared/api.scala` | Public API, compiled on every platform |
| `jvm/unsafe.scala` | FFM downcalls, each linked on first use; upcall trampolines |
| `native/unsafe.scala` | Scala Native `@extern` objects (no `@link`: ISL's C sources ship in the jar), string-converting wrappers, `CFuncPtr` trampolines |
| `jvm-resources/META-INF/native-image/.../reachability-metadata.json` | Every downcall and upcall signature, trampoline reflection, bundled library resource |

Both raw layers expose the same Scala signatures. Their types are `Ptr` (a
`MemorySegment` on the JVM, a `Ptr[Byte]` on Scala Native), `String` for C
strings, and Scala primitives. The public API is therefore platform-independent.
A `__isl_give char *` result is freed after decoding.

The generator distinguishes C `long` from `size_t` and `long long` by its
declared spelling. The JVM uses the linker's canonical `long` layout and
the matching `invokeExact` carrier. GraalVM metadata includes both widths.
Scala Native 0.5.13 aliases `CLong` to pointer-sized `Size`, so a link-time
Windows branch selects 32-bit externs for C `long`.

## Callbacks

Native code calls one fixed trampoline per callback signature (`Trampolines`).
Each ISL callback parameter is followed by a `void *user` parameter, which the
callback receives last. The Scala API hides that parameter. `Callbacks` stores
the Scala closure under an integer key and passes the key as the user pointer;
the trampoline looks the closure up. Two constraints make this the only
portable choice:

- a Scala Native `CFuncPtr` cannot capture state;
- GraalVM Native Image must know each upcall target at build time.

ISL annotates every object parameter of its callbacks. libclang visits the
parameters of a function-pointer declarator as children of the parameter, or of
the typedef, declaring it, so `ClangExtractor` reads those annotations as it
reads a function's own. Every object reaches the closure as an owned wrapper,
which it may keep:

- a `__isl_take` argument is wrapped as owned: the wrapper takes ISL's
  reference;
- a `__isl_keep` argument is copied first, which for ISL's reference-counted
  objects only increments the count; an unannotated one is treated the same way
  and reported;
- an object without a copy function stays borrowed and is reported. The only
  case in ISL 0.28 is the `isl_printer` of `print_for` and `print_user`, which
  the closure must return;
- an object returned by a callback is always `__isl_give`; the closure's result
  is copied, so ISL and the Scala wrapper each hold a reference.

A callback that throws must not unwind through C frames. The trampoline records
the exception, returns ISL's error value (`-1` or `NULL`), and the enclosing
ScalaISL call rethrows the exception. A callback parameter without a following
`void *user` is reported as unsupported.

## Lists

An `isl_*_list` class extends `IndexedSeq` of its `get_at` result when it has
the list functions the Scala class needs: `<list>_get_at`, `<list>_size`,
`<list>_alloc` and an `<list>_add` that takes both arguments. Otherwise it
stays an ordinary class. The 15 lists of ISL 0.28 qualify.

- `apply(index)` checks bounds and calls `get_at`; `size` becomes `length`.
- `foreach`, `map` and `every` are omitted: `Seq.foreach` and `Seq.map` have
  the same erased signatures, and Scala's versions copy each element once, as
  ISL's do. `reverse` overrides `Seq.reverse` and returns the list type.
- `equals` and `hashCode` stay reference identity.
- The companion gets `from(values: IterableOnce[A])` and an equal `apply`,
  plus a `given Conversion[IterableOnce[A], List]`; the class is `into`, so
  every parameter of a list type accepts a Scala collection. `ListElement[A, T]`
  accepts `T`, its subclasses, and types with a `Conversion` to `T`.
- `from` threads one owned pointer through `<list>_add` (`NativeList.build`).
  The public `add` copies the list, so ISL would duplicate it on every
  element: quadratic. `from` needs a `given Ctx` for an empty collection;
  otherwise the list takes its first element's context.

## Identifier user data

`isl_id_alloc`, `isl_id_get_user`, `isl_id_set_free_user` and
`isl_id_get_free_user` are replaced by `Id(name, user: Any)` and
`id.user: Option[Any]`, as ISL's C++ bindings replace them with `std::any`.
The user pointer holds a key into `UserData`; the free function is the
hand-written `UserDataRelease`, one upcall registered in the Native Image
metadata. `user` returns `None` unless that free function is installed, so a
pointer set by C code is never read as a key.

## Inventory baseline

The ISL 0.28 headers contain 2,868 `isl_*` function declarations. The new raw
layer maps 2,866 of them and reports the two by-value `isl_maybe_*`
structures it cannot yet represent. The previous renderer explicitly skipped
five symbols; three of those (`isl_ctx_parse_options`, `isl_mat_left_hermite`,
and `isl_args_parse`) are present in the new raw layer. The legacy extractor has
been removed.

## Owned and borrowed wrappers

A raw pointer does not encode ISL's ownership contract. ISL does: a
`__isl_give` result transfers a reference to the caller, while a `__isl_keep`
result is only a view owned elsewhere. Treating both the same either leaks
native objects or eventually frees an object that ISL still owns.

The public wrapper classes therefore share a small internal `NativeHandle`:

- an **owned** handle registers the corresponding `isl_*_free` function with a
  `java.lang.ref.Cleaner` (available on the JVM and Scala Native). The cleaner thread only queues the call; the next ScalaISL call
  runs it, because ISL objects may only be touched by the thread using their
  context;
- a **borrowed** handle does not register any cleanup action;
- contexts (`isl_ctx`) are never released: ISL frees a context only after every
  object referencing it, and cleaner actions run in no particular order;
- a `__isl_take` argument is copied when ISL provides a copy function, so a
  Scala method call does not unexpectedly consume its receiver or argument.

This distinction is intentionally internal—users see the same Scala wrapper
type. The public API deliberately does not implement `AutoCloseable` or promise
deterministic native-resource release. Cleaner execution depends on garbage
collection, can be delayed indefinitely, and is not guaranteed at exit.
This policy is intended for the project's short-lived, experimental workloads.
It is not a static borrow checker: a borrowed result must still not outlive the
native object from which it was obtained.
