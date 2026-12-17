package com.github.papychacal.isl.bindgen

import java.nio.file.{Files, Paths}

object Checks:
  def main(args: Array[String]): Unit =
    val root = Paths.get(args(0)).toAbsolutePath.normalize
    val fixtures = root.resolve("bindgen/fixtures")
    val model = ClangExtractor(Seq(fixtures), root).extractHeader(fixtures.resolve("api.h"))

    assert(model.enums.exists(e => e.name == "isl_fixture_mode" && e.values.map(_.value).contains(2)))
    val constructor = model.functions.find(_.name == "isl_fixture_read_from_str").get
    assert(constructor.constructor)
    assert(constructor.resultOwnership.contains(Ownership.Give))
    assert(constructor.parameters.head.ownership.contains(Ownership.Keep))
    assert(model.typedefs.exists(t => t.name == "isl_fixture_callback" && t.underlying.isCallback))

    val aliases = IslManual.aliases(fixtures.resolve("user.pod"))
    // A statement may wrap across lines.
    assert(aliases.get("isl_shape_get_radius").contains("isl_shape_round_get_radius"), aliases)
    val enriched = SourceDocumentation.enrich(model, root, fixtures, Seq(fixtures)).model.copy(aliases = aliases)
    assert(enriched.functions.find(_.name == "isl_fixture_coalesce").flatMap(_.comment)
      .exists(_.contains("comment deliberately lives only")))

    val rendered = ScalaRenderer.render(enriched)
    val combined = rendered.files.map(_.contents).mkString("\n")
    assert(combined.contains("Construct a fixture from a textual description."))
    assert(combined.contains("object Trampolines"))
    assert(combined.contains("CFuncPtr2.fromScalaFunction"))
    assert(combined.contains("NativeLibrary.upcall(this"))
    assert(combined.contains("Callbacks.scoped("))
    assert(combined.contains("Callbacks.persistent("))
    assert(combined.contains("@extern"))
    assert(!combined.contains("@link"), "ISL is compiled from bundled sources, never linked with -lisl")
    assert(!combined.contains("jnr."))
    assert(combined.contains("final class Fixture"))
    val emptyClass = "final class Empty private[isl] (private[isl] val handle: NativeHandle)"
    assert(combined.contains(emptyClass))
    assert(!combined.contains(emptyClass + ":"))
    assert(combined.contains("CallbackRegistration[Fixture]"))
    assert(combined.contains("callback: (Fixture) => Unit"))
    // Status and Boolean callbacks report failure by throwing: no IslStat or IslBool in the API.
    assert(!combined.contains("IslStat") && !combined.contains("IslBool"))
    val api = rendered.files.find(_.name.endsWith("api.scala")).get.contents
    assert(!api.contains("user: Ptr"))
    assert(combined.contains("NativeCall.requiredPointer"))
    assert(combined.contains("isl_fixture_get_ctx(handle.pointer)"))
    assert(combined.contains("isl_fixture_free(pointer)"))
    assert(combined.contains("def apply(): Ctx = Ctx.owned"))
    assert(!combined.contains("isl_ctx_free(pointer)"))
    assert(combined.contains("def apply(text: String)(using ctx: Ctx): Fixture"))
    assert(combined.contains("def apply()(using ctx: Ctx): Fixture"))
    assert(combined.contains("def getValue: Int"))
    assert(combined.contains("override def toString: String"))
    assert(combined.contains("def hash: Int"))
    // ISL hashes are not Scala hash codes: only lists override hashCode, to keep identity.
    assert(!combined.contains("override def hashCode: Int = native"))
    assert(combined.contains("def copy: Fixture"))
    assert(combined.contains("def value: Int"))
    assert(!combined.contains("def value(): Int"))
    assert(combined.contains("def isValid: Boolean = NativeCall.boolean"))
    assert(combined.contains("def check: Unit = NativeCall.status"))
    assert(combined.contains("def size: Int = NativeCall.size"))
    assert(combined.contains("def kind: FixtureKind = FixtureKind.fromNative(NativeCall.enumValue"))
    assert(!combined.contains("IslFixtureKindError"))
    assert(combined.contains("case First extends FixtureKind(0)"))
    assert(combined.contains("case Round extends FixtureShapeType(0)"))
    assert(combined.contains("case 1 => Square"))
    // A value equal to an earlier one is an alias, typed as its target so patterns stay exhaustive.
    assert(combined.contains("  val Default: First.type = First"))
    assert(!combined.contains("case Default extends"))
    assert(!combined.contains("case 0 => Default"))
    assert(!rendered.diagnostics.exists(_.startsWith("enum value")), rendered.diagnostics.mkString("\n"))
    assert(rendered.diagnostics.exists(_.contains("kept get prefix for isl_fixture_get_value")))
    assert(!combined.contains("handle.context"))
    assert(!combined.contains("Option(native.ISLLibrary"))
    assert(combined.contains("NativeLibrary.downcall(\"isl_fixture_read_from_str\""))
    val metadata = rendered.files.find(_.name.endsWith("reachability-metadata.json")).get.contents
    assert(combined.contains("FunctionDescriptor.of(NativeLibrary.cLong, ADDRESS, NativeLibrary.cLong, JAVA_LONG)"))
    assert(combined.contains("isl_fixture_shift(fixture: Ptr, offset: Int, count: Long): Int = extern"))
    assert(combined.contains("Integer.toUnsignedLong("))
    assert(metadata.contains(""""returnType": "jint", "parameterTypes": ["void*", "jint", "jlong"]"""))
    assert(metadata.contains(""""returnType": "jlong", "parameterTypes": ["void*", "jlong", "jlong"]"""))
    assert(metadata.contains("\"upcalls\""))
    assert(metadata.contains("{ \"glob\": \"native/*/*\" }"))
    assert(!combined.contains("NativeLibraryResource"))
    assert(!combined.contains("cleaner.register"))
    assert(!combined.contains("opaque type IslSize"))
    assert(!combined.contains("AutoCloseable"))
    assert(!combined.contains("def close(): Unit"))
    assert(!combined.contains("Result ownership:"))
    assert(!combined.contains("Parameter `fixture` ownership:"))
    assert(!combined.contains("Implementation:"))
    assert(!combined.contains("Declaration:"))
    assert(!rendered.diagnostics.exists(d => d.startsWith("unsupported raw declaration") && !d.contains("isl_fixture_set_char")))

    checkCornerCases(model, rendered, api, metadata)
    checkHierarchy(model, rendered, api)
    checkConversions(model, rendered, api)
    checkLists(api)
    checkUserData(rendered, api, metadata)

    val formatted = ScaladocFormatter.format(Seq("first paragraph\n\ncode */ fragment"))
    assert(formatted.contains("first paragraph"))
    assert(formatted.contains("*&#47;"))
    println("bindgen fixture checks passed")

  /** The isl_fixture_list fixture: lists are IndexedSeqs, built from and converted from Scala collections. */
  private def checkLists(api: String): Unit =
    val classStart = api.indexOf("into final class FixtureList")
    assert(classStart >= 0, "a list class is `into` and extends IndexedSeq")
    val listClass = api.substring(classStart, api.indexOf("\nobject FixtureList", classStart))
    assert(listClass.startsWith(
      "into final class FixtureList private[isl] (private[isl] val handle: NativeHandle) extends IndexedSeq[Fixture]:"))
    // ISL's size is the length; foreach, map and every give way to the IndexedSeq methods.
    assert(definition(listClass, "  def length: Int").contains("isl_fixture_list_size"))
    Seq("  def size", "  def foreach(", "  def map(", "  def every(").foreach(member => assert(!listClass.contains(member), member))
    assert(listClass.contains("  override def reverse: FixtureList"))
    assert(listClass.contains("  def union: Fixture"))
    val apply = definition(listClass, "  def apply(index: Int): Fixture")
    assert(apply.contains("IndexOutOfBoundsException") && apply.contains("at(index)"))
    assert(listClass.contains("override def equals(that: Any): Boolean"))
    assert(listClass.contains("override def hashCode: Int = System.identityHashCode(this)"))

    val companion = api.substring(api.indexOf("\nobject FixtureList"))
    val from = definition(companion,
      "  def from[A](values: IterableOnce[A])(using context: Ctx, element: ListElement[A, Fixture]): FixtureList")
    Seq("NativeList.build[A, Fixture]", "isl_fixture_get_ctx(value.handle.pointer)", "isl_fixture_list_alloc(context, capacity)",
      "isl_fixture_list_add(list, native.ISLLibrary0.isl_fixture_copy(value.handle.pointer))", "isl_fixture_list_free(pointer)")
      .foreach(part => assert(from.contains(part), part))
    assert(companion.contains("  def apply[A](values: IterableOnce[A])(using Ctx, ListElement[A, Fixture]): FixtureList = from(values)"))
    assert(companion.contains("  given [A](using Ctx, ListElement[A, Fixture]): Conversion[IterableOnce[A], FixtureList] = from(_)"))

    // Only isl_*_list types are lists, and only with every list function; others stay ordinary classes.
    for (className, cName) <- Seq("Bag" -> "isl_bag", "LayerList" -> "isl_layer_list") do
      val start = api.indexOf(s"final class $className private[isl] (private[isl] val handle: NativeHandle):")
      assert(start >= 0 && !api.contains(s"into final class $className"), className)
      val body = api.substring(start, api.indexOf(s"\nobject $className", start))
      assert(definition(body, "  def size: Int").contains(s"${cName}_size"), className)
      assert(!body.contains("def length"), className)

  /** The isl_id fixture: the user pointer carries a Scala value, as in ISL's C++ bindings. */
  private def checkUserData(rendered: RenderingResult, api: String, metadata: String): Unit =
    val getter = definition(api, "  def user: Option[Any] =")
    assert(getter.contains("UserData.get(") && getter.contains("isl_id_get_free_user(handle.pointer)") &&
      getter.contains("isl_id_get_user(handle.pointer)"))
    val constructor = definition(api, "  def apply(name: String, user: Any)(using ctx: Ctx): Id = Id.owned(UserData.attach(user,")
    assert(constructor.contains("isl_id_alloc(ctx.handle.pointer, name, key)"))
    assert(constructor.contains("isl_id_set_free_user(id, free)"))
    // The raw pointer and the free function stay out of the API, and are not reported as unsupported.
    assert(!api.contains("user: Ptr") && !api.contains("def user: Ptr") && !api.contains("islIdAlloc"))
    assert(!rendered.diagnostics.exists(_.contains("isl_id_")))
    // Native Image must know the free function: an upcall `void (*)(void *)` to `UserDataRelease.release`.
    assert(metadata.contains("\"type\": \"com.github.papychacal.isl.unsafe.UserDataRelease$\""))
    assert(metadata.contains("""{ "name": "release", "parameterTypes": ["java.lang.foreign.MemorySegment"] }"""))
    assert(metadata.contains("""{ "returnType": "void", "parameterTypes": ["void*"] }"""))

  /** The text of the generated definition starting with `signature`, up to the next member. */
  private def definition(source: String, signature: String): String =
    val start = source.indexOf(signature)
    assert(start >= 0, s"missing generated definition: $signature")
    val ends = Seq("\n  /**", "\n  private var ", "\n  def ", "\n  val ", "\n  lazy val ", "\nobject ")
      .map(source.indexOf(_, start + 1)).filter(_ >= 0)
    source.substring(start, (ends :+ source.length).min)

  /** The isl_shape fixture: a two-level hierarchy shaped like isl_ast_expr and isl_ast_expr_op. */
  private def checkHierarchy(model: IslModel, rendered: RenderingResult, api: String): Unit =
    // The annotation names its superclass; the discriminator's enum names the subclasses.
    val families = model.subclassFamilies.map(f => (f.base, f.root, f.discriminator.name, f.subclasses)).toSet
    assert(families == Set(
      ("isl_shape", "isl_shape", "isl_shape_get_type", Vector("isl_shape_round" -> 0L, "isl_shape_poly" -> 1L)),
      ("isl_shape_poly", "isl_shape", "isl_shape_poly_get_type", Vector("isl_shape_poly_triangle" -> 3L, "isl_shape_poly_square" -> 4L))
    ), families)

    // Base classes are sealed and abstract, leaves final; every subclass shares the root's handle.
    assert(api.contains("sealed abstract class Shape private[isl] (private[isl] val handle: NativeHandle)"))
    assert(api.contains("final class ShapeRound private[isl] (nativeHandle: NativeHandle) extends Shape(nativeHandle)"))
    assert(api.contains("sealed abstract class ShapePoly private[isl] (nativeHandle: NativeHandle) extends Shape(nativeHandle)"))
    assert(api.contains("final class ShapePolyTriangle private[isl] (nativeHandle: NativeHandle) extends ShapePoly(nativeHandle)"))

    // Wrapping reads the discriminator once per level; subclass wrappers narrow the root's.
    val dispatch = definition(api, "  private[isl] def subclass(pointer: Ptr, handle: NativeHandle): Shape =")
    assert(dispatch.contains("isl_shape_get_type(pointer) match"), dispatch)
    assert(dispatch.contains("case 0 => new ShapeRound(handle)"), dispatch)
    assert(dispatch.contains("case 1 => ShapePoly.subclass(pointer, handle)"), dispatch)
    assert(api.contains("case 3 => new ShapePolyTriangle(handle)"))
    assert(api.contains("private[isl] def owned(pointer: Ptr): Shape = subclass(pointer, NativeHandle.owned(pointer,"))
    assert(api.contains("private[isl] def owned(pointer: Ptr): ShapeRound = narrow(Shape.owned(pointer))"))

    // A function belongs to the most specific class prefixing its name.
    def classBody(declaration: String) =
      val start = api.indexOf(declaration)
      assert(start >= 0, s"missing class: $declaration")
      api.substring(start, api.indexOf("\nobject ", start))
    assert(classBody("final class ShapeRound ").contains("def radius: Int"))
    assert(classBody("sealed abstract class ShapePoly ").contains("def nSide: Int"))
    assert(!classBody("sealed abstract class Shape ").contains("def nSide"))
    // A nested discriminator is named after its class, so it does not override the root's `type`.
    assert(api.contains("def `type`: ShapeType"))
    assert(api.contains("def polyType: ShapePolyType"))
    // Alternative names from the manual are omitted when their target moved to a subclass.
    assert(!api.contains("isl_shape_get_radius(") && !api.contains("isl_shape_get_poly_n_side("))
    assert(rendered.diagnostics.exists(_.startsWith("omitted isl_shape_get_radius: ISL's manual calls it an alternative name")))
    // Two distinct functions with one Scala name: the subclass method keeps its get prefix, neither overrides.
    assert(api.contains("def area: Int") && api.contains("def getArea: Int"))
    assert(!api.contains("override def area"))
    // A subclass constructor returns its subclass.
    assert(api.contains("def apply(radius: Int)(using ctx: Ctx): ShapeRound = ShapeRound.owned("))

  /** isl_piece is usable as isl_part, and isl_part as isl_fixture, like isl_point, isl_basic_set and isl_set. */
  private def checkConversions(model: IslModel, rendered: RenderingResult, api: String): Unit =
    // Supertypes keep their declaration order: it breaks ties between forwarded methods.
    assert(model.supertypes == Map("isl_piece" -> Vector("isl_part"), "isl_part" -> Vector("isl_fixture", "isl_layer")),
      model.supertypes)
    assert(model.supertypePaths("isl_piece") == Vector("isl_part" -> Vector("isl_part"),
      "isl_fixture" -> Vector("isl_part", "isl_fixture"), "isl_layer" -> Vector("isl_part", "isl_layer")))

    // One native conversion per direct pair, in either of ISL's forms; a __isl_take argument is copied.
    assert(api.contains("private[isl] def convert(value: Part): Fixture =\n    Fixture.owned(NativeCall.requiredPointer(" +
      "native.ISLLibrary0.isl_part_get_ctx(value.handle.pointer), \"isl_fixture_from_part\")(" +
      "native.ISLLibrary0.isl_fixture_from_part(native.ISLLibrary0.isl_part_copy(value.handle.pointer))))"))
    assert(api.contains("private[isl] def convert(value: Piece): Part =\n    Part.owned(NativeCall.requiredPointer(" +
      "native.ISLLibrary0.isl_piece_get_ctx(value.handle.pointer), \"isl_piece_to_part\")"))
    // Every supertype's companion converts from each subtype, chaining through intermediate types.
    // Anonymous, so their names never clash with native constructors such as `fromAff`.
    assert(api.contains("given Conversion[Part, Fixture] = value => Fixture.convert(value)"))
    assert(api.contains("given Conversion[Piece, Fixture] = value => Fixture.convert(Part.convert(value))"))
    assert(api.contains("given Conversion[Piece, Part] = value => Part.convert(value)"))
    assert(api.contains("given Conversion[Piece, Layer] = value => Layer.convert(Part.convert(value))"))

    // An `into` class accepts its subtypes wherever it is expected; signatures keep their plain types.
    assert(api.contains("import scala.Conversion.into"))
    assert(api.contains("into final class Fixture private[isl]"))
    assert(api.contains("into final class Part private[isl]"))
    assert(api.contains("into final class Layer private[isl]"))
    assert(api.contains("final class Piece private[isl]") && !api.contains("into final class Piece"))

    // Every narrower type has an exact constructor: the native one, or a generated conversion.
    assert(api.contains("def apply(part: Part): Fixture"))
    assert(api.contains("def apply(value: Piece): Fixture = summon[Conversion[Piece, Fixture]](value)"))
    assert(api.contains("def apply(value: Piece): Layer = summon[Conversion[Piece, Layer]](value)"))
    assert(!api.contains("def apply(value: Part):"))

    // A subtype offers its supertypes' methods, converting itself first.
    def classBody(declaration: String) =
      val start = api.indexOf(declaration)
      assert(start >= 0, s"missing class: $declaration")
      api.substring(start, api.indexOf("\nobject ", start))
    val part = classBody("into final class Part ")
    val piece = classBody("final class Piece ")
    assert(part.contains("def union(fixture2: Fixture): Fixture = summon[Conversion[Part, Fixture]](this).union(fixture2)"), part)
    assert(piece.contains("def union(fixture2: Fixture): Fixture = summon[Conversion[Piece, Fixture]](this).union(fixture2)"), piece)
    assert(piece.contains("def thickness: Int = summon[Conversion[Piece, Layer]](this).thickness"), piece)
    assert(piece.contains("Converts this value to a [[Layer]] first."), piece)
    // The same signature on two supertypes: the nearest, then the first declared, wins; ISL's C++ rule.
    assert(part.contains("def normalize: Fixture = summon[Conversion[Part, Fixture]](this).normalize"), part)
    assert(piece.contains("def normalize: Fixture = summon[Conversion[Piece, Fixture]](this).normalize"), piece)
    assert(!part.contains("def normalize: Layer") && !piece.contains("def normalize: Layer"))
    // A class's own method takes precedence, and is the nearest for its subtypes.
    assert(part.contains("def simplify: Part = Part.owned(") && !part.contains("def simplify: Fixture"), part)
    assert(piece.contains("def simplify: Part = summon[Conversion[Piece, Part]](this).simplify"), piece)
    assert(!piece.contains("def simplify: Fixture"), piece)
    // Forwarding never reaches across a missing conversion: nothing converts to a piece.
    assert(!api.contains("Conversion[Fixture, "), "a fixture converts to nothing")

  private def checkCornerCases(model: IslModel, rendered: RenderingResult, api: String, metadata: String): Unit =
    def file(name: String) = rendered.files.find(_.name == name).get.contents
    val jvm = file("jvm/unsafe.scala")
    val native = file("native/unsafe.scala")
    def diagnostic(function: String, reason: String): Unit =
      assert(rendered.diagnostics.exists(d => d.contains(function) && d.contains(reason)),
        s"no diagnostic '$reason' for $function in:\n${rendered.diagnostics.mkString("\n")}")

    // The public API never exposes a platform pointer type other than Ptr.
    assert("\\bPointer\\b".r.findFirstIn(api).isEmpty, "public API mentions the Pointer type")

    // A callback without a trailing user pointer: raw binding kept, Scala API omitted.
    diagnostic("isl_fixture_foreach_plain", "does not end with a void *user parameter")
    assert(jvm.contains("def isl_fixture_foreach_plain("))
    assert(native.contains("def isl_fixture_foreach_plain("))
    assert(!api.contains("foreachPlain"))

    // A user pointer before its callback is not paired with it.
    diagnostic("isl_fixture_foreach_user_first", "is not followed by its void *user argument")
    assert(!api.contains("foreachUserFirst"))

    // Two callbacks: two nested registrations, each passed as the user pointer after its callback.
    val pair = definition(api, "def foreachPair(")
    assert(pair.contains("def foreachPair(test: (Fixture) => Boolean, callback: (Fixture) => Unit): Unit"), pair)
    // The closures encode a Boolean as 1 or 0, and a completed Unit callback as isl_stat_ok.
    // A kept argument, inline or through a typedef, is copied: the closure owns its wrapper and may keep it.
    assert(pair.contains("{ val _ownedArg1 = Fixture.owned(native.ISLLibrary0.isl_fixture_copy(arg1)); (if test(_ownedArg1) then 1 else 0) }"), pair)
    assert(pair.contains("{ val _ownedArg1 = Fixture.owned(native.ISLLibrary0.isl_fixture_copy(arg1)); { callback(_ownedArg1); 0 } }"), pair)
    assert("Callbacks\\.scoped\\(".r.findAllIn(pair).size == 2, pair)
    assert(pair.contains("{ _user3 =>") && pair.contains("{ _user5 =>"), pair)
    assert(
      "isl_fixture_foreach_pair\\(handle\\.pointer, native\\.Trampolines\\.shape\\d+, _user3, native\\.Trampolines\\.shape\\d+, _user5\\)"
        .r.findFirstIn(pair).nonEmpty,
      pair
    )

    // Callback types with the same C signature share one trampoline.
    val stub = "native\\.Trampolines\\.(shape\\d+)".r
    val foreachStub = stub.findFirstMatchIn(definition(api, "def foreach(")).map(_.group(1))
    assert(foreachStub.nonEmpty)
    assert(foreachStub == stub.findFirstMatchIn(definition(api, "def foreachEmpty(")).map(_.group(1)))
    // Usable signatures: (fixture, user) -> int, (fixture, user) -> fixture, and the (user) -> void of
    // isl_id_set_free_user.
    assert(jvm.contains("def invoke3(") && !jvm.contains("def invoke4("), "expected exactly three trampolines")
    assert(native.contains("val shape3: Ptr") && !native.contains("val shape4: Ptr"))

    // Callback argument ownership comes from the annotations inside the function-pointer type.
    val pairCallback = model.functions.find(_.name == "isl_fixture_foreach_pair").get.parameters
    assert(pairCallback.map(_.callbackOwnership) == Vector(Vector(), Vector(Some(Ownership.Keep), None), Vector(),
      Vector(Some(Ownership.Keep), None), Vector()), pairCallback)
    val taken = definition(api, "def foreachTaken(")
    assert(taken.contains("{ val _ownedArg1 = Fixture.owned(arg1); { fn(_ownedArg1); 0 } }"), taken)
    val unannotated = definition(api, "def foreachUnannotated(")
    assert(unannotated.contains("Fixture.owned(native.ISLLibrary0.isl_fixture_copy(arg1))"), unannotated)
    diagnostic("isl_fixture_foreach_unannotated", "callback argument 1 of fn in isl_fixture_foreach_unannotated: has no ownership annotation: copied")
    // Without a copy function, an object stays borrowed: a taken one must be handed back, a kept one is valid during the call.
    assert(definition(api, "def passEmpty(").contains("fn(Empty.borrowed(arg1)).handle.pointer"))
    diagnostic("isl_fixture_pass_empty", "isl_empty taken but has no copy function: the closure must return it")
    assert(definition(api, "def foreachEmpty(").contains("callback(Empty.borrowed(arg1))"))
    diagnostic("isl_fixture_foreach_empty", "isl_empty kept but has no copy function: valid only during the callback")

    // An object-returning callback owns its taken argument and gives ISL a copy of its result.
    val map = definition(api, "def map(")
    assert(map.contains("val _ownedArg1 = Fixture.owned(arg1)"), map)
    assert(map.contains("isl_fixture_copy(fn(_ownedArg1).handle.pointer)"), map)
    // Its trampolines report a throwing closure to ISL as a null result.
    assert(jvm.contains("Callbacks.guard(MemorySegment.NULL)(NativeLibrary.address(Callbacks.lookup"), jvm)
    assert(native.contains("Callbacks.guard(null)(Callbacks.lookup"))
    // Status callbacks report it as -1.
    assert(jvm.contains("Callbacks.guard(-1)(Callbacks.lookup"))

    // Integers narrower than int are rejected rather than passed with the wrong width.
    diagnostic("isl_fixture_set_char", "unsupported narrow by-value C type 'char'")
    assert(!jvm.contains("isl_fixture_set_char"))

    // Owned C strings are freed after decoding; borrowed ones are not.
    for (source, carrier) <- Seq(jvm -> "MemorySegment", native -> "String") do
      val describe = definition(source, "def isl_fixture_describe(fixture: Ptr): String =")
      assert(describe.contains("NativeLibrary.takeString("), describe)
      val toStr = definition(source, "def isl_fixture_to_str(fixture: Ptr): String =")
      assert(toStr.contains("NativeLibrary.string(") && !toStr.contains("takeString"), toStr)

    // String arguments live in a scope released after the call.
    val readJvm = definition(jvm, "def isl_fixture_read_from_str(ctx: Ptr, text: String): Ptr =")
    assert(readJvm.contains("Arena.ofConfined()") && readJvm.contains("finally __arena.close()"), readJvm)
    assert(definition(native, "def isl_fixture_read_from_str(ctx: Ptr, text: String): Ptr =").contains("Zone.acquire"))

    // FFM rejects null: every JVM pointer argument is mapped to the null address first.
    assert(definition(jvm, "def isl_fixture_set_data(").contains("NativeLibrary.address(data)"))
    // A void pointer that is not a callback's user pointer stays in the public API.
    assert(api.contains("def setData(data: Ptr): Fixture"), definition(api, "def setData("))

    // Native Image metadata: valid nesting, deduplicated signatures, the plain upcall form, and free().
    assert(metadata.count(_ == '{') == metadata.count(_ == '}') && metadata.count(_ == '[') == metadata.count(_ == ']'))
    assert(!metadata.contains("directUpcalls"))
    val (downcallPart, upcallPart) = metadata.splitAt(metadata.indexOf("\"upcalls\""))
    val signatures = (part: String) => part.linesIterator.filter(_.contains("\"returnType\"")).toVector
    assert(signatures(downcallPart).distinct == signatures(downcallPart), downcallPart)
    // Three trampoline signatures; the identifiers' free function shares the third, void (*)(void *).
    assert(signatures(upcallPart).size == 3, upcallPart)
    assert(signatures(upcallPart).distinct == signatures(upcallPart), upcallPart)
    assert(downcallPart.contains("{ \"returnType\": \"void\", \"parameterTypes\": [\"void*\"] }"))
    assert(metadata.contains("{ \"name\": \"invoke1\", \"parameterTypes\": [\"java.lang.foreign.MemorySegment\", \"java.lang.foreign.MemorySegment\"] }"))
