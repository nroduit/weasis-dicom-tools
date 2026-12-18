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
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicInteger;
import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Tag;
import org.dcm4che3.data.UID;
import org.dcm4che3.data.VR;
import org.dcm4che3.io.DicomInputStream;
import org.dcm4che3.net.ApplicationEntity;
import org.dcm4che3.net.Association;
import org.dcm4che3.net.Commands;
import org.dcm4che3.net.Connection;
import org.dcm4che3.net.DataWriterAdapter;
import org.dcm4che3.net.Device;
import org.dcm4che3.net.Dimse;
import org.dcm4che3.net.DimseRSPHandler;
import org.dcm4che3.net.Status;
import org.dcm4che3.net.TransferCapability;
import org.dcm4che3.net.pdu.PresentationContext;
import org.dcm4che3.net.service.AbstractDicomService;
import org.dcm4che3.net.service.DicomServiceRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.weasis.dicom.param.DicomNode;
import org.weasis.dicom.param.DicomParam;
import org.weasis.dicom.param.DicomProgress;
import org.weasis.dicom.param.DicomState;

/**
 * C-GET against an archive that cannot transcode: it sends a compressed object only through a
 * presentation context accepted with the SOP class and the transfer syntax the object is stored
 * with, and fails the sub-operation otherwise. Like any archive it converts between the two
 * uncompressed little endian encodings. What comes back therefore tells what the association
 * offered.
 */
class CGetStorageOfferTest {

  private static final String SCP_AET = "OFFER-SCP";
  private static final DicomNode CALLING_NODE = new DicomNode("OFFER-SCU");
  private static final String STUDY_UID = "1.2.826.0.1.3680043.2.1125.8.1";

  /** An object of the archive. */
  private record Stored(String cuid, String tsuid) {}

  private static final List<Stored> ARCHIVE = new CopyOnWriteArrayList<>();

  private static final List<String> UNCOMPRESSED =
      List.of(UID.ExplicitVRLittleEndian, UID.ImplicitVRLittleEndian);

  private static Device scpDevice;
  private static ExecutorService scpExecutor;
  private static ScheduledExecutorService scpScheduledExecutor;
  private static DicomNode scpNode;

  @TempDir Path storageDir;

  @BeforeAll
  static void startScp() throws Exception {
    int port;
    try (var socket = new ServerSocket(0)) {
      port = socket.getLocalPort();
    }
    var conn = new Connection(null, "localhost", port);
    scpDevice = new Device("offer-scp");
    scpDevice.addConnection(conn);
    var ae = new ApplicationEntity(SCP_AET);
    ae.setAssociationAcceptor(true);
    ae.addConnection(conn);
    ae.addTransferCapability(new TransferCapability(null, "*", TransferCapability.Role.SCP, "*"));
    ae.addTransferCapability(new TransferCapability(null, "*", TransferCapability.Role.SCU, "*"));
    scpDevice.addApplicationEntity(ae);

    var registry = new DicomServiceRegistry();
    registry.addDicomService(new NoTranscodingGetSCP());
    scpDevice.setDimseRQHandler(registry);

    scpExecutor = Executors.newCachedThreadPool();
    scpScheduledExecutor = Executors.newSingleThreadScheduledExecutor();
    scpDevice.setExecutor(scpExecutor);
    scpDevice.setScheduledExecutor(scpScheduledExecutor);
    scpDevice.bindConnections();

    scpNode = new DicomNode(SCP_AET, "localhost", port);
  }

  @AfterAll
  static void stopScp() {
    if (scpDevice != null) {
      scpDevice.unbindConnections();
    }
    if (scpExecutor != null) {
      scpExecutor.shutdownNow();
    }
    if (scpScheduledExecutor != null) {
      scpScheduledExecutor.shutdownNow();
    }
  }

  @BeforeEach
  void reset() {
    ARCHIVE.clear();
  }

  private DicomState retrieve(DicomProgress progress, List<String> sopClassUIDs) {
    return CGet.process(
        null,
        CALLING_NODE,
        scpNode,
        progress,
        storageDir,
        null,
        sopClassUIDs,
        new DicomParam(Tag.StudyInstanceUID, STUDY_UID));
  }

  private String receivedTransferSyntax(int index) throws IOException {
    Path file = storageDir.resolve(STUDY_UID + "." + index);
    assertTrue(Files.isRegularFile(file), "Object " + index + " was not received");
    try (var in = new DicomInputStream(file.toFile())) {
      return in.readFileMetaInformation().getString(Tag.TransferSyntaxUID);
    }
  }

  @Test
  void the_default_list_brings_the_classes_it_used_to_leave_out() throws IOException {
    ARCHIVE.add(new Stored(UID.BreastTomosynthesisImageStorage, UID.ExplicitVRLittleEndian));
    ARCHIVE.add(new Stored(UID.ComprehensiveSRStorage, UID.ImplicitVRLittleEndian));
    ARCHIVE.add(new Stored(UID.SegmentationStorage, UID.ExplicitVRLittleEndian));
    var progress = new DicomProgress();

    DicomState state = retrieve(progress, null);

    assertEquals(Status.Success, state.getStatus(), state.getMessage());
    assertEquals(0, progress.getNumberOfFailedSuboperations());
    assertEquals(UID.ExplicitVRLittleEndian, receivedTransferSyntax(1));
    // The two uncompressed encodings share a context, of which the archive accepted one
    assertTrue(UNCOMPRESSED.contains(receivedTransferSyntax(2)));
    assertEquals(UID.ExplicitVRLittleEndian, receivedTransferSyntax(3));
  }

  @Test
  void the_default_list_brings_a_compressed_object_as_it_is_stored() throws IOException {
    ARCHIVE.add(new Stored(UID.CTImageStorage, UID.JPEGLosslessSV1));
    ARCHIVE.add(new Stored(UID.BreastTomosynthesisImageStorage, UID.JPEG2000Lossless));
    ARCHIVE.add(new Stored(UID.UltrasoundMultiFrameImageStorage, UID.JPEGBaseline8Bit));
    ARCHIVE.add(new Stored(UID.VideoEndoscopicImageStorage, UID.MPEG4HP41));
    var progress = new DicomProgress();

    DicomState state = retrieve(progress, null);

    assertEquals(Status.Success, state.getStatus(), state.getMessage());
    assertEquals(UID.JPEGLosslessSV1, receivedTransferSyntax(1));
    assertEquals(UID.JPEG2000Lossless, receivedTransferSyntax(2));
    assertEquals(UID.JPEGBaseline8Bit, receivedTransferSyntax(3));
    assertEquals(UID.MPEG4HP41, receivedTransferSyntax(4));
  }

  @Test
  void the_default_list_cannot_hold_every_class_and_syntax() {
    // 127 contexts do not cover a rare compression of a common class, nor a rare class
    ARCHIVE.add(new Stored(UID.CTImageStorage, UID.JPEGLSLossless));
    ARCHIVE.add(new Stored(UID.PhotoacousticImageStorage, UID.ExplicitVRLittleEndian));
    var progress = new DicomProgress();

    DicomState state = retrieve(progress, null);

    assertEquals(Status.OneOrMoreFailures, state.getStatus(), state.getMessage());
    assertEquals(2, progress.getNumberOfFailedSuboperations());
    assertFalse(Files.exists(storageDir.resolve(STUDY_UID + ".1")));
  }

  @Test
  void known_sop_classes_bring_any_class_in_any_syntax() throws IOException {
    ARCHIVE.add(new Stored(UID.CTImageStorage, UID.JPEGLSLossless));
    ARCHIVE.add(new Stored(UID.PhotoacousticImageStorage, UID.HTJ2KLossless));
    ARCHIVE.add(new Stored(UID.CTImageStorage, UID.JPEGXLLossless));
    ARCHIVE.add(new Stored(UID.VideoPhotographicImageStorage, UID.HEVCMP51));
    ARCHIVE.add(new Stored(UID.EnhancedSRStorage, UID.ImplicitVRLittleEndian));
    var progress = new DicomProgress();

    DicomState state = retrieve(progress, ARCHIVE.stream().map(Stored::cuid).distinct().toList());

    assertEquals(Status.Success, state.getStatus(), state.getMessage());
    assertEquals(0, progress.getNumberOfFailedSuboperations());
    assertEquals(UID.JPEGLSLossless, receivedTransferSyntax(1));
    assertEquals(UID.HTJ2KLossless, receivedTransferSyntax(2));
    assertEquals(UID.JPEGXLLossless, receivedTransferSyntax(3));
    assertEquals(UID.HEVCMP51, receivedTransferSyntax(4));
    assertEquals(UID.ImplicitVRLittleEndian, receivedTransferSyntax(5));
  }

  @Test
  void a_class_the_archive_did_not_announce_still_comes_through_the_default_list()
      throws IOException {
    ARCHIVE.add(new Stored(UID.CTImageStorage, UID.JPEGLSLossless));
    ARCHIVE.add(new Stored(UID.MRImageStorage, UID.JPEGLosslessSV1));
    var progress = new DicomProgress();

    DicomState state = retrieve(progress, List.of(UID.CTImageStorage));

    assertEquals(Status.Success, state.getStatus(), state.getMessage());
    assertEquals(UID.JPEGLSLossless, receivedTransferSyntax(1));
    assertEquals(UID.JPEGLosslessSV1, receivedTransferSyntax(2));
  }

  /** Sends the objects of {@link #ARCHIVE}, each in the transfer syntax it is stored with. */
  private static class NoTranscodingGetSCP extends AbstractDicomService {

    NoTranscodingGetSCP() {
      super(UID.StudyRootQueryRetrieveInformationModelGet);
    }

    @Override
    protected void onDimseRQ(
        Association as, PresentationContext pc, Dimse dimse, Attributes cmd, Attributes keys) {
      as.getApplicationEntity().getDevice().execute(() -> retrieve(as, pc, cmd, keys));
    }

    private void retrieve(Association as, PresentationContext pc, Attributes cmd, Attributes keys) {
      var failed = new AtomicInteger();
      var completed = new AtomicInteger();
      String studyUID = keys.getString(Tag.StudyInstanceUID);
      int index = 0;
      for (Stored stored : ARCHIVE) {
        var iuid = studyUID + "." + ++index;
        String tsuid = selectTransferSyntax(as, stored);
        if (tsuid == null) {
          failed.incrementAndGet();
          continue;
        }
        var rspHandler =
            new DimseRSPHandler(as.nextMessageID()) {
              @Override
              public void onDimseRSP(Association as, Attributes cmd, Attributes data) {
                super.onDimseRSP(as, cmd, data);
                if (cmd.getInt(Tag.Status, -1) == Status.Success) {
                  completed.incrementAndGet();
                } else {
                  failed.incrementAndGet();
                }
              }
            };
        try {
          as.cstore(
              stored.cuid(),
              iuid,
              0,
              new DataWriterAdapter(newInstance(studyUID, stored.cuid(), iuid)),
              tsuid,
              rspHandler);
          as.waitForOutstandingRSP();
        } catch (Exception e) {
          failed.incrementAndGet();
        }
      }
      var rsp =
          Commands.mkCGetRSP(cmd, failed.get() > 0 ? Status.OneOrMoreFailures : Status.Success);
      rsp.setInt(Tag.NumberOfCompletedSuboperations, VR.US, completed.get());
      rsp.setInt(Tag.NumberOfFailedSuboperations, VR.US, failed.get());
      as.tryWriteDimseRSP(pc, rsp);
    }

    private static String selectTransferSyntax(Association as, Stored stored) {
      var accepted = as.getTransferSyntaxesFor(stored.cuid());
      if (accepted.contains(stored.tsuid())) {
        return stored.tsuid();
      }
      if (UNCOMPRESSED.contains(stored.tsuid())) {
        return UNCOMPRESSED.stream().filter(accepted::contains).findFirst().orElse(null);
      }
      return null;
    }

    private static Attributes newInstance(String studyUID, String cuid, String iuid) {
      var attrs = new Attributes();
      attrs.setString(Tag.SOPClassUID, VR.UI, cuid);
      attrs.setString(Tag.SOPInstanceUID, VR.UI, iuid);
      attrs.setString(Tag.StudyInstanceUID, VR.UI, studyUID);
      attrs.setString(Tag.SeriesInstanceUID, VR.UI, studyUID + ".0");
      return attrs;
    }
  }
}
