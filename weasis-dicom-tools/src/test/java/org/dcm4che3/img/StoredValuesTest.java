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
import static org.junit.jupiter.api.Assertions.assertSame;

import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Tag;
import org.dcm4che3.data.VR;
import org.dcm4che3.img.stream.ImageDescriptor;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator.ReplaceUnderscores;
import org.junit.jupiter.api.Test;
import org.opencv.core.CvType;
import org.weasis.opencv.data.ImageCV;
import org.weasis.opencv.natives.NativeLibrary;

@DisplayNameGeneration(ReplaceUnderscores.class)
class StoredValuesTest {

  @BeforeAll
  static void loadNativeLib() {
    NativeLibrary.loadLibraryFromLibraryName();
  }

  static ImageDescriptor descriptor(int allocated, int stored, int highBit, boolean signed) {
    var attrs = new Attributes();
    attrs.setInt(Tag.Rows, VR.US, 1);
    attrs.setInt(Tag.Columns, VR.US, 4);
    attrs.setInt(Tag.SamplesPerPixel, VR.US, 1);
    attrs.setString(Tag.PhotometricInterpretation, VR.CS, "MONOCHROME2");
    attrs.setInt(Tag.BitsAllocated, VR.US, allocated);
    attrs.setInt(Tag.BitsStored, VR.US, stored);
    attrs.setInt(Tag.HighBit, VR.US, highBit);
    attrs.setInt(Tag.PixelRepresentation, VR.US, signed ? 1 : 0);
    return new ImageDescriptor(attrs);
  }

  private static ImageCV image(int type, short... values) {
    var img = new ImageCV(1, values.length, type);
    img.put(0, 0, values);
    return img;
  }

  private static ImageCV image8(int type, byte... values) {
    var img = new ImageCV(1, values.length, type);
    img.put(0, 0, values);
    return img;
  }

  private static short[] shorts(ImageCV img) {
    short[] values = new short[(int) img.total()];
    img.get(0, 0, values);
    return values;
  }

  @Test
  void native_bits_above_high_bit_are_masked() {
    var img = image(CvType.CV_16UC1, (short) 0xF123, (short) 0x0FFF, (short) 0x1000, (short) 5);

    var result = StoredValues.normalize(img, descriptor(16, 12, 11, false), true);

    assertEquals(CvType.CV_16UC1, result.type());
    assertArrayEquals(new short[] {0x123, 0xFFF, 0, 5}, shorts(result));
  }

  @Test
  void native_signed_values_are_masked_then_sign_extended() {
    // What the native reader gives for 12-bit signed data with bits set above High Bit
    var img = image(CvType.CV_16SC1, (short) 0xF7FF, (short) 0x1800, (short) -1, (short) 2047);

    var result = StoredValues.normalize(img, descriptor(16, 12, 11, true), true);

    assertEquals(CvType.CV_16SC1, result.type());
    assertArrayEquals(new short[] {2047, -2048, -1, 2047}, shorts(result));
  }

  @Test
  void native_values_under_a_high_bit_above_bits_stored_are_shifted() {
    var img =
        image(CvType.CV_16UC1, (short) (4095 << 3), (short) (1 << 3), (short) 0x8007, (short) 0);

    var result = StoredValues.normalize(img, descriptor(16, 12, 14, false), true);

    assertArrayEquals(new short[] {4095, 1, 0, 0}, shorts(result));
  }

  @Test
  void native_signed_values_under_a_shifted_high_bit_are_read_unsigned_then_extended() {
    var desc = descriptor(16, 12, 14, true);
    var img = image(CvType.CV_16UC1, (short) (0xFFF << 3), (short) (0x800 << 3), (short) (5 << 3));

    var result = StoredValues.normalize(img, desc, true);

    assertEquals(true, StoredValues.needsUnsignedDecoding(desc));
    assertArrayEquals(new short[] {-1, -2048, 5}, shorts(result));
  }

  @Test
  void signed_8_bit_values_become_16_bit_signed() {
    var img = image8(CvType.CV_8UC1, (byte) 0x80, (byte) 0xFF, (byte) 0, (byte) 0x7F);

    var result = StoredValues.normalize(img, descriptor(8, 8, 7, true), true);

    assertEquals(CvType.CV_16SC1, result.type());
    assertArrayEquals(new short[] {-128, -1, 0, 127}, shorts(result));
  }

  @Test
  void compressed_values_beyond_bits_stored_are_clamped() {
    // Lossy decoders overshoot a little: masking 4097 would give 1
    var img = image(CvType.CV_16UC1, (short) 4097, (short) 4170, (short) 0, (short) 4095);

    var result = StoredValues.normalize(img, descriptor(16, 12, 11, false), false);

    assertArrayEquals(new short[] {4095, 4095, 0, 4095}, shorts(result));
  }

  @Test
  void a_signed_stream_under_an_unsigned_header_is_read_as_unsigned() {
    var img = image(CvType.CV_16SC1, (short) -1, (short) -32768, (short) 0, (short) 32767);

    var result = StoredValues.normalize(img, descriptor(16, 16, 15, false), false);

    assertEquals(CvType.CV_16UC1, result.type());
    assertArrayEquals(new short[] {(short) 65535, (short) 32768, 0, 32767}, shorts(result));
  }

  @Test
  void an_unsigned_stream_under_a_signed_header_is_read_as_signed() {
    var img = image(CvType.CV_16UC1, (short) 0xFFFF, (short) 0x0800, (short) 0, (short) 2047);

    var result = StoredValues.normalize(img, descriptor(16, 12, 11, true), false);

    assertEquals(CvType.CV_16SC1, result.type());
    assertArrayEquals(new short[] {-1, -2048, 0, 2047}, shorts(result));
  }

  @Test
  void values_already_in_range_keep_the_same_image() {
    var img = image(CvType.CV_16UC1, (short) 4095, (short) 0, (short) 12, (short) 1);

    assertSame(img, StoredValues.normalize(img, descriptor(16, 12, 11, false), true));
    assertSame(img, StoredValues.normalize(img, descriptor(16, 12, 11, false), false));
  }

  @Test
  void bits_carrying_an_embedded_overlay_are_kept() {
    var attrs = new Attributes();
    attrs.setInt(Tag.Rows, VR.US, 1);
    attrs.setInt(Tag.Columns, VR.US, 2);
    attrs.setInt(Tag.SamplesPerPixel, VR.US, 1);
    attrs.setString(Tag.PhotometricInterpretation, VR.CS, "MONOCHROME2");
    attrs.setInt(Tag.BitsAllocated, VR.US, 16);
    attrs.setInt(Tag.BitsStored, VR.US, 12);
    attrs.setInt(Tag.HighBit, VR.US, 11);
    attrs.setInt(Tag.OverlayRows, VR.US, 1);
    attrs.setInt(Tag.OverlayColumns, VR.US, 2);
    attrs.setInt(Tag.OverlayBitsAllocated, VR.US, 16);
    attrs.setInt(Tag.OverlayBitPosition, VR.US, 12);
    var img = image(CvType.CV_16UC1, (short) 0x1123, (short) 5);

    assertSame(img, StoredValues.normalize(img, new ImageDescriptor(attrs), true));
  }
}
