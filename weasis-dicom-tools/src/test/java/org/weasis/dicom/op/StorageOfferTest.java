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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.dcm4che3.data.UID;
import org.dcm4che3.tool.getscu.GetSCU;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.weasis.dicom.op.StorageOffer.Context;

class StorageOfferTest {

  private static final List<String> UNCOMPRESSED =
      List.of(UID.ExplicitVRLittleEndian, UID.ImplicitVRLittleEndian);

  private static Map<String, Long> countByClass(List<Context> contexts) {
    return contexts.stream().collect(Collectors.groupingBy(Context::cuid, Collectors.counting()));
  }

  @Nested
  class Default_list {

    @Test
    void fits_in_one_association_without_dropping_a_context() throws IOException {
      List<Context> contexts = StorageOffer.load(null);

      // The file states its own count: a context added over the limit would be dropped silently
      assertEquals(StorageOffer.MAX_STORAGE_CONTEXTS, contexts.size());
      assertEquals(80, countByClass(contexts).size());
    }

    @Test
    void resolves_every_name_to_a_uid() throws IOException {
      for (Context context : StorageOffer.load(null)) {
        assertTrue(Character.isDigit(context.cuid().charAt(0)), context.cuid());
        assertFalse(context.tsuids().isEmpty());
        context.tsuids().forEach(ts -> assertTrue(ts.startsWith("1.2.840.10008.1.2"), ts));
      }
    }

    @Test
    void offers_the_classes_the_former_list_left_out() throws IOException {
      Map<String, Long> classes = countByClass(StorageOffer.load(null));

      assertTrue(classes.containsKey(UID.BreastTomosynthesisImageStorage));
      assertTrue(classes.containsKey(UID.MultiFrameTrueColorSecondaryCaptureImageStorage));
      assertTrue(classes.containsKey(UID.ComprehensiveSRStorage));
      assertTrue(classes.containsKey(UID.SegmentationStorage));
      assertTrue(classes.containsKey(UID.RTDoseStorage));
    }

    @Test
    void offers_a_compressed_syntax_in_its_own_context() throws IOException {
      List<Context> ct =
          StorageOffer.load(null).stream()
              .filter(c -> UID.CTImageStorage.equals(c.cuid()))
              .toList();

      assertEquals(3, ct.size());
      assertTrue(ct.contains(new Context(UID.CTImageStorage, UNCOMPRESSED)));
      assertTrue(ct.contains(new Context(UID.CTImageStorage, List.of(UID.JPEGLosslessSV1))));
      assertTrue(ct.contains(new Context(UID.CTImageStorage, List.of(UID.JPEG2000Lossless))));
    }
  }

  @Nested
  class File_format {

    @Test
    void semicolon_separates_contexts_and_comma_shares_one(@TempDir Path dir) throws IOException {
      Path file = dir.resolve("store-tcs.properties");
      Files.writeString(
          file,
          """
          # comment
          CTImageStorage:ExplicitVRLittleEndian,ImplicitVRLittleEndian;JPEGLosslessSV1
          1.2.840.10008.5.1.4.1.1.4:\\
          1.2.840.10008.1.2
          """);

      List<Context> contexts = StorageOffer.load(file.toUri().toURL());

      assertEquals(
          List.of(
              new Context(UID.CTImageStorage, UNCOMPRESSED),
              new Context(UID.MRImageStorage, List.of(UID.ImplicitVRLittleEndian)),
              new Context(UID.CTImageStorage, List.of(UID.JPEGLosslessSV1))),
          contexts);
    }

    @Test
    void an_unknown_name_discards_its_entry_only() {
      Map<String, String> entries = new LinkedHashMap<>();
      entries.put("NotAStorageClass", "ImplicitVRLittleEndian");
      entries.put("MRImageStorage", "NotATransferSyntax");
      entries.put("CTImageStorage", "ImplicitVRLittleEndian");

      List<Context> contexts = StorageOffer.fromEntries(entries);

      assertEquals(
          List.of(new Context(UID.CTImageStorage, List.of(UID.ImplicitVRLittleEndian))), contexts);
    }

    @Test
    void a_list_over_the_limit_keeps_the_first_contexts_of_every_class() {
      Map<String, String> entries = new LinkedHashMap<>();
      for (int i = 0; i < 100; i++) {
        entries.put("1.2.3." + i, "ImplicitVRLittleEndian;JPEGLosslessSV1");
      }

      List<Context> contexts = StorageOffer.fromEntries(entries);

      assertEquals(StorageOffer.MAX_STORAGE_CONTEXTS, contexts.size());
      assertEquals(100, countByClass(contexts).size());
    }
  }

  @Nested
  class Known_sop_classes {

    @Test
    void an_image_class_gets_one_context_for_each_compressed_syntax() {
      List<Context> contexts = StorageOffer.forSopClasses(List.of(UID.CTImageStorage));

      assertEquals(List.of(UID.ExplicitVRLittleEndian), contexts.get(0).tsuids());
      assertEquals(List.of(UID.ImplicitVRLittleEndian), contexts.get(1).tsuids());
      for (String ts :
          List.of(
              UID.JPEGBaseline8Bit,
              UID.JPEGLosslessSV1,
              UID.JPEGLSLossless,
              UID.JPEG2000Lossless,
              UID.JPEG2000,
              UID.RLELossless,
              UID.HTJ2KLossless,
              UID.JPEGXLLossless,
              UID.MPEG4HP41)) {
        assertTrue(contexts.contains(new Context(UID.CTImageStorage, List.of(ts))), ts);
      }
      assertTrue(contexts.stream().allMatch(c -> c.tsuids().size() == 1));
    }

    @Test
    void a_video_class_offers_the_video_syntaxes_first() {
      List<Context> contexts = StorageOffer.forSopClasses(List.of(UID.VideoEndoscopicImageStorage));

      assertEquals(List.of(UID.MPEG4HP41), contexts.get(0).tsuids());
      assertEquals(List.of(UID.ImplicitVRLittleEndian), contexts.get(contexts.size() - 1).tsuids());
    }

    @Test
    void blank_and_repeated_classes_are_ignored() {
      List<String> classes = new ArrayList<>();
      classes.add(UID.CTImageStorage);
      classes.add(null);
      classes.add(" ");
      classes.add(UID.CTImageStorage);

      assertEquals(
          StorageOffer.forSopClasses(List.of(UID.CTImageStorage)),
          StorageOffer.forSopClasses(classes));
      assertTrue(StorageOffer.forSopClasses(List.of()).isEmpty());
    }

    @Test
    void the_contexts_left_go_to_the_other_classes_of_the_default_list() throws IOException {
      List<Context> defaults = StorageOffer.load(null);

      List<Context> contexts = StorageOffer.forSopClasses(List.of(UID.CTImageStorage), defaults);

      assertEquals(StorageOffer.MAX_STORAGE_CONTEXTS, contexts.size());
      Map<String, Long> count = countByClass(contexts);
      // The known class keeps its own contexts and takes none of the list
      assertEquals(
          StorageOffer.forSopClasses(List.of(UID.CTImageStorage)).size(),
          count.get(UID.CTImageStorage));
      // Every other class of the list is still offered, uncompressed at least
      assertEquals(80, count.size());
    }

    @Test
    void known_classes_filling_the_association_leave_nothing_to_the_default_list()
        throws IOException {
      List<String> classes = List.of("1.2.3.1", "1.2.3.2", "1.2.3.3", "1.2.3.4");

      List<Context> contexts = StorageOffer.forSopClasses(classes, StorageOffer.load(null));

      assertEquals(StorageOffer.MAX_STORAGE_CONTEXTS, contexts.size());
      assertEquals(4, countByClass(contexts).size());
    }

    @Test
    void many_classes_share_the_contexts_evenly() {
      List<String> classes = new ArrayList<>();
      for (int i = 0; i < 10; i++) {
        classes.add("1.2.3." + i);
      }

      List<Context> contexts = StorageOffer.forSopClasses(classes);

      assertEquals(StorageOffer.MAX_STORAGE_CONTEXTS, contexts.size());
      Map<String, Long> count = countByClass(contexts);
      assertEquals(10, count.size());
      assertTrue(count.values().stream().allMatch(n -> n == 12 || n == 13), count.toString());
      // Every class keeps the uncompressed contexts whatever the limit
      assertEquals(20, contexts.stream().filter(c -> UNCOMPRESSED.containsAll(c.tsuids())).count());
    }
  }

  @Nested
  class Association_limit {

    @Test
    void the_requester_never_holds_more_contexts_than_an_association_carries() throws Exception {
      try (GetSCU getSCU = new GetSCU()) {
        getSCU.setInformationModel(GetSCU.InformationModel.StudyRoot, null, false);
        for (int i = 0; i < 200; i++) {
          getSCU.addOfferedStorageSOPClass("1.2.3." + i, UID.ImplicitVRLittleEndian);
        }

        var rq = getSCU.getAAssociateRQ();
        assertEquals(GetSCU.MAX_PRESENTATION_CONTEXTS, rq.getNumberOfPresentationContexts());
        assertTrue(rq.getPresentationContexts().stream().allMatch(pc -> pc.getPCID() <= 255));
      }
    }
  }
}
