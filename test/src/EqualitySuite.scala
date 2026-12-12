package com.github.papychacal.isl

/** Pins the current, intentionally conservative policy (docs: equality-and-hashing). */
class EqualitySuite extends IslSuite:
  islTest("isEqual is semantic equality") {
    val compact = Set("{ [i] : 0 <= i <= 2 }")
    val split = Set("{ [i] : 0 <= i <= 1; [i] : i = 2 }")
    assert(compact.isEqual(split))
    assert(!compact.isEqual(Set("{ [i] : 0 <= i <= 3 }")))
  }

  islTest("== is reference equality") {
    val first = Set("{ [i] : 0 <= i < 4 }")
    val second = Set("{ [i] : 0 <= i < 4 }")
    assert(first == first)
    assert(first != second)
  }
