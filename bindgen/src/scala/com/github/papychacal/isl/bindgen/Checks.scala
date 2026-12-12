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

    val enriched = SourceDocumentation.enrich(model, root, fixtures, Seq(fixtures)).model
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
    assert(combined.contains("callback: (Fixture) => IslStat"))
    val api = rendered.files.find(_.name.endsWith("api.scala")).get.contents
    assert(!api.contains("user: Ptr"))
    assert(combined.contains("NativeCall.requiredPointer"))
    assert(combined.contains("isl_fixture_get_ctx(handle.pointer)"))
    assert(combined.contains("isl_fixture_free(pointer)"))
    assert(combined.contains("def apply(): Ctx = Ctx.owned"))
    assert(!combined.contains("isl_ctx_free(pointer)"))
    assert(combined.contains("def apply(text: String)(using ctx: Ctx): Fixture"))
    assert(combined.contains("def getValue: Int"))
    assert(combined.contains("override def toString: String"))
    assert(combined.contains("def hash: Int"))
    assert(!combined.contains("override def hashCode"))
    assert(combined.contains("def copy: Fixture"))
    assert(combined.contains("def value: Int"))
    assert(!combined.contains("def value(): Int"))
    assert(combined.contains("def isValid: Boolean = NativeCall.boolean"))
    assert(combined.contains("def check: Unit = NativeCall.status"))
    assert(combined.contains("def size: Int = NativeCall.size"))
    assert(combined.contains("def kind: FixtureKind = FixtureKind.fromNative(NativeCall.enumValue"))
    assert(!combined.contains("IslFixtureKindError"))
    assert(rendered.diagnostics.exists(_.contains("kept get prefix for isl_fixture_get_value")))
    assert(!combined.contains("handle.context"))
    assert(!combined.contains("Option(native.ISLLibrary"))
    assert(combined.contains("NativeLibrary.downcall(\"isl_fixture_read_from_str\""))
    val metadata = rendered.files.find(_.name.endsWith("reachability-metadata.json")).get.contents
    assert(metadata.contains("\"upcalls\""))
    assert(metadata.contains("{ \"glob\": \"native/*\" }"))
    assert(!combined.contains("NativeLibraryResource"))
    assert(!combined.contains("cleaner.register"))
    assert(!combined.contains("enum IslBool"))
    assert(!combined.contains("opaque type IslSize"))
    assert(!combined.contains("AutoCloseable"))
    assert(!combined.contains("def close(): Unit"))
    assert(!combined.contains("Result ownership:"))
    assert(!combined.contains("Parameter `fixture` ownership:"))
    assert(!combined.contains("Implementation:"))
    assert(!combined.contains("Declaration:"))
    assert(!rendered.diagnostics.exists(d => d.startsWith("unsupported raw declaration") && !d.contains("isl_fixture_set_char")))

    checkCornerCases(rendered, api, metadata)

    val formatted = ScaladocFormatter.format(Seq("first paragraph\n\ncode */ fragment"))
    assert(formatted.contains("first paragraph"))
    assert(formatted.contains("*&#47;"))
    println("bindgen fixture checks passed")

  /** The text of the generated definition starting with `signature`, up to the next member. */
  private def definition(source: String, signature: String): String =
    val start = source.indexOf(signature)
    assert(start >= 0, s"missing generated definition: $signature")
    val ends = Seq("\n  /**", "\n  private var ", "\n  def ", "\n  val ", "\n  lazy val ", "\nobject ")
      .map(source.indexOf(_, start + 1)).filter(_ >= 0)
    source.substring(start, (ends :+ source.length).min)

  private def checkCornerCases(rendered: RenderingResult, api: String, metadata: String): Unit =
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
    assert(pair.contains("def foreachPair(test: (Fixture) => IslBool, callback: (Fixture) => IslStat): Unit"), pair)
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
    // Usable signatures: (fixture, user) -> int and (fixture, user) -> fixture.
    assert(jvm.contains("def invoke2(") && !jvm.contains("def invoke3("), "expected exactly two trampolines")
    assert(native.contains("val shape2: Ptr") && !native.contains("val shape3: Ptr"))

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
    assert(signatures(upcallPart).size == 2, upcallPart)
    assert(downcallPart.contains("{ \"returnType\": \"void\", \"parameterTypes\": [\"void*\"] }"))
    assert(metadata.contains("{ \"name\": \"invoke1\", \"parameterTypes\": [\"java.lang.foreign.MemorySegment\", \"java.lang.foreign.MemorySegment\"] }"))
