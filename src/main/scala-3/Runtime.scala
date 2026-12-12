package com.github.papychacal.isl

import java.lang.ref.Cleaner
import java.util.concurrent.ConcurrentLinkedQueue
import jnr.ffi.Pointer
import com.github.papychacal.isl.unsafe.RuntimeLibrary

/** Native `isl_bool`, retained for callbacks that need to report failure to C. */
enum IslBool(val nativeValue: Int):
  case Error extends IslBool(-1)
  case False extends IslBool(0)
  case True extends IslBool(1)

object IslBool:
  /** Decode the exact three-value C representation. */
  def fromNative(value: Int): IslBool = value match
    case -1 => Error
    case 0 => False
    case 1 => True
    case other => throw IllegalArgumentException(s"invalid isl_bool ABI value: $other")

/** Native `isl_stat`, retained for callbacks that need to report failure to C. */
enum IslStat(val nativeValue: Int):
  case Error extends IslStat(-1)
  case Ok extends IslStat(0)

object IslStat:
  /** Decode the exact two-value C representation. */
  def fromNative(value: Int): IslStat = value match
    case -1 => Error
    case 0 => Ok
    case other => throw IllegalArgumentException(s"invalid isl_stat ABI value: $other")

/** ISL's context error categories, plus the case where no diagnostic was recorded. */
enum IslErrorKind:
  case Abort, Allocation, Unknown, Internal, Invalid, Quota, Unsupported
  case MissingNativeDiagnostic

/** An error reported by ISL while evaluating a native call. */
final class IslError private[isl] (
    val kind: IslErrorKind,
    val nativeMessage: Option[String],
    val nativeFile: Option[String],
    val nativeLine: Option[Int],
    val nativeSymbol: String
) extends RuntimeException(IslError.message(kind, nativeMessage, nativeFile, nativeLine, nativeSymbol))

private object IslError:
  private def message(
      kind: IslErrorKind,
      nativeMessage: Option[String],
      nativeFile: Option[String],
      nativeLine: Option[Int],
      nativeSymbol: String
  ): String =
    val detail = nativeMessage.getOrElse("ISL reported failure without recording an error")
    val location = nativeFile.map(file => s" at $file${nativeLine.fold("")(line => s":$line")}").getOrElse("")
    s"$nativeSymbol failed ($kind): $detail$location"

/** Converts native failure conventions into the public Scala API. */
private[isl] object NativeCall:
  private val ErrorNone = 0
  private val OnErrorContinue = 1

  def allocateContext(nativeSymbol: String)(call: => Pointer): Pointer =
    val pointer = call
    if pointer == null then
      throw new IslError(
        IslErrorKind.MissingNativeDiagnostic,
        Some("ISL could not allocate a context"),
        None,
        None,
        nativeSymbol
      )
    val status = RuntimeLibrary.instance.isl_options_set_on_error(pointer, OnErrorContinue)
    if status < 0 then throw takeError(pointer, "isl_options_set_on_error")
    RuntimeLibrary.instance.isl_ctx_reset_error(pointer)
    pointer

  def contextPointer(nativeSymbol: String)(call: => Pointer): Pointer =
    val pointer = call
    if pointer != null then pointer
    else
      throw new IslError(
        IslErrorKind.MissingNativeDiagnostic,
        Some("ISL object has no context"),
        None,
        None,
        nativeSymbol
      )

  def requiredPointer(context: Pointer, nativeSymbol: String)(call: => Pointer): Pointer =
    prepare(context)
    val pointer = call
    if pointer != null then pointer
    else throw errorOrMissingDiagnostic(context, nativeSymbol)

  def optionalPointer(context: Pointer, nativeSymbol: String)(call: => Pointer): Option[Pointer] =
    prepare(context)
    val pointer = call
    if pointer != null then Some(pointer)
    else if RuntimeLibrary.instance.isl_ctx_last_error(context) == ErrorNone then None
    else throw takeError(context, nativeSymbol)

  def boolean(context: Pointer, nativeSymbol: String)(call: => Int): Boolean =
    prepare(context)
    decodeBoolean(call, Some(context), nativeSymbol)

  def boolean(nativeSymbol: String)(call: => Int): Boolean =
    decodeBoolean(call, None, nativeSymbol)

  def status(context: Pointer, nativeSymbol: String)(call: => Int): Unit =
    prepare(context)
    decodeStatus(call, Some(context), nativeSymbol)

  def status(nativeSymbol: String)(call: => Int): Unit =
    decodeStatus(call, None, nativeSymbol)

  def size(context: Pointer, nativeSymbol: String)(call: => Int): Int =
    prepare(context)
    decodeSize(call, Some(context), nativeSymbol)

  def size(nativeSymbol: String)(call: => Int): Int =
    decodeSize(call, None, nativeSymbol)

  def enumValue(context: Pointer, nativeSymbol: String, errorValue: Long)(call: => Int): Int =
    prepare(context)
    decodeEnum(call, errorValue, Some(context), nativeSymbol)

  def enumValue(nativeSymbol: String, errorValue: Long)(call: => Int): Int =
    decodeEnum(call, errorValue, None, nativeSymbol)

  private def decodeBoolean(value: Int, context: Option[Pointer], nativeSymbol: String): Boolean = value match
    case 0 => false
    case 1 => true
    case -1 => fail(context, nativeSymbol)
    case other => throw IllegalArgumentException(s"invalid isl_bool ABI value: $other")

  private def decodeStatus(value: Int, context: Option[Pointer], nativeSymbol: String): Unit = value match
    case 0 => ()
    case -1 => fail(context, nativeSymbol)
    case other => throw IllegalArgumentException(s"invalid isl_stat ABI value: $other")

  private def decodeSize(value: Int, context: Option[Pointer], nativeSymbol: String): Int =
    if value >= 0 then value
    else if value == -1 then fail(context, nativeSymbol)
    else throw IllegalArgumentException(s"invalid isl_size ABI value: $value")

  private def decodeEnum(value: Int, errorValue: Long, context: Option[Pointer], nativeSymbol: String): Int =
    if value == errorValue then fail(context, nativeSymbol) else value

  private def fail(context: Option[Pointer], nativeSymbol: String): Nothing =
    throw context.fold(
      new IslError(IslErrorKind.MissingNativeDiagnostic, None, None, None, nativeSymbol)
    )(errorOrMissingDiagnostic(_, nativeSymbol))

  private def prepare(context: Pointer): Unit =
    // A fresh error state lets a null or sentinel result be classified reliably.
    if context == null then throw IllegalStateException("native object has no ISL context")
    NativeHandle.releaseUnreachable()
    RuntimeLibrary.instance.isl_ctx_reset_error(context)

  private def errorOrMissingDiagnostic(context: Pointer, nativeSymbol: String): IslError =
    if RuntimeLibrary.instance.isl_ctx_last_error(context) == ErrorNone then
      new IslError(IslErrorKind.MissingNativeDiagnostic, None, None, None, nativeSymbol)
    else takeError(context, nativeSymbol)

  private def takeError(context: Pointer, nativeSymbol: String): IslError =
    val library = RuntimeLibrary.instance
    val code = library.isl_ctx_last_error(context)
    val message = Option(library.isl_ctx_last_error_msg(context))
    val file = Option(library.isl_ctx_last_error_file(context))
    val line = library.isl_ctx_last_error_line(context)
    library.isl_ctx_reset_error(context)
    new IslError(
      errorKind(code),
      message,
      file,
      Option.when(line >= 0)(line),
      nativeSymbol
    )

  private def errorKind(code: Int): IslErrorKind = code match
    case 1 => IslErrorKind.Abort
    case 2 => IslErrorKind.Allocation
    case 3 => IslErrorKind.Unknown
    case 4 => IslErrorKind.Internal
    case 5 => IslErrorKind.Invalid
    case 6 => IslErrorKind.Quota
    case 7 => IslErrorKind.Unsupported
    case _ => IslErrorKind.MissingNativeDiagnostic

/** Keeps a native pointer reachable for at least as long as its Scala wrapper. */
private[isl] final class NativeHandle private (val pointer: Pointer)

private[isl] object NativeHandle:
  private val cleaner = Cleaner.create()

  /**
   * Releases of unreachable wrappers, run later by a thread using ISL.
   *
   * ISL objects may only be touched by the thread using their context: frees change
   * shared reference counts and the context's identifier table. The cleaner thread
   * therefore only queues releases, and ScalaISL is used from one thread at a time.
   */
  private val unreachable = ConcurrentLinkedQueue[Runnable]()

  /** Arrange best-effort release once the wrapper becomes unreachable. */
  def owned(pointer: Pointer, release: Pointer => Unit): NativeHandle =
    val handle = NativeHandle(pointer)
    cleaner.register(handle, () => unreachable.add(() => release(pointer)))
    handle

  /** Run queued releases on the calling thread, which must be the one using ISL. */
  def releaseUnreachable(): Unit =
    var next = unreachable.poll()
    while next != null do
      next.run()
      next = unreachable.poll()

  /** Number of queued releases; for tests. */
  def pendingReleases: Int = unreachable.size

  /** Keep the pointer without taking responsibility for releasing it. */
  def borrowed(pointer: Pointer): NativeHandle = NativeHandle(pointer)

/** Result of installing a persistent callback; keep it reachable while the callback is active. */
final class CallbackRegistration[+A] private[isl] (
    val value: A,
    private val retained: List[AnyRef]
)

private[isl] object CallbackRegistration:
  def apply[A](value: A, retained: List[AnyRef]): CallbackRegistration[A] =
    new CallbackRegistration(value, retained)
