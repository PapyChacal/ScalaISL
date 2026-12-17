package com.github.papychacal.isl.internal

import java.util.Locale

/** Shared by Mill and the JVM loader so a jar uses the same names on every JDK. */
object NativePlatform:
  def current: String = id(System.getProperty("os.name"), System.getProperty("os.arch"))

  def id(osName: String, osArch: String): String =
    val os = osName.toLowerCase(Locale.ROOT) match
      case "linux" => "linux"
      case "mac os x" | "macos" | "darwin" => "macos"
      case name if name.startsWith("windows") => "windows"
      case _ => throw new UnsatisfiedLinkError(s"Unsupported ScalaISL operating system: $osName")
    val arch = osArch.toLowerCase(Locale.ROOT) match
      case "amd64" | "x86_64" | "x64" => "x86_64"
      case "aarch64" | "arm64" => "aarch64"
      case _ => throw new UnsatisfiedLinkError(s"Unsupported ScalaISL architecture: $osArch")
    s"$os-$arch"
