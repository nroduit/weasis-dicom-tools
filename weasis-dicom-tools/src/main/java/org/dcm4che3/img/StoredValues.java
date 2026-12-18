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
    // Float data (decoded as CV_32F or CV_64F) has no stored bits
    if (img.empty() || bitsStored < 1 || depth > CvType.CV_32S) {
      return img;
    }
    if (desc.getBitsAllocated() == 1) {
      // PS3.5 8.1.1: a 1-bit sample is 0 or 1; the native reader unpacks the bits to 0 and 255
      return depth == CvType.CV_8U ? clamp(img, 1, false) : img;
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
    if (!signed && bits == 32 && depth == CvType.CV_32S) {
      return unsigned32(img);
    }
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

  /**
   * 32-bit unsigned values are decoded as signed 32-bit integers, the only 32-bit integer type of
   * OpenCV: an image holding a value from 2^31 is converted to 64-bit floats, which keep every
   * value exactly; the others stay as they are.
   */
  private static ImageCV unsigned32(ImageCV img) {
    Mat oneChannel = img.channels() == 1 ? img : img.reshape(1);
    if (Core.minMaxLoc(oneChannel).minVal >= 0) {
      return img;
    }
    ImageCV dst = new ImageCV();
    img.convertTo(dst, CvType.CV_64FC(img.channels()));
    Mat negative = new Mat();
    Mat offset = new Mat();
    try {
      // 255 where the value is negative, turned into 2^32 there and 0 elsewhere
      Core.compare(img, Scalar.all(0), negative, Core.CMP_LT);
      negative.convertTo(offset, dst.type(), 4294967296.0 / 255);
      Core.add(dst, offset, dst);
    } finally {
      negative.release();
      offset.release();
    }
    img.release();
    return dst;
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
