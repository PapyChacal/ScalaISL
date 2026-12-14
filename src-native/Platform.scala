package com.github.papychacal.isl.unsafe

import scala.scalanative.libc.stdlib
import scala.scalanative.runtime.{fromRawPtr, toRawPtr, Intrinsics}
import scala.scalanative.unsafe.{extern, fromCString, toCString, CFuncPtr, CFuncPtr1, CInt, CString, Zone}

/** An untyped native address: `MemorySegment` on the JVM, `Ptr[Byte]` on Scala Native. */
type Ptr = scala.scalanative.unsafe.Ptr[Byte]

/** Address helpers with the same meaning on every platform. */
object Pointers:
  /** The null address. */
  val Null: Ptr = null

  /** Whether `pointer` is `null` or the null address. */
  def isNull(pointer: Ptr): Boolean = pointer == null

  private[isl] def fromAddress(address: Long): Ptr = fromRawPtr[Byte](Intrinsics.castLongToRawPtr(address))

  private[isl] def address(pointer: Ptr): Long =
    if pointer == null then 0L else Intrinsics.castRawPtrToLong(toRawPtr(pointer))

/**
 * Conversions used by the generated extern layer.
 *
 * ISL itself is compiled from the C sources under `scala-native/` in this jar
 * when the application is linked; no ISL installation is needed.
 */
private[isl] object NativeLibrary:
  /** A NUL-terminated copy of `value` in `zone`, or `null`. */
  def cString(value: String)(using zone: Zone): CString =
    if value == null then null else toCString(value)

  /** Decode a borrowed C string. */
  def string(pointer: CString): String = if pointer == null then null else fromCString(pointer)

  /** Decode a C string owned by the caller, then free it. */
  def takeString(pointer: CString): String =
    try string(pointer)
    finally if pointer != null then stdlib.free(pointer)

@extern
private object RuntimeExtern:
  def isl_ctx_last_error(ctx: Ptr): CInt = extern
  def isl_ctx_last_error_msg(ctx: Ptr): CString = extern
  def isl_ctx_last_error_file(ctx: Ptr): CString = extern
  def isl_ctx_last_error_line(ctx: Ptr): CInt = extern
  def isl_ctx_reset_error(ctx: Ptr): Unit = extern
  def isl_options_set_on_error(ctx: Ptr, value: CInt): CInt = extern

/** The free function ISL calls for an identifier carrying a Scala value; see `UserData`. */
private[isl] object UserDataRelease:
  val pointer: Ptr = CFuncPtr.toPtr(
    CFuncPtr1.fromScalaFunction[Ptr, Unit]((user: Ptr) => com.github.papychacal.isl.UserData.release(user))
  ).asInstanceOf[Ptr]

/** The ISL error functions used by the runtime, linked independently of the generated layer. */
private[isl] object RuntimeLibrary:
  def isl_ctx_last_error(ctx: Ptr): Int = RuntimeExtern.isl_ctx_last_error(ctx)
  def isl_ctx_last_error_msg(ctx: Ptr): String = NativeLibrary.string(RuntimeExtern.isl_ctx_last_error_msg(ctx))
  def isl_ctx_last_error_file(ctx: Ptr): String = NativeLibrary.string(RuntimeExtern.isl_ctx_last_error_file(ctx))
  def isl_ctx_last_error_line(ctx: Ptr): Int = RuntimeExtern.isl_ctx_last_error_line(ctx)
  def isl_ctx_reset_error(ctx: Ptr): Unit = RuntimeExtern.isl_ctx_reset_error(ctx)
  def isl_options_set_on_error(ctx: Ptr, value: Int): Int = RuntimeExtern.isl_options_set_on_error(ctx, value)
