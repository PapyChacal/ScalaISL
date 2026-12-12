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
    assert(!rendered.diagnostics.exists(_.startsWith("unsupported raw declaration")))

    val formatted = ScaladocFormatter.format(Seq("first paragraph\n\ncode */ fragment"))
    assert(formatted.contains("first paragraph"))
    assert(formatted.contains("*&#47;"))
    println("bindgen fixture checks passed")
