/*
 * Copyright (c) 2026 Weasis Team and other contributors.
 *
 * This program and the accompanying materials are made available under the terms of the Eclipse
 * Public License 2.0 which is available at https://www.eclipse.org/legal/epl-2.0, or the Apache
 * License, Version 2.0 which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 */
package org.weasis.dicom.op;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import org.dcm4che3.data.UID;
import org.dcm4che3.tool.common.CLIUtils;
import org.dcm4che3.tool.getscu.GetSCU;
import org.dcm4che3.util.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Storage presentation contexts a C-GET requester offers to receive the retrieved objects.
 *
 * <p>An association carries at most {@value #MAX_PRESENTATION_CONTEXTS} presentation contexts, one
 * of which is the retrieve information model, so not every storage SOP class can be offered with
 * every transfer syntax. An SCP accepts a single transfer syntax by presentation context: an object
 * stored compressed reaches the requester as it is only when its transfer syntax is offered in a
 * context of its own, otherwise the SCP has to transcode it or fails the sub-operation.
 *
 * <p>Two sources build an offer:
 *
 * <ul>
 *   <li>a properties file ({@link #load(URL)}), a static list for a retrieve whose content is
 *       unknown;
 *   <li>the SOP classes of the objects to retrieve ({@link #forSopClasses(Collection, List)}),
 *       which leaves room for every transfer syntax the image pipeline decodes.
 * </ul>
 *
 * When the contexts exceed the limit, the classes are served in turn, so each of them keeps its
 * first contexts and only the last transfer syntaxes of the list are dropped.
 */
public final class StorageOffer {
  private static final Logger LOGGER = LoggerFactory.getLogger(StorageOffer.class);

  /** Presentation context IDs are the odd numbers from 1 to 255. */
  public static final int MAX_PRESENTATION_CONTEXTS = GetSCU.MAX_PRESENTATION_CONTEXTS;

  /** Contexts left to the storage SOP classes, the retrieve information model taking one. */
  public static final int MAX_STORAGE_CONTEXTS = MAX_PRESENTATION_CONTEXTS - 1;

  /** Name of the default list, a resource of the dcm4che getscu package. */
  public static final String DEFAULT_RESOURCE = "store-tcs.properties";

  private static final List<String> UNCOMPRESSED =
      List.of(UID.ExplicitVRLittleEndian, UID.ImplicitVRLittleEndian);

  /** Transfer syntaxes of still images, the most common first. */
  private static final List<String> IMAGE_SYNTAXES =
      List.of(
          UID.JPEGLosslessSV1,
          UID.JPEG2000Lossless,
          UID.JPEGBaseline8Bit,
          UID.JPEG2000,
          UID.JPEGLSLossless,
          UID.JPEGLossless,
          UID.RLELossless,
          UID.JPEGExtended12Bit,
          UID.JPEGLSNearLossless,
          UID.HTJ2KLossless,
          UID.HTJ2KLosslessRPCL,
          UID.HTJ2K,
          UID.JPEGXLLossless,
          UID.JPEGXLJPEGRecompression,
          UID.JPEGXL);

  /** Video transfer syntaxes, which no SCP can transcode: each needs its own context. */
  private static final List<String> VIDEO_SYNTAXES =
      List.of(
          UID.MPEG4HP41,
          UID.MPEG2MPML,
          UID.MPEG4HP41BD,
          UID.MPEG2MPHL,
          UID.MPEG4HP422D,
          UID.HEVCMP51,
          UID.HEVCM10P51,
          UID.MPEG4HP423D,
          UID.MPEG4HP42STEREO,
          UID.MPEG4HP41F,
          UID.MPEG2MPMLF,
          UID.MPEG4HP41BDF,
          UID.MPEG2MPHLF,
          UID.MPEG4HP422DF,
          UID.MPEG4HP423DF,
          UID.MPEG4HP42STEREOF);

  private static final Set<String> VIDEO_CLASSES =
      Set.of(
          UID.VideoEndoscopicImageStorage,
          UID.VideoMicroscopicImageStorage,
          UID.VideoPhotographicImageStorage);

  /**
   * One presentation context to offer.
   *
   * @param cuid the storage SOP class UID
   * @param tsuids the transfer syntax UIDs, of which the SCP accepts one
   */
  public record Context(String cuid, List<String> tsuids) {
    public Context {
      tsuids = List.copyOf(tsuids);
    }

    public String[] transferSyntaxes() {
      return tsuids.toArray(String[]::new);
    }
  }

  private StorageOffer() {}

  /**
   * Reads the offer of a properties file.
   *
   * <p>Each entry is {@code <sop-class>:<transfer-syntax>[(,|;)...]}, a SOP class or a transfer
   * syntax being a UID or its dcm4che name. Transfer syntaxes separated by a semicolon are offered
   * in separate presentation contexts, those separated by a comma in the same one.
   *
   * @param url the file to read, null for the default list
   * @return the contexts, at most {@link #MAX_STORAGE_CONTEXTS}
   * @throws IOException if the file cannot be read
   */
  public static List<Context> load(URL url) throws IOException {
    var properties = new OrderedProperties();
    try (InputStream in =
        url == null ? GetSCU.class.getResourceAsStream(DEFAULT_RESOURCE) : url.openStream()) {
      if (in == null) {
        throw new IOException("Missing resource " + DEFAULT_RESOURCE);
      }
      properties.load(in);
    }
    return fromEntries(properties.entries);
  }

  /**
   * Builds the offer of a list of entries in the format of {@link #load(URL)}.
   *
   * @param entries the transfer syntaxes by SOP class, in the order of priority of the classes
   * @return the contexts, at most {@link #MAX_STORAGE_CONTEXTS}
   */
  public static List<Context> fromEntries(Map<String, String> entries) {
    Map<String, List<List<String>>> groups = new LinkedHashMap<>();
    for (var entry : entries.entrySet()) {
      try {
        String cuid = CLIUtils.toUID(entry.getKey());
        List<List<String>> contexts = groups.computeIfAbsent(cuid, k -> new ArrayList<>());
        for (String group : StringUtils.split(entry.getValue(), ';')) {
          if (!group.isBlank()) {
            contexts.add(List.of(CLIUtils.toUIDs(group)));
          }
        }
      } catch (RuntimeException e) {
        // An unknown name must not discard the rest of the list
        LOGGER.warn(
            "Ignoring storage SOP class {}: {} is not valid", entry.getKey(), entry.getValue());
      }
    }
    return allocate(groups, MAX_STORAGE_CONTEXTS);
  }

  /**
   * Builds the offer for the objects of known SOP classes: one context for each transfer syntax,
   * the uncompressed ones first, so the SCP never has to convert an object.
   *
   * @param sopClassUIDs the storage SOP classes of the objects to retrieve
   * @return the contexts, at most {@link #MAX_STORAGE_CONTEXTS}
   */
  public static List<Context> forSopClasses(Collection<String> sopClassUIDs) {
    return forSopClasses(sopClassUIDs, MAX_STORAGE_CONTEXTS);
  }

  /**
   * Builds the offer for the objects of known SOP classes, then spends the contexts they leave on
   * another offer. An archive that reports the classes of a study incompletely thus still finds the
   * other classes of the static list.
   *
   * @param sopClassUIDs the storage SOP classes of the objects to retrieve
   * @param others the contexts to add for the other SOP classes, in the order of priority
   * @return the contexts, at most {@link #MAX_STORAGE_CONTEXTS}
   */
  public static List<Context> forSopClasses(Collection<String> sopClassUIDs, List<Context> others) {
    List<Context> contexts = new ArrayList<>(forSopClasses(sopClassUIDs));
    Set<String> known = new HashSet<>();
    contexts.forEach(c -> known.add(c.cuid()));
    for (Context other : others) {
      if (contexts.size() >= MAX_STORAGE_CONTEXTS) {
        break;
      }
      if (!known.contains(other.cuid())) {
        contexts.add(other);
      }
    }
    return contexts;
  }

  static List<Context> forSopClasses(Collection<String> sopClassUIDs, int maxContexts) {
    Map<String, List<List<String>>> groups = new LinkedHashMap<>();
    for (String cuid : sopClassUIDs) {
      if (cuid != null && !cuid.isBlank()) {
        groups.computeIfAbsent(cuid.trim(), StorageOffer::transferSyntaxGroups);
      }
    }
    return allocate(groups, maxContexts);
  }

  /**
   * Transfer syntax groups of a SOP class by decreasing priority. The same list serves the classes
   * that hold no pixel data: the contexts they do not need cost nothing as long as the limit is not
   * reached, and a class added to the standard needs no change here.
   */
  static List<List<String>> transferSyntaxGroups(String cuid) {
    List<List<String>> groups = new ArrayList<>();
    if (VIDEO_CLASSES.contains(cuid)) {
      VIDEO_SYNTAXES.forEach(ts -> groups.add(List.of(ts)));
      groups.add(List.of(UID.JPEGBaseline8Bit));
      UNCOMPRESSED.forEach(ts -> groups.add(List.of(ts)));
    } else {
      UNCOMPRESSED.forEach(ts -> groups.add(List.of(ts)));
      IMAGE_SYNTAXES.forEach(ts -> groups.add(List.of(ts)));
      VIDEO_SYNTAXES.forEach(ts -> groups.add(List.of(ts)));
    }
    return groups;
  }

  /** Serves the classes in turn until the limit is reached. */
  private static List<Context> allocate(Map<String, List<List<String>>> groups, int maxContexts) {
    List<Context> contexts = new ArrayList<>();
    int total = groups.values().stream().mapToInt(List::size).sum();
    int depth = groups.values().stream().mapToInt(List::size).max().orElse(0);
    for (int level = 0; level < depth && contexts.size() < maxContexts; level++) {
      for (var entry : groups.entrySet()) {
        if (level < entry.getValue().size() && contexts.size() < maxContexts) {
          contexts.add(new Context(entry.getKey(), entry.getValue().get(level)));
        }
      }
    }
    if (total > contexts.size()) {
      LOGGER.warn(
          "{} storage presentation contexts for {} SOP classes exceed the limit of an association:"
              + " the last {} are not offered",
          total,
          groups.size(),
          total - contexts.size());
    }
    return contexts;
  }

  /** Keeps the entries in the order of the file, which is the priority of the SOP classes. */
  private static final class OrderedProperties extends Properties {
    private final transient Map<String, String> entries = new LinkedHashMap<>();

    @Override
    public synchronized Object put(Object key, Object value) {
      entries.put(String.valueOf(key), String.valueOf(value));
      return super.put(key, value);
    }

    @Override
    public synchronized boolean equals(Object o) {
      return super.equals(o);
    }

    @Override
    public synchronized int hashCode() {
      return super.hashCode();
    }
  }
}
