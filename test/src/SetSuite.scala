package com.github.papychacal.isl

class SetSuite extends IslSuite:
  islTest("foreachPoint visits every point of a box") {
    val box = BasicSet("{ [i, j] : 0 <= i <= 2 and 0 <= j <= 2 }").toSet
    val visited = points(box)(point => (coordinate(point, 0), coordinate(point, 1)))
    val expected = for i <- 0L to 2L; j <- 0L to 2L yield (i, j)
    assertEquals(visited.sorted, expected.toList)
  }

  islTest("predicates, sizes and counts") {
    val set = Set("{ [x, y] : 0 <= x < 4 and 0 <= y < 5 }")
    assert(set.isBounded)
    assert(!set.isEmpty)
    assert(Set("{ [i] : i > 0 and i < 0 }").isEmpty)
    assert(!Set("{ [i] : i >= 0 }").isBounded)
    assertEquals(set.dim(DimType.IslDimSet), 2)
    assertEquals(set.countVal.numSi, 20L)
  }

  islTest("set operations compute the expected points") {
    val left = Set("{ [i] : 0 <= i < 8 }")
    val right = Set("{ [i] : 4 <= i < 12 }")
    assertEquals(points(left.intersect(right))(coordinate(_, 0)).sorted, (4L until 8L).toList)
    assertEquals(left.union(right).coalesce.countVal.numSi, 12L)
    assert(left.union(right).coalesce.isEqual(Set("{ [i] : 0 <= i < 12 }")))
  }

  islTest("transformations preserve their inputs") {
    val base = Set("{ [i] : 0 <= i < 10 }")
    val restricted = base.intersect(Set("{ [i] : i <= 4 }"))
    val named = base.setTupleName("Index")
    assertEquals(restricted.countVal.numSi, 5L)
    assert(named.toString.contains("Index"), named.toString)
    assert(base.isEqual(Set("{ [i] : 0 <= i < 10 }")))
  }

  islTest("toString round-trips through the parser") {
    val set = Set("{ [i, j] : 0 <= i < j < 5 }")
    assert(Set(set.toString).isEqual(set))
  }

  islTest("maps apply to sets") {
    val shift = Map("{ [i] -> [i + 1] }")
    val image = Set("{ [i] : 0 <= i < 3 }").apply(shift)
    assert(image.isEqual(Set("{ [i] : 1 <= i < 4 }")))
  }
