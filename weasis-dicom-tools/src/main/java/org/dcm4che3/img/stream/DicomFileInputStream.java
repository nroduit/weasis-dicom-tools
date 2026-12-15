/*
 * Copyright (c) 2021 Weasis Team and other contributors.
 *
 * This program and the accompanying materials are made available under the terms of the Eclipse
 * Public License 2.0 which is available at https://www.eclipse.org/legal/epl-2.0, or the Apache
 * License, Version 2.0 which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 */
package org.dcm4che3.img.stream;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import org.dcm4che3.img.DicomMetaData;
import org.dcm4che3.img.util.DicomUtils;
import org.dcm4che3.io.DicomInputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.weasis.core.util.StringUtil;

/**
 * A specialized {@link DicomInputStream} that reads DICOM data from a file path.
 *
 * <p>This class extends the standard DICOM input stream functionality by providing file-based
 * access and caching of metadata for improved performance. It implements the {@link
 * ImageReaderDescriptor} interface to provide image descriptor information.
 *
 * <p><b>Thread Safety:</b> This class is not thread-safe. External synchronization is required if
 * instances are accessed concurrently.
 *
 * @author Nicolas Roduit
 */
public class DicomFileInputStream extends DicomInputStream implements ImageReaderDescriptor {
  private static final Logger LOGGER = LoggerFactory.getLogger(DicomFileInputStream.class);

  private final Path path;
  private final AtomicReference<DicomMetaData> metadata = new AtomicReference<>();

  /**
   * Constructs a new DICOM file input stream from the specified file path.
   *
   * @param path the path to the DICOM file, must not be null and must exist
   * @throws IOException if an I/O error occurs while opening the file
   * @throws IllegalArgumentException if the path is null
   */
  public DicomFileInputStream(Path path) throws IOException {
    this(path, null);
  }

  /**
   * Constructs a new DICOM file input stream from the specified file path and metadata. This
   * constructor allows pre-associating metadata with the stream when it is cached, which can
   * improve performance if metadata is already available.
   *
   * @param path the path to the DICOM file, must not be null and must exist
   * @param metadata the DICOM metadata to associate with this stream, may be null
   * @throws IOException if an I/O error occurs while opening the file
   * @throws IllegalArgumentException if the path is null
   */
  public DicomFileInputStream(Path path, DicomMetaData metadata) throws IOException {
    // A large read-ahead keeps header parsing to a few requests on a network share
    super(
        new BufferedInputStream(
            Files.newInputStream(Objects.requireNonNull(path, "Path cannot be null")),
            DicomUtils.FILE_BUFFER_SIZE));
    this.path = path;
    this.metadata.set(metadata);
  }

  /**
   * Returns the URI under which the bulk data of a file are referenced.
   *
   * <p>dcm4che turns this URI back into a {@link java.io.File}. A file on a network share must then
   * be written {@code file:////server/share/...}, as {@link java.io.File#toURI()} does: the form of
   * {@link Path#toUri()}, {@code file://server/share/...}, names a server and is refused, so that
   * the bulk data (a palette, an overlay) of such a file could not be read.
   *
   * @param path the DICOM file
   * @return the URI string for {@link DicomInputStream#setURI(String)} or a {@code BulkData}
   */
  public static String toBulkDataUri(Path path) {
    Objects.requireNonNull(path, "Path cannot be null");
    if (path.getFileSystem() == FileSystems.getDefault()) {
      return path.toFile().toURI().toString();
    }
    return path.toUri().toString();
  }

  /**
   * Constructs a new DICOM file input stream from the specified file path string.
   *
   * @param pathString the string representation of the path to the DICOM file, must not be null
   * @throws IOException if an I/O error occurs while opening the file
   * @throws IllegalArgumentException if the path is null or empty
   */
  public DicomFileInputStream(String pathString) throws IOException {
    this(createPath(pathString));
  }

  /**
   * Returns the file path associated with this input stream.
   *
   * @return the file path, never null
   */
  public Path getPath() {
    return path;
  }

  /**
   * Returns the DICOM metadata for this file, creating and caching it if necessary.
   *
   * <p>The metadata is lazily loaded and cached for subsequent calls using double-checked locking.
   *
   * @return the DICOM metadata, never null
   * @throws IOException if an I/O error occurs while reading the metadata
   */
  public DicomMetaData getMetadata() throws IOException {
    DicomMetaData result = metadata.get();
    if (result == null) {
      synchronized (this) {
        result = metadata.get();
        if (result == null) {
          result = new DicomMetaData(this);
          metadata.set(result);
        }
      }
    }
    return result;
  }

  /**
   * Returns the image descriptor for this DICOM file.
   *
   * <p>If metadata cannot be read due to I/O errors, null is returned.
   *
   * @return the image descriptor, or null if metadata cannot be read
   */
  @Override
  public ImageDescriptor getImageDescriptor() {
    try {
      return getMetadata().getImageDescriptor();
    } catch (IOException e) {
      LOGGER.error("Error reading image descriptor from path: {}", path, e);
      return null;
    }
  }

  private static Path createPath(String pathString) {
    if (!StringUtil.hasText(pathString)) {
      throw new IllegalArgumentException("Path string cannot be null or empty");
    }
    return Path.of(pathString);
  }

  @Override
  public String toString() {
    return "DicomFileInputStream{path=" + path + "}";
  }
}
