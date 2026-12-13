package com.github.papychacal.isl.bindgen

import java.nio.file.Paths

object Main:
  def main(args: Array[String]): Unit =
    if args.length < 4 then
      System.err.println("usage: bindgen <project-root> <output-directory> <isl-source-directory> <include-directory>...")
      System.exit(2)

    val root = Paths.get(args(0)).toAbsolutePath.normalize
    val output = Paths.get(args(1)).toAbsolutePath.normalize
    val islSource = Paths.get(args(2)).toAbsolutePath.normalize
    val includes = args.drop(3).map(Paths.get(_)).toSeq
    val extractor = ClangExtractor(includes, root)
    System.err.println("extracting ISL headers")
    val extracted = extractor.extractHeader(islSource.resolve("all.h"))
    System.err.println("extracting implementation documentation")
    val documentation = SourceDocumentation.enrich(extracted, root, islSource, includes)
    System.err.println("rendering Scala sources")
    val aliases = IslManual.aliases(islSource.resolve("doc/user.pod"))
    if aliases.isEmpty then System.err.println("warning: no alternative names found in doc/user.pod")
    val rendered = ScalaRenderer.render(documentation.model.copy(aliases = aliases))
    val parseDiagnostics = extracted.diagnostics.filter(_.severity >= 3).map(d => s"clang: ${d.message}")
    val result = rendered.copy(diagnostics =
      (rendered.diagnostics ++ documentation.ambiguities ++ parseDiagnostics ++
        Vector(s"Parsed ${documentation.parsedSources} implementation translation units for documentation."))
        .distinct.sorted
    )
    ScalaRenderer.write(result, output)
    System.err.println(
      s"generated ${documentation.model.functions.size} declarations, ${documentation.model.enums.size} enums; " +
        s"${result.diagnostics.count(_.startsWith("unsupported"))} unsupported mappings"
    )
