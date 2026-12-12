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
    set.foreachPoint(
      (point, _) =>
        visited += f(point)
        IslStat.Ok,
      null
    )
    visited.result()

  def coordinate(point: Point, position: Int): Long =
    point.coordinateVal(DimType.IslDimSet, position).numSi
