/*
 * Copyright (c) 2026 Weasis Team and other contributors.
 *
 * This program and the accompanying materials are made available under the terms of the Eclipse
 * Public License 2.0 which is available at https://www.eclipse.org/legal/epl-2.0, or the Apache
 * License, Version 2.0 which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 */
package org.dcm4che3.img.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class NativePathsTest {

  private static String windowsPath(String root, int length) {
    StringBuilder buf = new StringBuilder(root);
    while (buf.length() < length - 10) {
      buf.append("dir456789\\");
    }
    while (buf.length() < length) {
      buf.append('f');
    }
    return buf.toString();
  }

  @Test
  @DisplayName("A short Windows path is left as it is")
  void shortWindowsPathIsUnchanged() {
    String path = "C:\\Users\\test\\image.dcm";
    assertEquals(path, NativePaths.toNativePath(path, true));

    String justBelow = windowsPath("C:\\", NativePaths.WINDOWS_LONG_PATH - 1);
    assertEquals(NativePaths.WINDOWS_LONG_PATH - 1, justBelow.length());
    assertEquals(justBelow, NativePaths.toNativePath(justBelow, true));
  }

  @Test
  @DisplayName("A long Windows path gets the extended-length prefix")
  void longWindowsPathIsPrefixed() {
    String atLimit = windowsPath("C:\\", NativePaths.WINDOWS_LONG_PATH);
    assertEquals("\\\\?\\" + atLimit, NativePaths.toNativePath(atLimit, true));

    String longPath = windowsPath("D:\\", 400);
    assertEquals("\\\\?\\" + longPath, NativePaths.toNativePath(longPath, true));
  }

  @Test
  @DisplayName("A long network path gets the UNC form of the prefix")
  void longUncPathIsPrefixed() {
    String unc = windowsPath("\\\\server\\share\\", 300);
    String result = NativePaths.toNativePath(unc, true);
    assertEquals("\\\\?\\UNC\\" + unc.substring(2), result);
    assertTrue(result.startsWith("\\\\?\\UNC\\server\\share\\"));
  }

  @Test
  @DisplayName("A path that already has a prefix is not prefixed twice")
  void prefixedPathIsUnchanged() {
    String extended = "\\\\?\\" + windowsPath("C:\\", 300);
    assertEquals(extended, NativePaths.toNativePath(extended, true));

    String device = "\\\\.\\" + windowsPath("C:\\", 300);
    assertEquals(device, NativePaths.toNativePath(device, true));
  }

  @Test
  @DisplayName("Forward slashes become backslashes in the extended-length form")
  void slashesAreConverted() {
    String longPath = windowsPath("C:\\", 300);
    String result = NativePaths.toNativePath(longPath.replace('\\', '/'), true);
    assertEquals("\\\\?\\" + longPath, result);
  }

  @Test
  @DisplayName("A long path is left as it is on the other systems")
  void otherSystemsAreUnchanged() {
    String longPath = "/" + "directory/".repeat(40) + "image.dcm";
    assertTrue(longPath.length() > NativePaths.WINDOWS_LONG_PATH);
    assertEquals(longPath, NativePaths.toNativePath(longPath, false));
  }

  @Test
  @DisplayName("A path that opens today is given as before, from 259 characters down")
  void pathBelowTheSystemLimitIsUnchanged() {
    assertEquals(260, NativePaths.WINDOWS_LONG_PATH);
    String longest = windowsPath("C:\\", 259);
    assertEquals(longest, NativePaths.toNativePath(longest, true));
    String first = windowsPath("C:\\", 260);
    assertEquals("\\\\?\\" + first, NativePaths.toNativePath(first, true));
  }

  @Test
  @DisplayName("On Windows the path is made absolute and its redundant segments are removed")
  void windowsPathIsAbsoluteAndNormalized() {
    Path relative = Path.of("folder", "sub", "..", ".", "image.dcm");
    String result = NativePaths.toNativePath(relative, true);

    Path expected = Path.of("folder", "image.dcm").toAbsolutePath();
    assertFalse(result.contains(".."));
    assertTrue(result.endsWith(expected.getFileName().toString()));
    if (expected.toString().length() < NativePaths.WINDOWS_LONG_PATH) {
      assertEquals(expected.toString(), result);
    }
  }

  @Test
  @DisplayName("On the other systems the path is made absolute and left to the system")
  void otherSystemsKeepTheSegments() {
    Path relative = Path.of("folder", "link", "..", "image.dcm");
    String result = NativePaths.toNativePath(relative, false);

    assertTrue(Path.of(result).isAbsolute());
    assertEquals(relative.toAbsolutePath().toString(), result);
  }

  @Test
  @DisplayName("A null path is refused")
  void nullPathIsRefused() {
    assertThrows(NullPointerException.class, () -> NativePaths.toNativePath(null));
  }
}
