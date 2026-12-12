package com.github.papychacal.isl

import com.github.papychacal.isl.unsafe.{Pointers, Ptr}

/** The callback registry and pointer helpers, without ISL. */
class RuntimeSuite extends IslSuite:
  private def registered(user: Ptr): Boolean =
    try
      Callbacks.lookup[AnyRef](user)
      true
    catch case _: IllegalStateException => false

  test("null and the null address are both null pointers") {
    assert(Pointers.isNull(null))
    assert(Pointers.isNull(Pointers.Null))
    assert(Pointers.isNull(Pointers.fromAddress(0L)))
    assert(!Pointers.isNull(Pointers.fromAddress(1L)))
    assertEquals(Pointers.address(null), 0L)
    assertEquals(Pointers.address(Pointers.Null), 0L)
  }

  test("addresses survive the round trip through a pointer") {
    for address <- Seq(1L, 42L, Int.MaxValue.toLong + 1, (1L << 47) - 1, Long.MaxValue) do
      assertEquals(Pointers.address(Pointers.fromAddress(address)), address)
  }

  test("guard returns the callback's value and records nothing") {
    assertEquals(Callbacks.guard(-1)(7), 7)
    Callbacks.rethrowPending()
  }

  test("guard turns an exception into the error value, rethrown once") {
    val failure = IllegalStateException("callback")
    assertEquals(Callbacks.guard(-1)(throw failure), -1)
    assert(intercept[IllegalStateException](Callbacks.rethrowPending()) eq failure)
    Callbacks.rethrowPending()
  }

  test("guard also records errors, such as failed test assertions") {
    val failure = AssertionError("inside a callback")
    assertEquals(Callbacks.guard[Ptr](Pointers.Null)(throw failure), Pointers.Null)
    assert(intercept[AssertionError](Callbacks.rethrowPending()) eq failure)
  }

  test("later failures are suppressed by the first, which is never suppressed by itself") {
    val first = RuntimeException("first")
    val second = RuntimeException("second")
    Callbacks.guard(())(throw first)
    Callbacks.guard(())(throw second)
    Callbacks.guard(())(throw first)
    val thrown = intercept[RuntimeException](Callbacks.rethrowPending())
    assert(thrown eq first)
    assertEquals(thrown.getSuppressed.toList, List[Throwable](second))
  }

  test("failures are recorded per thread") {
    val thread = Thread(() => Callbacks.guard(())(throw RuntimeException("other thread")))
    thread.start()
    thread.join()
    Callbacks.rethrowPending()
  }

  test("an unknown user pointer is reported as a failure, not a crash") {
    val result = Callbacks.guard(-1)(Callbacks.lookup[() => Int](Pointers.fromAddress(Long.MaxValue))())
    assertEquals(result, -1)
    intercept[IllegalStateException](Callbacks.rethrowPending())
  }

  test("a scoped registration is reachable during its call only") {
    var user: Ptr = Pointers.Null
    val result = Callbacks.scoped(() => 5) { pointer =>
      user = pointer
      Callbacks.lookup[() => Int](pointer)()
    }
    assertEquals(result, 5)
    assert(!Pointers.isNull(user), "the registry key must never be the null address")
    assert(!registered(user))
  }

  test("a scoped registration is removed when its call throws") {
    var user: Ptr = Pointers.Null
    intercept[ArithmeticException](Callbacks.scoped(() => 0) { pointer =>
      user = pointer
      throw ArithmeticException("native call failed")
    })
    assert(!registered(user))
  }

  test("a scoped call rethrows a callback failure even when the native call reports none") {
    // Native functions returning void have no error result to decode.
    val failure = RuntimeException("from callback")
    val thrown = intercept[RuntimeException](Callbacks.scoped(() => ())(_ => Callbacks.guard(())(throw failure)))
    assert(thrown eq failure)
  }

  test("nested scoped registrations have distinct user pointers") {
    Callbacks.scoped(() => 1) { outer =>
      Callbacks.scoped(() => 2) { inner =>
        assertNotEquals(Pointers.address(outer), Pointers.address(inner))
        assertEquals(Callbacks.lookup[() => Int](inner)(), 2)
      }
      assertEquals(Callbacks.lookup[() => Int](outer)(), 1)
    }
  }

  test("a persistent registration lasts while its handle is reachable") {
    val handle = Callbacks.persistent(() => 3)
    collectGarbage()
    assertEquals(Callbacks.lookup[() => Int](handle.user)(), 3)
  }

  test("a persistent registration is removed once its handle is unreachable") {
    def register(): Long = Pointers.address(Callbacks.persistent(() => 4).user)
    val user = Pointers.fromAddress(register())
    eventually(!registered(user))
  }
