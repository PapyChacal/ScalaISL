package com.github.papychacal.isl

import com.github.papychacal.isl.unsafe.Pointers

/** Values crossing the native boundary: pointers and C strings. */
class InteropSuite extends IslSuite:
  islTest("a null user pointer reaches ISL as the null address") {
    // FFM rejects a null MemorySegment; the raw layer maps it.
    assert(Pointers.isNull(Id("x", null).user))
    assert(Pointers.isNull(Id("x", Pointers.Null).user))
  }

  islTest("a user pointer is passed through unchanged") {
    assertEquals(Pointers.address(Id("x", Pointers.fromAddress(0x1234L)).user), 0x1234L)
  }

  islTest("a null string argument and a null string result are both null") {
    val anonymous = Id(null: String, Pointers.fromAddress(1L))
    assertEquals(anonymous.name, null)
  }

  islTest("strings round-trip as UTF-8, including the empty string") {
    for text <- Seq("", "S", "a b", "ϕ_é∀", "日本") do
      assertEquals(Id(text, null).name, text)
  }

  islTest("a borrowed string is not freed by reading it") {
    val id = Id("kept", null)
    for _ <- 1 to 1000 do assertEquals(id.name, "kept")
    assert(id.toString.contains("kept"), id.toString)
  }

  islTest("an owned string is decoded before it is freed") {
    val set = Set("{ [i] : 0 <= i < 3 }")
    val first = set.toString
    for _ <- 1 to 1000 do assertEquals(set.toString, first)
    assert(Set(first).isEqual(set))
  }
