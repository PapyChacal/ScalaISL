package com.github.papychacal.isl

import com.github.papychacal.isl.internal.NativePlatform

class NativePlatformSuite extends munit.FunSuite:
  test("the same OS can bundle distinct architectures under the same library name") {
    assertEquals(NativePlatform.id("Linux", "amd64"), "linux-x86_64")
    assertEquals(NativePlatform.id("Linux", "aarch64"), "linux-aarch64")
  }

  test("JDK aliases match the publishing matrix") {
    assertEquals(NativePlatform.id("Mac OS X", "x86_64"), "macos-x86_64")
    assertEquals(NativePlatform.id("Mac OS X", "arm64"), "macos-aarch64")
    assertEquals(NativePlatform.id("Mac OS X", "aarch64"), "macos-aarch64")
    assertEquals(NativePlatform.id("Windows 11", "aarch64"), "windows-aarch64")
    assertEquals(NativePlatform.id("Windows 11", "amd64"), "windows-x86_64")
    assertEquals(NativePlatform.id("Windows Server 2022", "x86_64"), "windows-x86_64")
  }
