package com.github.papychacal.isl

import java.lang.ref.Cleaner
import java.util.concurrent.{ConcurrentHashMap, ConcurrentLinkedQueue}
import java.util.concurrent.atomic.AtomicLong
import com.github.papychacal.isl.unsafe.{Pointers, Ptr, RuntimeLibrary}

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

  def allocateContext(nativeSymbol: String)(call: => Ptr): Ptr =
    val pointer = call
    if Pointers.isNull(pointer) then
      throw new IslError(
        IslErrorKind.MissingNativeDiagnostic,
        Some("ISL could not allocate a context"),
        None,
        None,
        nativeSymbol
      )
    val status = RuntimeLibrary.isl_options_set_on_error(pointer, OnErrorContinue)
    if status < 0 then throw takeError(pointer, "isl_options_set_on_error")
    RuntimeLibrary.isl_ctx_reset_error(pointer)
    pointer

  def contextPointer(nativeSymbol: String)(call: => Ptr): Ptr =
    val pointer = call
    if !Pointers.isNull(pointer) then pointer
    else
      throw new IslError(
        IslErrorKind.MissingNativeDiagnostic,
        Some("ISL object has no context"),
        None,
        None,
        nativeSymbol
      )

  def requiredPointer(context: Ptr, nativeSymbol: String)(call: => Ptr): Ptr =
    prepare(context)
    val pointer = completed(call)
    if !Pointers.isNull(pointer) then pointer
    else throw errorOrMissingDiagnostic(context, nativeSymbol)

  def optionalPointer(context: Ptr, nativeSymbol: String)(call: => Ptr): Option[Ptr] =
    prepare(context)
    val pointer = completed(call)
    if !Pointers.isNull(pointer) then Some(pointer)
    else if RuntimeLibrary.isl_ctx_last_error(context) == ErrorNone then None
    else throw takeError(context, nativeSymbol)

  def boolean(context: Ptr, nativeSymbol: String)(call: => Int): Boolean =
    prepare(context)
    decodeBoolean(completed(call), Some(context), nativeSymbol)

  def boolean(nativeSymbol: String)(call: => Int): Boolean =
    decodeBoolean(completed(call), None, nativeSymbol)

  def status(context: Ptr, nativeSymbol: String)(call: => Int): Unit =
    prepare(context)
    decodeStatus(completed(call), Some(context), nativeSymbol)

  def status(nativeSymbol: String)(call: => Int): Unit =
    decodeStatus(completed(call), None, nativeSymbol)

  def size(context: Ptr, nativeSymbol: String)(call: => Int): Int =
    prepare(context)
    decodeSize(completed(call), Some(context), nativeSymbol)

  def size(nativeSymbol: String)(call: => Int): Int =
    decodeSize(completed(call), None, nativeSymbol)

  def enumValue(context: Ptr, nativeSymbol: String, errorValue: Long)(call: => Int): Int =
    prepare(context)
    decodeEnum(completed(call), errorValue, Some(context), nativeSymbol)

  def enumValue(nativeSymbol: String, errorValue: Long)(call: => Int): Int =
    decodeEnum(completed(call), errorValue, None, nativeSymbol)

  private def decodeBoolean(value: Int, context: Option[Ptr], nativeSymbol: String): Boolean = value match
    case 0 => false
    case 1 => true
    case -1 => fail(context, nativeSymbol)
    case other => throw IllegalArgumentException(s"invalid isl_bool ABI value: $other")

  private def decodeStatus(value: Int, context: Option[Ptr], nativeSymbol: String): Unit = value match
    case 0 => ()
    case -1 => fail(context, nativeSymbol)
    case other => throw IllegalArgumentException(s"invalid isl_stat ABI value: $other")

  private def decodeSize(value: Int, context: Option[Ptr], nativeSymbol: String): Int =
    if value >= 0 then value
    else if value == -1 then fail(context, nativeSymbol)
    else throw IllegalArgumentException(s"invalid isl_size ABI value: $value")

  private def decodeEnum(value: Int, errorValue: Long, context: Option[Ptr], nativeSymbol: String): Int =
    if value == errorValue then fail(context, nativeSymbol) else value

  private def fail(context: Option[Ptr], nativeSymbol: String): Nothing =
    throw context.fold(
      new IslError(IslErrorKind.MissingNativeDiagnostic, None, None, None, nativeSymbol)
    )(errorOrMissingDiagnostic(_, nativeSymbol))

  /** A failure raised inside a callback takes precedence over the result it caused. */
  private inline def completed[A](inline call: A): A =
    val result = call
    Callbacks.rethrowPending()
    result

  private def prepare(context: Ptr): Unit =
    // A fresh error state lets a null or sentinel result be classified reliably.
    if Pointers.isNull(context) then throw IllegalStateException("native object has no ISL context")
    NativeHandle.releaseUnreachable()
    RuntimeLibrary.isl_ctx_reset_error(context)

  private def errorOrMissingDiagnostic(context: Ptr, nativeSymbol: String): IslError =
    if RuntimeLibrary.isl_ctx_last_error(context) == ErrorNone then
      new IslError(IslErrorKind.MissingNativeDiagnostic, None, None, None, nativeSymbol)
    else takeError(context, nativeSymbol)

  private def takeError(context: Ptr, nativeSymbol: String): IslError =
    val library = RuntimeLibrary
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
private[isl] final class NativeHandle private (val pointer: Ptr)

private[isl] object NativeHandle:
  private[isl] val cleaner = Cleaner.create()

  /**
   * Releases of unreachable wrappers, run later by a thread using ISL.
   *
   * ISL objects may only be touched by the thread using their context: frees change
   * shared reference counts and the context's identifier table. The cleaner thread
   * therefore only queues releases, and ScalaISL is used from one thread at a time.
   */
  private val unreachable = ConcurrentLinkedQueue[Runnable]()

  /** Arrange best-effort release once the wrapper becomes unreachable. */
  def owned(pointer: Ptr, release: Ptr => Unit): NativeHandle =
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
  def borrowed(pointer: Ptr): NativeHandle = NativeHandle(pointer)

/** Result of installing a persistent callback; keep it reachable while the callback is active. */
final class CallbackRegistration[+A] private[isl] (
    val value: A,
    private val retained: List[AnyRef]
)

private[isl] object CallbackRegistration:
  def apply[A](value: A, retained: List[AnyRef]): CallbackRegistration[A] =
    new CallbackRegistration(value, retained)

/**
 * Routes native callbacks to Scala functions through ISL's `void *user` argument.
 *
 * Native code calls one fixed trampoline per callback signature; the user pointer
 * it receives is a registry key, never a real address. Scala Native requires this
 * because its C function pointers cannot capture state, and GraalVM Native Image
 * then needs only one upcall per signature.
 *
 * An exception thrown by a Scala callback must not unwind through C frames. The
 * trampoline records it and returns ISL's error value; the native call then
 * rethrows it on the calling thread.
 */
private[isl] object Callbacks:
  private val functions = ConcurrentHashMap[java.lang.Long, AnyRef]()
  private val nextKey = AtomicLong(1L)
  private val pending = ThreadLocal[Throwable]()

  /** Keeps a persistent callback registered while this object is reachable. */
  final class Persistent private[Callbacks] (val user: Ptr)

  private def register(function: AnyRef): Long =
    val key = nextKey.getAndIncrement()
    functions.put(key, function)
    key

  /** Run `call` with `function` reachable through the user pointer passed to it. */
  def scoped[A](function: AnyRef)(call: Ptr => A): A =
    val key = register(function)
    try
      val result = call(Pointers.fromAddress(key))
      rethrowPending()
      result
    finally functions.remove(key)

  /** Register `function` until the returned handle becomes unreachable. */
  def persistent(function: AnyRef): Persistent =
    val key = register(function)
    val handle = Persistent(Pointers.fromAddress(key))
    NativeHandle.cleaner.register(handle, () => { functions.remove(key); () })
    handle

  /** The function registered under `user`; called by trampolines. */
  def lookup[F](user: Ptr): F =
    val function = functions.get(Pointers.address(user))
    if function == null then
      throw IllegalStateException("ISL invoked a callback whose registration is no longer reachable")
    function.asInstanceOf[F]

  /** Evaluate a callback body, turning a Scala exception into `errorValue`; called by trampolines. */
  def guard[R](errorValue: R)(body: => R): R =
    try body
    catch
      case failure: Throwable =>
        record(failure)
        errorValue

  private def record(failure: Throwable): Unit =
    val previous = pending.get()
    if previous == null then pending.set(failure)
    else if previous ne failure then previous.addSuppressed(failure)

  /** Rethrow, once, an exception recorded by a callback on this thread. */
  def rethrowPending(): Unit =
    val failure = pending.get()
    if failure != null then
      pending.remove()
      throw failure

/**
 * Evidence that a value of type `A` can be stored in an ISL list of `T`: it is a `T`, or converts to one.
 *
 * With it, a `List[Aff]` is accepted where a `PwAffList` is expected.
 */
final class ListElement[-A, T] private[isl] (private[isl] val convert: A => T)

object ListElement extends ListElementConversions:
  /** A `T`, or one of its subclasses, is stored as is. */
  given exact[T]: ListElement[T, T] = ListElement[T, T](value => value)

/** Lower priority than [[ListElement.exact]]: an empty `Nil` has many conversions to `T` but needs none. */
trait ListElementConversions:
  given converted[A, T](using conversion: Conversion[A, T]): ListElement[A, T] = ListElement(conversion)

private[isl] object NativeList:
  /**
   * Build an ISL list from Scala values and return its owned pointer.
   *
   * The pointer is threaded through `add`, which takes it, so ISL never duplicates the list:
   * linear time. Adding through the public `add` copies the list first, which makes ISL
   * duplicate it on every element. The list takes the context of its first element; an empty
   * one takes `emptyContext`.
   *
   * @param add takes the context, the list and an element; returns the list, or throws if ISL failed, having freed it
   */
  def build[A, T](
      values: IterableOnce[A],
      element: ListElement[A, T],
      emptyContext: Ptr,
      contextOf: T => Ptr,
      alloc: (Ptr, Int) => Ptr,
      add: (Ptr, Ptr, T) => Ptr,
      free: Ptr => Unit
  ): Ptr =
    val capacity = values.knownSize
    val iterator = values.iterator
    if !iterator.hasNext then alloc(emptyContext, 0)
    else
      var value = element.convert(iterator.next())
      val context = contextOf(value)
      var list = alloc(context, capacity max 1)
      var live = true
      try
        var more = true
        while more do
          live = false
          list = add(context, list, value)
          live = true
          more = iterator.hasNext
          if more then value = element.convert(iterator.next())
        list
      catch
        case failure: Throwable =>
          if live then free(list)
          throw failure

/**
 * Scala values attached to ISL identifiers, as ISL's C++ bindings attach a `std::any`.
 *
 * The identifier's user pointer holds a key into this registry. ISL calls a fixed free
 * function, [[unsafe.UserDataRelease]], when it frees the identifier; that function
 * drops the key. An identifier whose free function is another one carries no Scala value.
 */
private[isl] object UserData:
  private val values = ConcurrentHashMap[java.lang.Long, Some[Any]]()
  private val nextKey = AtomicLong(1L)

  /**
   * Attach `user` to the identifier made by `alloc`, which receives the key as user pointer.
   * `setFree` installs the free function and, like `alloc`, throws if ISL failed.
   */
  def attach(user: Any, alloc: Ptr => Ptr, setFree: (Ptr, Ptr) => Ptr): Ptr =
    val key = nextKey.getAndIncrement()
    values.put(key, Some(user))
    try setFree(alloc(Pointers.fromAddress(key)), unsafe.UserDataRelease.pointer)
    catch
      case failure: Throwable =>
        // Without the free function installed, ISL never releases the key.
        values.remove(key)
        throw failure

  /** The value attached to an identifier with free function `free` and user pointer `user`. */
  def get(free: Ptr, user: Ptr): Option[Any] =
    if Pointers.address(free) != Pointers.address(unsafe.UserDataRelease.pointer) then None
    else Option(values.get(Pointers.address(user))).flatten

  /** Called by ISL as it frees an identifier carrying a key. */
  def release(user: Ptr): Unit = values.remove(Pointers.address(user))
