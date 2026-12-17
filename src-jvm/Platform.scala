package com.github.papychacal.isl.unsafe

import com.github.papychacal.isl.internal.NativePlatform
import java.lang.foreign.{Arena, FunctionDescriptor, Linker, MemorySegment, SymbolLookup}
import java.lang.foreign.ValueLayout.{ADDRESS, JAVA_INT}
import java.lang.invoke.{MethodHandle, MethodHandles}
import java.nio.file.{Files, Path, StandardCopyOption}

/** An untyped native address: `MemorySegment` on the JVM, `Ptr[Byte]` on Scala Native. */
type Ptr = MemorySegment

/** Address helpers with the same meaning on every platform. */
object Pointers:
  /** The null address. */
  val Null: Ptr = MemorySegment.NULL

  /** Whether `pointer` is `null` or the null address. */
  def isNull(pointer: Ptr): Boolean = pointer == null || pointer.address == 0L

  private[isl] def fromAddress(address: Long): Ptr = MemorySegment.ofAddress(address)

  private[isl] def address(pointer: Ptr): Long = if pointer == null then 0L else pointer.address

/**
 * Loads the bundled ISL library and links native calls through the FFM API.
 *
 * GraalVM Native Image supports the same calls once their function descriptors
 * are registered; the generated `reachability-metadata.json` does that.
 */
private[isl] object NativeLibrary:
  private val linker = Linker.nativeLinker()
  private val libraryName = System.mapLibraryName("isl")
  val cLong = linker.canonicalLayouts().get("long")
  private val resource = s"/native/${NativePlatform.current}/$libraryName"

  private lazy val extractedLibrary: Path =
    val input = Option(getClass.getResourceAsStream(resource)).getOrElse {
      throw UnsatisfiedLinkError(s"ScalaISL native library resource is missing: $resource")
    }
    val directory = Files.createTempDirectory("scalaisl-")
    val library = directory.resolve(libraryName)
    try Files.copy(input, library, StandardCopyOption.REPLACE_EXISTING)
    finally input.close()
    directory.toFile.deleteOnExit()
    library.toFile.deleteOnExit()
    library

  private lazy val library: SymbolLookup = SymbolLookup.libraryLookup(extractedLibrary, Arena.global())

  private lazy val freeHandle: MethodHandle =
    val descriptor = FunctionDescriptor.ofVoid(ADDRESS)
    // The Windows DLL must release strings using the same CRT that allocated them.
    if libraryName.endsWith(".dll") then downcall("scalaisl_free", descriptor)
    else
      val free = linker.defaultLookup().find("free").orElseThrow(() => UnsatisfiedLinkError("C library symbol not found: free"))
      linker.downcallHandle(free, descriptor)

  /** Link an ISL function. */
  def downcall(symbol: String, descriptor: FunctionDescriptor): MethodHandle =
    val address = library.find(symbol).orElseThrow(() => UnsatisfiedLinkError(s"ISL symbol not found: $symbol"))
    linker.downcallHandle(address, descriptor)

  /** Expose the public method `method` of `target` as a C function pointer that is never freed. */
  def upcall(target: AnyRef, method: String, descriptor: FunctionDescriptor): Ptr =
    val handle = MethodHandles.publicLookup()
      .findVirtual(target.getClass, method, descriptor.toMethodType)
      .bindTo(target)
    linker.upcallStub(handle, descriptor, Arena.global())

  /** FFM rejects `null`; ScalaISL accepts it as the null address. */
  inline def address(pointer: Ptr): MemorySegment = if pointer == null then MemorySegment.NULL else pointer

  /** A NUL-terminated copy of `value` in `arena`, or the null address for `null`. */
  def cString(arena: Arena, value: String): MemorySegment =
    if value == null then MemorySegment.NULL else arena.allocateFrom(value)

  /** Decode a borrowed C string. */
  def string(pointer: MemorySegment): String =
    if pointer.address == 0L then null else pointer.reinterpret(Long.MaxValue).getString(0)

  /** Decode a C string owned by the caller, then free it. */
  def takeString(pointer: MemorySegment): String =
    try string(pointer)
    finally if pointer.address != 0L then freeHandle.invokeExact(pointer): Unit

/** The free function ISL calls for an identifier carrying a Scala value; see `UserData`. */
private[isl] object UserDataRelease:
  def release(user: MemorySegment): Unit = com.github.papychacal.isl.UserData.release(user)

  lazy val pointer: Ptr = NativeLibrary.upcall(this, "release", FunctionDescriptor.ofVoid(ADDRESS))

/** The ISL error functions used by the runtime, linked independently of the generated layer. */
private[isl] object RuntimeLibrary:
  private lazy val lastError = NativeLibrary.downcall("isl_ctx_last_error", FunctionDescriptor.of(JAVA_INT, ADDRESS))
  private lazy val lastErrorMsg = NativeLibrary.downcall("isl_ctx_last_error_msg", FunctionDescriptor.of(ADDRESS, ADDRESS))
  private lazy val lastErrorFile = NativeLibrary.downcall("isl_ctx_last_error_file", FunctionDescriptor.of(ADDRESS, ADDRESS))
  private lazy val lastErrorLine = NativeLibrary.downcall("isl_ctx_last_error_line", FunctionDescriptor.of(JAVA_INT, ADDRESS))
  private lazy val resetError = NativeLibrary.downcall("isl_ctx_reset_error", FunctionDescriptor.ofVoid(ADDRESS))
  private lazy val setOnError =
    NativeLibrary.downcall("isl_options_set_on_error", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT))

  def isl_ctx_last_error(ctx: Ptr): Int = lastError.invokeExact(NativeLibrary.address(ctx)).asInstanceOf[Int]
  def isl_ctx_last_error_msg(ctx: Ptr): String =
    NativeLibrary.string(lastErrorMsg.invokeExact(NativeLibrary.address(ctx)).asInstanceOf[MemorySegment])
  def isl_ctx_last_error_file(ctx: Ptr): String =
    NativeLibrary.string(lastErrorFile.invokeExact(NativeLibrary.address(ctx)).asInstanceOf[MemorySegment])
  def isl_ctx_last_error_line(ctx: Ptr): Int = lastErrorLine.invokeExact(NativeLibrary.address(ctx)).asInstanceOf[Int]
  def isl_ctx_reset_error(ctx: Ptr): Unit = resetError.invokeExact(NativeLibrary.address(ctx)): Unit
  def isl_options_set_on_error(ctx: Ptr, value: Int): Int =
    setOnError.invokeExact(NativeLibrary.address(ctx), value).asInstanceOf[Int]
