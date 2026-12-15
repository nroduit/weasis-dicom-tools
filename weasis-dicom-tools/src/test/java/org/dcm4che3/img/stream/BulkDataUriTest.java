/*
 * Copyright (c) 2026 Weasis Team and other contributors.
 *
 * This program and the accompanying materials are made available under the terms of the Eclipse
 * Public License 2.0 which is available at https://www.eclipse.org/legal/epl-2.0, or the Apache
 * License, Version 2.0 which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 */
package org.dcm4che3.img.stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import org.dcm4che3.data.BulkData;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/** The URI given to dcm4che for the bulk data of a file must lead back to that file. */
class BulkDataUriTest {

  @Test
  @DisplayName("The bulk data of a local file are read through the URI")
  void localFileIsReadThroughTheUri(@TempDir Path dir) throws IOException {
    // A space and an accent: both are escaped in the URI
    Path file = dir.resolve("bulk d\u00e9ta.bin");
    byte[] content = {1, 2, 3, 4, 5, 6, 7, 8};
    Files.write(file, content);

    String uri = DicomFileInputStream.toBulkDataUri(file);
    BulkData bulkData = new BulkData(uri, 2, 4, false);

    assertEquals(file.toFile().getAbsoluteFile(), bulkData.getFile());
    try (InputStream in = bulkData.openStream()) {
      assertArrayEquals(new byte[] {3, 4, 5, 6}, in.readNBytes(4));
    }
  }

  @Test
  @DisplayName("A relative path gives the URI of the absolute file")
  void relativePathGivesAnAbsoluteUri() {
    Path relative = Path.of("folder", "image.dcm");

    BulkData bulkData = new BulkData(DicomFileInputStream.toBulkDataUri(relative), 0, 1, false);

    assertEquals(relative.toFile().getAbsoluteFile(), bulkData.getFile());
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  @DisplayName("A file on a network share keeps its server and share in the URI")
  void networkShareLeadsBackToTheFile() {
    // Not opened: only the conversion is checked, the server does not have to exist
    for (String unc :
        new String[] {
          "\\\\server\\share\\study\\image.dcm",
          "\\\\localhost\\C$\\dir with space\\image.dcm",
          "\\\\127.0.0.1\\C$\\dir\\im\u00e9ge.dcm"
        }) {
      Path path = Path.of(unc);

      BulkData bulkData = new BulkData(DicomFileInputStream.toBulkDataUri(path), 0, 1, false);

      assertEquals(new File(unc), bulkData.getFile(), unc);
    }
  }

  @Test
  @EnabledOnOs(OS.WINDOWS)
  @DisplayName("A drive path leads back to the file")
  void drivePathLeadsBackToTheFile() {
    String drive = "C:\\dir with space\\im\u00e9ge.dcm";

    BulkData bulkData =
        new BulkData(DicomFileInputStream.toBulkDataUri(Path.of(drive)), 0, 1, false);

    assertEquals(new File(drive), bulkData.getFile());
  }

  @Test
  @DisplayName("A null path is refused")
  void nullPathIsRefused() {
    assertThrows(NullPointerException.class, () -> DicomFileInputStream.toBulkDataUri(null));
  }
}
