package com.github.papychacal.isl

import scala.compiletime.testing.typeChecks

/** Types ISL declares usable as others (`struct __isl_subclass(super)`) convert implicitly to them. */
class ConversionSuite extends IslSuite:
  islTest("a parameter accepts a subtype: a set where a union set is expected") {
    val union = UnionSet("{ A[i] : 0 <= i < 10; B[j] : 0 <= j < 3 }")
    val set = Set("{ A[i] : 5 <= i < 20 }")
    assert(union.intersect(set).isEqual(UnionSet("{ A[i] : 5 <= i < 10 }")))
    // The argument is converted from a copy, so it remains usable.
    assertEquals(set.countVal.numSi, 15L)
  }

  islTest("conversions chain through intermediate types: a point is usable as a union set") {
    val point: Point = Set("{ A[i] : i = 4 }").samplePoint
    val union = UnionSet("{ A[i] : 0 <= i < 10 }")
    assert(union.intersect(point).isEqual(UnionSet("{ A[4] }")))
    val asUnion: UnionSet = point
    assert(asUnion.isSubset(union))
  }

  islTest("a basic map is usable as a union map") {
    val union = UnionMap("{ A[i] -> B[i] : 0 <= i < 4 }")
    val extra = BasicMap("{ C[i] -> D[i + 1] : 0 <= i < 2 }")
    assertEquals(union.union(extra).toString, "{ A[i] -> B[i] : 0 <= i <= 3; C[i] -> D[1 + i] : 0 <= i <= 1 }")
  }

  islTest("an affine expression is usable as each of its seven supertypes") {
    val aff = Aff("{ [i] -> [(i + 1)] }")
    val pieces = PwAff("{ [i] -> [(2i)] }")
    assert(pieces.add(aff).isEqual(PwAff("{ [i] -> [(3i + 1)] }")))
    val multi: MultiAff = aff
    val pwMulti: PwMultiAff = aff
    val multiPw: MultiPwAff = aff
    val unionPw: UnionPwAff = aff
    val unionPwMulti: UnionPwMultiAff = aff
    val multiUnionPw: MultiUnionPwAff = aff
    assertEquals(multi.toString, "{ [i] -> [(1 + i)] }")
    assert(pwMulti.isEqual(PwMultiAff("{ [i] -> [(1 + i)] }")))
    assert(multiPw.isEqual(MultiPwAff("{ [i] -> [(1 + i)] }")))
    assert(unionPw.plainIsEqual(UnionPwAff("{ [i] -> [(1 + i)] }")))
    assert(unionPwMulti.plainIsEqual(UnionPwMultiAff("{ [i] -> [(1 + i)] }")))
    assert(multiUnionPw.plainIsEqual(MultiUnionPwAff("[{ [i] -> [(1 + i)] }]")))
  }

  islTest("conversions go from subtype to supertype only") {
    assert(typeChecks("(set: Set) => (set: UnionSet)"))
    assert(!typeChecks("(union: UnionSet) => (union: Set)"))
    assert(!typeChecks("(map: Map) => (map: UnionSet)"))
  }

  islTest("a supertype's constructor accepts each of its subtypes") {
    val point = Set("{ A[i] : i = 2 }").samplePoint
    // UnionSet has a native constructor from each of Point, BasicSet and Set: the exact one applies.
    assert(UnionSet(point).isEqual(UnionSet("{ A[2] }")))
    // PwMultiAff has native constructors from MultiAff and PwAff, both accepting an Aff through a conversion.
    // The generated exact constructor resolves the call.
    val aff = Aff("{ [i] -> [(i + 1)] }")
    assert(PwMultiAff(aff).isEqual(PwMultiAff("{ [i] -> [(1 + i)] }")))
    assert(UnionPwMultiAff(PwAff("{ [i] -> [(2i)] }")).plainIsEqual(UnionPwMultiAff("{ [i] -> [(2i)] }")))
  }

  islTest("results and receivers keep their exact types") {
    val set = Set("{ A[i] : 0 <= i < 3 }")
    val intersected = set.intersect(Set("{ A[i] : i >= 1 }"))
    // A set operation on sets still returns a Set, not a UnionSet.
    assert(typeChecks("(a: Set, b: Set) => { val c: Set = a.intersect(b); c }"))
    assertEquals(intersected.countVal.numSi, 2L)
  }

  islTest("a subtype offers its supertypes' methods, converting itself first") {
    val point = Set("{ A[i] : i = 4 }").samplePoint
    val union = UnionSet("{ A[i] : 0 <= i < 3; B[j] : 0 <= j < 2 }")
    // `union` is a method of UnionSet; Point has no method of its own by that name.
    val widened: UnionSet = point.union(union)
    assert(widened.isEqual(UnionSet("{ A[i] : 0 <= i < 3 or i = 4; B[j] : 0 <= j < 2 }")))
    assert(Set("{ A[i] : 0 <= i < 10 }").intersect(union).isEqual(UnionSet("{ A[i] : 0 <= i < 3 }")))
    // Methods taking callbacks are forwarded too: foreachPoint is a method of Set.
    val points = scala.collection.mutable.ListBuffer.empty[String]
    BasicSet("{ A[i] : 0 <= i < 3 }").foreachPoint(p => points += p.toString)
    assertEquals(points.toList.sorted, List("{ A[0] }", "{ A[1] }", "{ A[2] }"))
  }

  islTest("the narrowest applicable overload is chosen") {
    val point = Set("{ A[i] : i = 4 }").samplePoint
    // union(BasicSet): Set, union(Set): Set and union(UnionSet): UnionSet all accept a point: BasicSet is the narrowest.
    assert(typeChecks("(p: Point) => { val r: Set = p.union(p); r }"))
    assert(point.union(point).isEqual(Set("{ A[4] }")))
    // A set's own gist(Set) still wins over the forwarded gist(UnionSet).
    assert(typeChecks("(s: Set, p: Point) => { val r: Set = s.gist(p); r }"))
    // Two supertypes at the same distance with the same signature: the first declared one, MultiAff, provides it.
    assert(typeChecks("(a: Aff, s: Space) => { val r: MultiAff = a.insertDomain(s); r }"))
  }

  islTest("an argument converting to two unrelated parameter types is ambiguous: the caller picks the type") {
    val multi = MultiAff("{ [i] -> [(i)] }")
    val pieces = UnionPwAff("{ [i] -> [(2i)] }")
    // A UnionPwAff converts to UnionPwMultiAff and to MultiUnionPwAff; neither converts to the other.
    assert(!typeChecks("(ma: MultiAff, upa: UnionPwAff) => ma.add(upa)"))
    // The expected type picks the overload,
    val sum: UnionPwMultiAff = multi.add(pieces)
    assert(sum.plainIsEqual(UnionPwMultiAff("{ [i] -> [(3i)] }")))
    assert(typeChecks("(ma: MultiAff, upa: UnionPwAff) => { val r: MultiUnionPwAff = ma.add(upa); r }"))
    // and so does the argument's type.
    assert(typeChecks("(ma: MultiAff, upa: UnionPwAff) => ma.add(upa: UnionPwMultiAff)"))
    // When both alternatives return the same type, only the argument's type can pick.
    assert(!typeChecks("(a: Aff, b: Aff) => a.plainCmp(b)"))
    val aff = Aff("{ [i] -> [(i + 1)] }")
    assertEquals(aff.plainCmp(aff: PwAff), 0)
  }
