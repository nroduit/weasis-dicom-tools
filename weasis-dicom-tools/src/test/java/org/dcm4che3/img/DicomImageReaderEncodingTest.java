/*
 * Copyright (c) 2026 Weasis Team and other contributors.
 *
 * This program and the accompanying materials are made available under the terms of the Eclipse
 * Public License 2.0 which is available at https://www.eclipse.org/legal/epl-2.0, or the Apache
 * License, Version 2.0 which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 */
package org.dcm4che3.img;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.zip.Deflater;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.metadata.IIOMetadataNode;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Fragments;
import org.dcm4che3.data.Tag;
import org.dcm4che3.data.UID;
import org.dcm4che3.data.VR;
import org.dcm4che3.img.stream.DicomFileInputStream;
import org.dcm4che3.io.DicomInputStream;
import org.dcm4che3.io.DicomInputStream.IncludeBulkData;
import org.dcm4che3.io.DicomOutputStream;
import org.dcm4che3.util.UIDUtils;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator.ReplaceUnderscores;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.weasis.opencv.data.PlanarImage;
import org.weasis.opencv.natives.NativeLibrary;

/** Reads files whose encoding follows the less common rules of PS3.5 (sections 8 and A.4). */
@DisplayNameGeneration(ReplaceUnderscores.class)
class DicomImageReaderEncodingTest {

  private static final int ROWS = 16;
  private static final int COLUMNS = 16;

  @TempDir Path tempDir;

  @BeforeAll
  static void loadNativeLib() {
    NativeLibrary.loadLibraryFromLibraryName();
  }

  private static Attributes image(
      int frames,
      int samples,
      int allocated,
      int stored,
      int highBit,
      boolean signed,
      String photometric) {
    var attrs = new Attributes();
    attrs.setString(Tag.SOPClassUID, VR.UI, UID.SecondaryCaptureImageStorage);
    attrs.setString(Tag.SOPInstanceUID, VR.UI, UIDUtils.createUID());
    attrs.setString(Tag.SeriesInstanceUID, VR.UI, UIDUtils.createUID());
    attrs.setInt(Tag.Rows, VR.US, ROWS);
    attrs.setInt(Tag.Columns, VR.US, COLUMNS);
    if (frames > 1) {
      attrs.setInt(Tag.NumberOfFrames, VR.IS, frames);
    }
    attrs.setInt(Tag.SamplesPerPixel, VR.US, samples);
    if (samples > 1) {
      attrs.setInt(Tag.PlanarConfiguration, VR.US, 0);
    }
    attrs.setString(Tag.PhotometricInterpretation, VR.CS, photometric);
    attrs.setInt(Tag.BitsAllocated, VR.US, allocated);
    attrs.setInt(Tag.BitsStored, VR.US, stored);
    attrs.setInt(Tag.HighBit, VR.US, highBit);
    attrs.setInt(Tag.PixelRepresentation, VR.US, signed ? 1 : 0);
    return attrs;
  }

  private Path write(String name, Attributes attrs, String tsuid) throws IOException {
    Path file = tempDir.resolve(name);
    try (var dos = new DicomOutputStream(file.toFile())) {
      dos.writeDataset(attrs.createFileMetaInformation(tsuid), attrs);
    }
    return file;
  }

  private static byte[] littleEndian(short[] values) {
    var buffer = ByteBuffer.allocate(values.length * 2).order(ByteOrder.LITTLE_ENDIAN);
    buffer.asShortBuffer().put(values);
    return buffer.array();
  }

  private static List<double[]> readFrames(Path file) throws IOException {
    var reader = new DicomImageReader(new DicomImageReaderSpi());
    try (var dis = new DicomFileInputStream(file)) {
      reader.setInput(dis);
      List<double[]> frames = new ArrayList<>();
      for (int i = 0; i < reader.getNumImages(true); i++) {
        PlanarImage img = reader.getPlanarImage(i, null);
        Mat values = new Mat();
        img.toMat().convertTo(values, CvType.CV_64FC(img.channels()));
        double[] v = new double[(int) values.total() * img.channels()];
        values.get(0, 0, v);
        frames.add(v);
        img.release();
      }
      return frames;
    } finally {
      reader.dispose();
    }
  }

  private static double[] repeat(double value) {
    double[] v = new double[ROWS * COLUMNS];
    Arrays.fill(v, value);
    return v;
  }

  @Test
  void native_bits_above_high_bit_are_not_part_of_the_value() throws IOException {
    var attrs = image(1, 1, 16, 12, 11, false, "MONOCHROME2");
    short[] pixels = new short[ROWS * COLUMNS];
    Arrays.fill(pixels, (short) 0xF123);
    attrs.setBytes(Tag.PixelData, VR.OW, littleEndian(pixels));

    var frames = readFrames(write("upper.dcm", attrs, UID.ExplicitVRLittleEndian));

    assertArrayEquals(repeat(0x123), frames.get(0));
  }

  @Test
  void native_signed_values_under_a_high_bit_above_bits_stored() throws IOException {
    var attrs = image(1, 1, 16, 12, 14, true, "MONOCHROME2");
    short[] pixels = new short[ROWS * COLUMNS];
    Arrays.fill(pixels, (short) ((-300 & 0xFFF) << 3));
    attrs.setBytes(Tag.PixelData, VR.OW, littleEndian(pixels));

    var frames = readFrames(write("high-bit.dcm", attrs, UID.ExplicitVRLittleEndian));

    assertArrayEquals(repeat(-300), frames.get(0));
  }

  @Test
  void native_signed_8_bit_values_keep_their_sign() throws IOException {
    var attrs = image(1, 1, 8, 8, 7, true, "MONOCHROME2");
    byte[] pixels = new byte[ROWS * COLUMNS];
    Arrays.fill(pixels, (byte) -100);
    attrs.setBytes(Tag.PixelData, VR.OB, pixels);

    var frames = readFrames(write("signed8.dcm", attrs, UID.ExplicitVRLittleEndian));

    assertArrayEquals(repeat(-100), frames.get(0));
  }

  @Test
  void each_frame_of_a_deflated_multi_frame_file_is_read() throws IOException {
    var attrs = image(3, 1, 8, 8, 7, false, "MONOCHROME2");
    byte[] pixels = new byte[3 * ROWS * COLUMNS];
    for (int f = 0; f < 3; f++) {
      Arrays.fill(pixels, f * ROWS * COLUMNS, (f + 1) * ROWS * COLUMNS, (byte) (10 * (f + 1)));
    }
    attrs.setBytes(Tag.PixelData, VR.OB, pixels);

    var frames = readFrames(write("deflate.dcm", attrs, UID.DeflatedExplicitVRLittleEndian));

    assertEquals(3, frames.size());
    for (int f = 0; f < 3; f++) {
      assertArrayEquals(repeat(10.0 * (f + 1)), frames.get(f), "frame " + f);
    }
  }

  private Path multiFrameSource(int samples) throws IOException {
    int frames = 2;
    var attrs =
        samples == 1
            ? image(frames, 1, 16, 16, 15, false, "MONOCHROME2")
            : image(frames, 3, 8, 8, 7, false, "RGB");
    int length = ROWS * COLUMNS * samples;
    if (samples == 1) {
      short[] pixels = new short[frames * length];
      for (int i = 0; i < pixels.length; i++) {
        pixels[i] = (short) (i * 97 + (i / length) * 1000);
      }
      attrs.setBytes(Tag.PixelData, VR.OW, littleEndian(pixels));
    } else {
      byte[] pixels = new byte[frames * length];
      for (int i = 0; i < pixels.length; i++) {
        pixels[i] = (byte) ((i % COLUMNS) * 8 + (i / length) * 60);
      }
      attrs.setBytes(Tag.PixelData, VR.OB, pixels);
    }
    return write("source-" + samples + ".dcm", attrs, UID.ExplicitVRLittleEndian);
  }

  /** Rewrites a file with each frame split over two fragments, with or without offset table. */
  private Path splitFragments(Path compressed, boolean offsetTable) throws IOException {
    Attributes attrs;
    Attributes fmi;
    try (var dis = new DicomInputStream(compressed.toFile())) {
      dis.setIncludeBulkData(IncludeBulkData.YES);
      fmi = dis.readFileMetaInformation();
      attrs = dis.readDataset();
    }
    var source = (Fragments) attrs.getValue(Tag.PixelData);
    List<byte[]> items = new ArrayList<>();
    var offsets = ByteBuffer.allocate(4 * (source.size() - 1)).order(ByteOrder.LITTLE_ENDIAN);
    int position = 0;
    for (int i = 1; i < source.size(); i++) {
      byte[] frame = (byte[]) source.get(i);
      int half = (frame.length / 4) * 2; // fragments have an even length
      offsets.putInt(position);
      items.add(Arrays.copyOfRange(frame, 0, half));
      items.add(Arrays.copyOfRange(frame, half, frame.length));
      position += 16 + frame.length;
    }
    Fragments split = attrs.newFragments(Tag.PixelData, VR.OB, items.size() + 1);
    split.add(offsetTable ? offsets.array() : new byte[0]);
    items.forEach(split::add);
    String name = compressed.getFileName() + (offsetTable ? "-split.dcm" : "-split-no-bot.dcm");
    return write(name, attrs, fmi.getString(Tag.TransferSyntaxUID));
  }

  @ParameterizedTest
  @ValueSource(strings = {UID.JPEGXLLossless, UID.JPEG2000Lossless, UID.JPEGBaseline8Bit})
  void frames_split_over_several_fragments_are_joined(String tsuid) throws IOException {
    Path source = multiFrameSource(UID.JPEGBaseline8Bit.equals(tsuid) ? 3 : 1);
    Path compressed =
        Transcoder.dcm2dcm(source, tempDir.resolve(tsuid + ".dcm"), new DicomTranscodeParam(tsuid));
    var expected = readFrames(compressed);

    for (boolean offsetTable : new boolean[] {true, false}) {
      var frames = readFrames(splitFragments(compressed, offsetTable));
      assertEquals(2, frames.size());
      for (int f = 0; f < 2; f++) {
        assertArrayEquals(expected.get(f), frames.get(f), "frame " + f + ", BOT " + offsetTable);
      }
    }
  }

  /** A baseline JPEG stream coded as RGB: Adobe APP14 marker with transform 0, no JFIF. */
  private static byte[] rgbCodedJpeg(BufferedImage image) throws IOException {
    ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
    try {
      ImageWriteParam param = writer.getDefaultWriteParam();
      param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
      param.setCompressionQuality(1f);
      IIOMetadata metadata = writer.getDefaultImageMetadata(new ImageTypeSpecifier(image), param);
      String format = "javax_imageio_jpeg_image_1.0";
      var root = (IIOMetadataNode) metadata.getAsTree(format);
      var variety = (IIOMetadataNode) root.getElementsByTagName("JPEGvariety").item(0);
      while (variety.hasChildNodes()) {
        variety.removeChild(variety.getFirstChild());
      }
      var markers = (IIOMetadataNode) root.getElementsByTagName("markerSequence").item(0);
      var adobe = new IIOMetadataNode("app14Adobe");
      adobe.setAttribute("version", "100");
      adobe.setAttribute("flags0", "0");
      adobe.setAttribute("flags1", "0");
      adobe.setAttribute("transform", "0");
      markers.insertBefore(adobe, markers.getFirstChild());
      metadata.setFromTree(format, root);
      var out = new ByteArrayOutputStream();
      try (var ios = new MemoryCacheImageOutputStream(out)) {
        writer.setOutput(ios);
        writer.write(null, new IIOImage(image, null, metadata), param);
      }
      byte[] bytes = out.toByteArray();
      return bytes.length % 2 == 0 ? bytes : Arrays.copyOf(bytes, bytes.length + 1);
    } finally {
      writer.dispose();
    }
  }

  @Test
  void a_jpeg_stream_coded_as_rgb_under_a_ybr_header_is_not_converted_again() throws IOException {
    var rgb = new BufferedImage(COLUMNS, ROWS, BufferedImage.TYPE_3BYTE_BGR);
    for (int y = 0; y < ROWS; y++) {
      for (int x = 0; x < COLUMNS; x++) {
        rgb.setRGB(x, y, (200 << 16) | ((x * 12) << 8) | 40);
      }
    }
    var attrs = image(1, 3, 8, 8, 7, false, "YBR_FULL_422");
    Fragments fragments = attrs.newFragments(Tag.PixelData, VR.OB, 2);
    fragments.add(new byte[0]);
    fragments.add(rgbCodedJpeg(rgb));

    double[] values = readFrames(write("rgb-coded.dcm", attrs, UID.JPEGBaseline8Bit)).get(0);

    // OpenCV gives the samples in BGR order
    double maxDifference = 0;
    for (int i = 0; i < ROWS * COLUMNS; i++) {
      int argb = rgb.getRGB(i % COLUMNS, i / COLUMNS);
      maxDifference = Math.max(maxDifference, Math.abs(values[3 * i + 2] - ((argb >> 16) & 0xFF)));
      maxDifference = Math.max(maxDifference, Math.abs(values[3 * i + 1] - ((argb >> 8) & 0xFF)));
      maxDifference = Math.max(maxDifference, Math.abs(values[3 * i] - (argb & 0xFF)));
    }
    assertTrue(maxDifference <= 8, "largest difference " + maxDifference);
  }

  private static byte[] deflateRaw(byte[] data) {
    var deflater = new Deflater(Deflater.BEST_COMPRESSION, true);
    try {
      deflater.setInput(data);
      deflater.finish();
      var out = new ByteArrayOutputStream();
      byte[] chunk = new byte[4096];
      while (!deflater.finished()) {
        out.write(chunk, 0, deflater.deflate(chunk));
      }
      byte[] bytes = out.toByteArray();
      return bytes.length % 2 == 0 ? bytes : Arrays.copyOf(bytes, bytes.length + 1);
    } finally {
      deflater.end();
    }
  }

  /** Rewrites a native file under a syntax that encapsulates its frames, one fragment each. */
  private Path encapsulateNative(Path source, String tsuid) throws IOException {
    Attributes attrs;
    try (var dis = new DicomInputStream(source.toFile())) {
      dis.setIncludeBulkData(IncludeBulkData.YES);
      attrs = dis.readDataset();
    }
    byte[] pixels = attrs.getBytes(Tag.PixelData);
    int frames = attrs.getInt(Tag.NumberOfFrames, 1);
    int length = pixels.length / frames;
    Fragments fragments = attrs.newFragments(Tag.PixelData, VR.OB, frames + 1);
    fragments.add(new byte[0]);
    for (int f = 0; f < frames; f++) {
      byte[] frame = Arrays.copyOfRange(pixels, f * length, (f + 1) * length);
      fragments.add(UID.DeflatedImageFrameCompression.equals(tsuid) ? deflateRaw(frame) : frame);
    }
    return write(source.getFileName() + "-" + tsuid + ".dcm", attrs, tsuid);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        UID.EncapsulatedUncompressedExplicitVRLittleEndian,
        UID.DeflatedImageFrameCompression
      })
  void frames_of_an_encapsulated_native_syntax_are_read(String tsuid) throws IOException {
    for (int samples : new int[] {1, 3}) {
      Path source = multiFrameSource(samples);
      var expected = readFrames(source);

      var frames = readFrames(encapsulateNative(source, tsuid));

      assertEquals(2, frames.size());
      for (int f = 0; f < 2; f++) {
        assertArrayEquals(expected.get(f), frames.get(f), "samples " + samples + ", frame " + f);
      }
    }
  }

  @Test
  void planar_frames_of_an_encapsulated_native_syntax_keep_their_layout() throws IOException {
    var attrs = image(1, 3, 8, 8, 7, false, "RGB");
    attrs.setInt(Tag.PlanarConfiguration, VR.US, 1);
    byte[] pixels = new byte[3 * ROWS * COLUMNS];
    for (int c = 0; c < 3; c++) {
      Arrays.fill(pixels, c * ROWS * COLUMNS, (c + 1) * ROWS * COLUMNS, (byte) (50 * (c + 1)));
    }
    attrs.setBytes(Tag.PixelData, VR.OB, pixels);
    Path source = write("planar.dcm", attrs, UID.ExplicitVRLittleEndian);

    var frames =
        readFrames(encapsulateNative(source, UID.EncapsulatedUncompressedExplicitVRLittleEndian));

    // OpenCV gives the samples in BGR order
    double[] values = frames.get(0);
    assertArrayEquals(new double[] {150, 100, 50}, Arrays.copyOf(values, 3));
  }

  @Test
  void planar_configuration_on_a_single_sample_does_not_read_three_planes() throws IOException {
    var attrs = image(1, 1, 8, 8, 7, false, "MONOCHROME2");
    attrs.setInt(Tag.PlanarConfiguration, VR.US, 1);
    byte[] pixels = new byte[ROWS * COLUMNS];
    Arrays.fill(pixels, (byte) 77);
    attrs.setBytes(Tag.PixelData, VR.OB, pixels);

    var frames = readFrames(write("planar-mono.dcm", attrs, UID.ExplicitVRLittleEndian));

    assertArrayEquals(repeat(77), frames.get(0));
  }

  @Test
  void one_bit_pixels_of_a_big_endian_file_are_read_least_significant_bit_first()
      throws IOException {
    var attrs = image(1, 1, 1, 1, 0, false, "MONOCHROME2");
    // 16 x 16 pixels: the first pixel of each byte set (0x01), the others clear
    byte[] packed = new byte[ROWS * COLUMNS / 8];
    Arrays.fill(packed, (byte) 0x01);
    attrs.setBytes(Tag.PixelData, VR.OB, packed);
    double[] expected = new double[ROWS * COLUMNS];
    for (int i = 0; i < expected.length; i += 8) {
      expected[i] = 1;
    }

    for (String tsuid : new String[] {UID.ExplicitVRLittleEndian, UID.ExplicitVRBigEndian}) {
      var frames = readFrames(write("bits-" + tsuid + ".dcm", attrs, tsuid));
      assertArrayEquals(expected, frames.get(0), tsuid);
    }
  }
}
