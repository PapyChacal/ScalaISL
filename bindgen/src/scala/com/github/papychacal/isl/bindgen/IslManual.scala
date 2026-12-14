package com.github.papychacal.isl.bindgen

import java.nio.file.{Files, Path}

/** Facts stated in ISL's manual, `doc/user.pod`. */
object IslManual:
  private val Alternative = """C<(isl_\w+)>\s+is\s+an\s+alternative\s+name\s+for\s+C<(isl_\w+)>""".r

  /** Each function the manual calls an alternative name for another, mapped to that other function. */
  def aliases(pod: String): Map[String, String] =
    Alternative.findAllMatchIn(pod).map(m => m.group(1) -> m.group(2)).toMap

  def aliases(path: Path): Map[String, String] =
    if Files.isRegularFile(path) then aliases(Files.readString(path)) else Map.empty
