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
   * Length from which the extended-length form is used on Windows. It is below the limit of the
   * system (260 with the terminating null, 248 for a directory).
   */
  static final int WINDOWS_LONG_PATH = 248;

  static final String EXTENDED_PREFIX = "\\\\?\\";
  static final String EXTENDED_UNC_PREFIX = "\\\\?\\UNC\\";
  private static final String DEVICE_PREFIX = "\\\\.\\";

  private static final boolean WINDOWS =
      System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");

  private NativePaths() {}

  /**
   * Returns the absolute and normalized form of the path, in the extended-length form when the
   * system is Windows and the path is too long for the native file functions.
   *
   * @param path the file to open
   * @return the string to give to the native library
   */
  public static String toNativePath(Path path) {
    Objects.requireNonNull(path, "path");
    return toNativePath(path.toAbsolutePath().normalize().toString(), WINDOWS);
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
