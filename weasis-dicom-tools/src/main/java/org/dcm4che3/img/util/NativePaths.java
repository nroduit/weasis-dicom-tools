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

import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;

/**
 * Builds the file path handed to the native image library.
 *
 * <p>On Windows a path of 260 characters or more is refused by the file functions unless it is
 * written in the extended-length form ({@code \\?\C:\...}). Java opens such files itself, the
 * native library does not: it needs the extended-length form.
 */
public final class NativePaths {

  /**
   * Length from which the extended-length form is used on Windows: the file functions accept 259
   * characters (260 with the terminating null). The native library only opens files, the folders
   * are created by Java, so a path that opens today is given exactly as before.
   */
  static final int WINDOWS_LONG_PATH = 260;

  static final String EXTENDED_PREFIX = "\\\\?\\";
  static final String EXTENDED_UNC_PREFIX = "\\\\?\\UNC\\";
  private static final String DEVICE_PREFIX = "\\\\.\\";

  private static final boolean WINDOWS =
      System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");

  private NativePaths() {}

  /**
   * Returns the absolute form of the path. On Windows it is also normalized, and in the
   * extended-length form when it is too long for the native file functions.
   *
   * <p>Only Windows needs the normalization: the extended-length form switches off the parsing of
   * the path, so it must not hold {@code .} or {@code ..} segments, and the system removes them
   * without looking at the files anyway. Elsewhere the path is left to the system, which resolves
   * {@code ..} after a symbolic link and not before it.
   *
   * @param path the file to open
   * @return the string to give to the native library
   */
  public static String toNativePath(Path path) {
    return toNativePath(path, WINDOWS);
  }

  /**
   * @param path the file to open
   * @param windows true to apply the Windows rule
   */
  static String toNativePath(Path path, boolean windows) {
    Objects.requireNonNull(path, "path");
    Path absolute = path.toAbsolutePath();
    if (!windows) {
      return absolute.toString();
    }
    return toNativePath(absolute.normalize().toString(), true);
  }

  /**
   * @param absolutePath an absolute path without {@code .} or {@code ..} segments
   * @param windows true to apply the Windows rule
   */
  static String toNativePath(String absolutePath, boolean windows) {
    if (!windows
        || absolutePath.length() < WINDOWS_LONG_PATH
        || absolutePath.startsWith(EXTENDED_PREFIX)
        || absolutePath.startsWith(DEVICE_PREFIX)) {
      return absolutePath;
    }
    // The extended-length form is not parsed by the system: backslashes only
    String path = absolutePath.replace('/', '\\');
    if (path.startsWith("\\\\")) {
      return EXTENDED_UNC_PREFIX + path.substring(2);
    }
    return EXTENDED_PREFIX + path;
  }
}
