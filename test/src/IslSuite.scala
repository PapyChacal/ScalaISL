package com.github.papychacal.isl

import munit.FunSuite

/** Base suite: each test body receives a fresh ISL context. */
abstract class IslSuite extends FunSuite:
  def islTest(name: String)(body: Ctx ?=> Any)(using munit.Location): Unit =
    test(name) {
      given Ctx = Ctx()
      body
    }

  /** Visit every point of `set` and return the projection computed by `f`. */
  def points[A](set: Set)(f: Point => A): List[A] =
    val visited = List.newBuilder[A]
    set.foreachPoint { point =>
      visited += f(point)
      IslStat.Ok
    }
    visited.result()

  def coordinate(point: Point, position: Int): Long =
    point.coordinateVal(DimType.IslDimSet, position).numSi

  def collectGarbage(): Unit =
    for _ <- 1 to 3 do
      System.gc()
      Thread.sleep(20)

  /**
   * Collect garbage until `condition` holds, running `step` after each collection.
   *
   * Collection is not deterministic, and Scala Native scans stacks conservatively,
   * so an unreachable object may survive a few collections.
   */
  def eventually(condition: => Boolean, step: => Unit = ())(using munit.Location): Unit =
    var attempts = 0
    while !condition && attempts < 100 do
      collectGarbage()
      step
      attempts += 1
    assert(condition, s"condition still false after $attempts collections")
