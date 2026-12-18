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

import org.dcm4che3.img.stream.ImageDescriptor;
import org.opencv.core.Core;
import org.opencv.core.Core.MinMaxLocResult;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Scalar;
import org.weasis.opencv.data.ImageCV;

/**
 * Brings the decoded samples of a frame to the values that Bits Stored, High Bit and Pixel
 * Representation define (PS3.5 8.1.1 and 8.2).
 *
 * <p>Native and RLE data: the bits outside Bits Stored are not part of the value, so they are
 * masked, after a shift when High Bit is not Bits Stored - 1. Compressed data: the header wins for
 * the sign (dcm4che issue 647), and a value beyond Bits Stored is clamped, because lossy decoders
 * overshoot the range a little and masking would turn such a pixel from bright to dark.
 */
final class StoredValues {

  private StoredValues() {}

  /**
   * Returns {@code img} when its values are already those of the header, otherwise a new image (and
   * {@code img} is released).
   *
   * @param nativeEncoding true for native and RLE data, false for a compressed stream
   */
  static ImageCV normalize(ImageCV img, ImageDescriptor desc, boolean nativeEncoding) {
    int depth = CvType.depth(img.type());
    int bitsStored = desc.getBitsStored();
    // 1-bit data is unpacked to 0 and 255 by the native reader, float data has no stored bits
    if (img.empty() || bitsStored <= 1 || depth > CvType.CV_32S || desc.isFloatPixelData()) {
      return img;
    }
    // The bits above High Bit carry the overlays, removed when rendering (ImageRendering)
    if (nativeEncoding && !desc.getEmbeddedOverlay().isEmpty()) {
      return img;
    }
    int container = (int) img.elemSize1() * 8;
    int bits = Math.min(bitsStored, container);
    boolean signed = desc.isSigned();
    boolean decodedSigned =
        depth == CvType.CV_8S || depth == CvType.CV_16S || depth == CvType.CV_32S;
    int shift = nativeEncoding ? shift(desc, container) : 0;
    int target = targetDepth(signed, bits, container);
    if (shift == 0 && depth == target && inRange(img, bits, signed)) {
      return img;
    }
    if (!nativeEncoding && decodedSigned == signed) {
      return clamp(img, bits, signed);
    }
    return reinterpret(img, bits, signed, shift, target);
  }

  /** The decoder reads native signed data as unsigned when the value must be shifted first. */
  static boolean needsUnsignedDecoding(ImageDescriptor desc) {
    return desc.isSigned() && shift(desc, desc.getBitsAllocated()) > 0;
  }

  private static int shift(ImageDescriptor desc, int container) {
    int shift = desc.getHighBit() + 1 - desc.getBitsStored();
    // PS3.5 8.1.1 allows High Bit other than Bits Stored - 1 only for native data (retired since
    // 2004); ignore a High Bit that does not fit in the container
    return shift > 0 && desc.getHighBit() < container ? shift : 0;
  }

  private static int targetDepth(boolean signed, int bits, int container) {
    if (signed) {
      return bits <= 16 ? CvType.CV_16S : CvType.CV_32S;
    }
    return switch (container) {
      case 8 -> CvType.CV_8U;
      case 16 -> CvType.CV_16U;
      default -> CvType.CV_32S;
    };
  }

  private static boolean inRange(Mat img, int bits, boolean signed) {
    if (bits >= 32) {
      return true;
    }
    Mat oneChannel = img.channels() == 1 ? img : img.reshape(1);
    MinMaxLocResult minMax = Core.minMaxLoc(oneChannel);
    return minMax.minVal >= minValue(bits, signed) && minMax.maxVal <= maxValue(bits, signed);
  }

  private static double minValue(int bits, boolean signed) {
    return signed ? -Math.pow(2, bits - 1.0) : 0;
  }

  private static double maxValue(int bits, boolean signed) {
    return signed ? Math.pow(2, bits - 1.0) - 1 : Math.pow(2, bits) - 1;
  }

  private static ImageCV clamp(ImageCV img, int bits, boolean signed) {
    ImageCV dst = new ImageCV();
    Core.min(img, Scalar.all(maxValue(bits, signed)), dst);
    Core.max(dst, Scalar.all(minValue(bits, signed)), dst);
    img.release();
    return dst;
  }

  private static ImageCV reinterpret(ImageCV img, int bits, boolean signed, int shift, int target) {
    ImageCV values = new ImageCV();
    img.convertTo(values, CvType.CV_32SC(img.channels()));
    if (shift > 0) {
      // The decoded samples are unsigned here: clearing the low bits makes the division exact
      bitwise(values, ~((1 << shift) - 1), Core::bitwise_and);
      values.convertTo(values, values.type(), 1.0 / (1 << shift));
    }
    if (bits < 32) {
      bitwise(values, (1L << bits) - 1, Core::bitwise_and);
      if (signed) {
        // Two's complement on Bits Stored: (v ^ 2^(n-1)) - 2^(n-1)
        long half = 1L << (bits - 1);
        bitwise(values, half, Core::bitwise_xor);
        Core.subtract(values, Scalar.all(half), values);
      }
    }
    ImageCV dst = new ImageCV();
    values.convertTo(dst, CvType.makeType(target, img.channels()));
    values.release();
    img.release();
    return dst;
  }

  /** Applies a bitwise operation with a constant to every sample of a 32-bit integer image. */
  private static void bitwise(Mat values, long constant, BitwiseOperation operation) {
    Mat operand = new Mat(values.size(), values.type(), Scalar.all(constant));
    operation.apply(values, operand, values);
    operand.release();
  }

  @FunctionalInterface
  private interface BitwiseOperation {
    void apply(Mat src1, Mat src2, Mat dst);
  }
}
