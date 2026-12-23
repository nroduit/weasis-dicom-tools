/*
 * Copyright (c) 2021 Weasis Team and other contributors.
 *
 * This program and the accompanying materials are made available under the terms of the Eclipse
 * Public License 2.0 which is available at https://www.eclipse.org/legal/epl-2.0, or the Apache
 * License, Version 2.0 which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 */
package org.dcm4che3.img;

import java.awt.image.BufferedImage;
import java.awt.image.Raster;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.stream.IntStream;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.spi.ImageReaderSpi;
import org.dcm4che3.data.*;
import org.dcm4che3.data.VR.Holder;
import org.dcm4che3.image.PhotometricInterpretation;
import org.dcm4che3.imageio.codec.TransferSyntaxType;
import org.dcm4che3.imageio.codec.XPEGParserException;
import org.dcm4che3.imageio.codec.jpeg.JPEGParser;
import org.dcm4che3.img.lut.ModalityLutModule;
import org.dcm4che3.img.stream.BytesWithImageDescriptor;
import org.dcm4che3.img.stream.DicomFileInputStream;
import org.dcm4che3.img.stream.ExtendSegmentedInputImageStream;
import org.dcm4che3.img.stream.ImageDescriptor;
import org.dcm4che3.img.stream.SeekableInMemoryByteChannel;
import org.dcm4che3.img.util.Editable;
import org.dcm4che3.img.util.PaletteColorUtils;
import org.dcm4che3.img.util.PixelDataUtils;
import org.dcm4che3.img.util.SupplierEx;
import org.dcm4che3.io.BulkDataDescriptor;
import org.dcm4che3.io.DicomInputStream.IncludeBulkData;
import org.dcm4che3.util.TagUtils;
import org.opencv.core.Core.MinMaxLocResult;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfDouble;
import org.opencv.core.MatOfInt;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.weasis.core.util.Pair;
import org.weasis.core.util.StreamUtil;
import org.weasis.opencv.data.ImageCV;
import org.weasis.opencv.data.LookupTableCV;
import org.weasis.opencv.data.PlanarImage;
import org.weasis.opencv.natives.NativeLibrary;
import org.weasis.opencv.natives.NativePaths;
import org.weasis.opencv.op.ImageConversion;
import org.weasis.opencv.op.ImageTransformer;

/**
 * DICOM image reader supporting compressed and uncompressed pixel data using OpenCV.
 *
 * <p>This reader handles all DICOM objects containing pixel data, including:
 *
 * <ul>
 *   <li>Multi-frame images with fragment-based compression
 *   <li>Various photometric interpretations (RGB, YBR, Monochrome, etc.)
 *   <li>Different bit depths and pixel representations
 *   <li>Palette color lookup tables
 *   <li>Modality and VOI LUT transformations
 * </ul>
 *
 * <p>The reader uses OpenCV's native library for efficient image processing and supports both
 * file-based and memory-based DICOM input streams.
 *
 * @author Nicolas Roduit
 * @since Jan 2020
 */
public class DicomImageReader extends ImageReader {

  private static final Logger LOG = LoggerFactory.getLogger(DicomImageReader.class);

  /** The bytes read to find the color space in a JPEG header, ICC profile included. */
  private static final int MAX_JPEG_HEADER_LENGTH = 256 * 1024;

  /** DICOM tags that should be treated as bulk data (not loaded into memory) */
  public static final Set<Integer> BULK_TAGS =
      Set.of(
          Tag.PixelDataProviderURL,
          Tag.AudioSampleData,
          Tag.CurveData,
          Tag.SpectroscopyData,
          Tag.RedPaletteColorLookupTableData,
          Tag.GreenPaletteColorLookupTableData,
          Tag.BluePaletteColorLookupTableData,
          Tag.AlphaPaletteColorLookupTableData,
          Tag.LargeRedPaletteColorLookupTableData,
          Tag.LargeGreenPaletteColorLookupTableData,
          Tag.LargeBluePaletteColorLookupTableData,
          Tag.SegmentedRedPaletteColorLookupTableData,
          Tag.SegmentedGreenPaletteColorLookupTableData,
          Tag.SegmentedBluePaletteColorLookupTableData,
          Tag.SegmentedAlphaPaletteColorLookupTableData,
          Tag.OverlayData,
          Tag.EncapsulatedDocument,
          Tag.FloatPixelData,
          Tag.DoubleFloatPixelData,
          Tag.PixelData);

  public static final BulkDataDescriptor BULK_DATA_DESCRIPTOR = DicomImageReader::shouldBeBulkData;

  private final List<Integer> fragmentsPositions = new ArrayList<>();
  private byte[] inflatedPixelData;

  private BytesWithImageDescriptor bdis;
  private DicomFileInputStream dis;

  static {
    NativeLibrary.loadLibraryFromLibraryName();
  }

  public DicomImageReader(ImageReaderSpi originatingProvider) {
    super(originatingProvider);
  }

  /**
   * Sets the input source for reading DICOM images.
   *
   * @param input the input source (DicomFileInputStream or BytesWithImageDescriptor)
   * @param seekForwardOnly whether seeking is allowed only forward
   * @param ignoreMetadata whether to ignore metadata
   * @throws IllegalArgumentException if input type is not supported
   */
  @Override
  public void setInput(Object input, boolean seekForwardOnly, boolean ignoreMetadata) {
    resetInternalState();
    if (input instanceof DicomFileInputStream dicomStream) {
      configureFileInputStream(dicomStream, seekForwardOnly, ignoreMetadata);
    } else if (input instanceof BytesWithImageDescriptor bytesDescriptor) {
      this.bdis = bytesDescriptor;
    } else {
      throw new IllegalArgumentException("Unsupported input type: " + input.getClass().getName());
    }
  }

  private void configureFileInputStream(
      DicomFileInputStream dicomStream, boolean seekForwardOnly, boolean ignoreMetadata) {
    super.setInput(dicomStream, seekForwardOnly, ignoreMetadata);
    this.dis = dicomStream;
    dis.setIncludeBulkData(IncludeBulkData.URI);
    dis.setBulkDataDescriptor(BULK_DATA_DESCRIPTOR);
    // Avoid copying pixel data to temporary file
    dis.setURI(DicomFileInputStream.toBulkDataUri(dis.getPath()));
  }

  /** Gets the image descriptor containing DICOM image metadata. */
  public ImageDescriptor getImageDescriptor() {
    if (bdis != null) {
      return bdis.getImageDescriptor();
    }
    if (dis == null) {
      throw new IllegalStateException("DicomInputStream is not set");
    }
    return dis.getImageDescriptor();
  }

  /** Returns the number of regular images (frames), excluding overlays. */
  @Override
  public int getNumImages(boolean allowSearch) {
    return getImageDescriptor().getFrames();
  }

  @Override
  public int getWidth(int frameIndex) {
    checkFrameIndex(frameIndex);
    return getImageDescriptor().getColumns();
  }

  @Override
  public int getHeight(int frameIndex) {
    checkFrameIndex(frameIndex);
    return getImageDescriptor().getRows();
  }

  @Override
  public Iterator<ImageTypeSpecifier> getImageTypes(int frameIndex) {
    throw new UnsupportedOperationException("getImageTypes not implemented");
  }

  @Override
  public ImageReadParam getDefaultReadParam() {
    return new DicomImageReadParam();
  }

  /** Gets the stream metadata. May not contain post-pixel data unless specifically requested. */
  @Override
  public DicomMetaData getStreamMetadata() throws IOException {
    return dis == null ? null : dis.getMetadata();
  }

  @Override
  public IIOMetadata getImageMetadata(int frameIndex) {
    return null;
  }

  @Override
  public boolean canReadRaster() {
    return true;
  }

  @Override
  public Raster readRaster(int frameIndex, ImageReadParam param) {
    try {
      PlanarImage img = getPlanarImage(frameIndex, ensureDicomParam(param));
      return ImageConversion.toBufferedImage(img).getRaster();
    } catch (Exception e) {
      LOG.error("Error reading raster for frame {}", frameIndex, e);
      return null;
    }
  }

  @Override
  public BufferedImage read(int frameIndex, ImageReadParam param) {
    try {
      PlanarImage img = getPlanarImage(frameIndex, ensureDicomParam(param));
      return ImageConversion.toBufferedImage(img);
    } catch (Exception e) {
      LOG.error("Error reading image for frame {}", frameIndex, e);
      return null;
    }
  }

  /**
   * Creates lazy suppliers for all planar images to enable on-demand loading.
   *
   * @param param read parameters
   * @param editor optional image editor for post-processing
   * @return list of image suppliers
   */
  public List<SupplierEx<PlanarImage, IOException>> getLazyPlanarImages(
      DicomImageReadParam param, Editable<PlanarImage> editor) {
    int frameCount = getImageDescriptor().getFrames();
    return IntStream.range(0, frameCount)
        .mapToObj(i -> createLazyImageSupplier(i, param, editor))
        .toList();
  }

  private SupplierEx<PlanarImage, IOException> createLazyImageSupplier(
      int frameIndex, DicomImageReadParam param, Editable<PlanarImage> editor) {

    SupplierEx<PlanarImage, IOException> baseSupplier =
        () -> {
          var img = getPlanarImage(frameIndex, param);
          if (editor != null) {
            var processedImg = editor.process(img);
            if (!img.equals(processedImg)) {
              img.release(); // Release original if it was replaced
            }
            return processedImg;
          }
          return img;
        };

    // Return memoized version for lazy loading with caching
    return baseSupplier.memoized();
  }

  /** Gets all planar images with default parameters. */
  public List<PlanarImage> getPlanarImages() throws IOException {
    return getPlanarImages(null);
  }

  /** Gets all planar images with specified parameters. */
  public List<PlanarImage> getPlanarImages(DicomImageReadParam param) throws IOException {
    int frameCount = getImageDescriptor().getFrames();
    List<PlanarImage> images = new ArrayList<>(frameCount);

    for (int i = 0; i < frameCount; i++) {
      images.add(getPlanarImage(i, param));
    }
    return images;
  }

  /** Gets the first planar image with default parameters. */
  public PlanarImage getPlanarImage() throws IOException {
    return getPlanarImage(0, null);
  }

  /**
   * Gets a planar image for the specified frame with optional transformations applied.
   *
   * @param frameIndex the frame index to read
   * @param param read parameters for region selection, scaling, etc.
   * @return the processed planar image
   * @throws IOException if reading fails
   */
  public PlanarImage getPlanarImage(int frameIndex, DicomImageReadParam param) throws IOException {
    if (frameIndex < 0 || frameIndex >= getImageDescriptor().getFrames()) {
      return null;
    }
    PlanarImage rawImage = getRawImage(frameIndex, param);
    return applyImageTransformations(rawImage, frameIndex, param);
  }

  private PlanarImage applyImageTransformations(
      PlanarImage rawImage, int frameIndex, DicomImageReadParam param) {
    PlanarImage result = rawImage;

    result = applyPaletteColorLUT(result);
    result = applyRegionTransformations(result, param);
    if (param != null && param.isAllowFloatImageConversion()) {
      result = applyFloatConversion(result, getImageDescriptor(), frameIndex);
    }

    if (!rawImage.equals(result)) {
      rawImage.release();
    }

    return result;
  }

  private PlanarImage applyPaletteColorLUT(PlanarImage image) {
    ImageDescriptor desc = getImageDescriptor();
    // A Supplemental Palette keeps the stored values: the rendering colors their upper range only
    if (desc.getPhotometricInterpretation() == PhotometricInterpretation.PALETTE_COLOR
        && desc.getPaletteColorLookupTable() != null) {
      LookupTableCV paletteColorLUT = desc.getPaletteColorLookupTable();
      return PaletteColorUtils.getRGBImageFromPaletteColorModel(image, paletteColorLUT);
    }
    return image;
  }

  private PlanarImage applyRegionTransformations(PlanarImage image, DicomImageReadParam param) {
    if (param == null) return image;

    PlanarImage result = image;

    // Apply source region cropping
    if (param.getSourceRegion() != null) {
      result = ImageTransformer.crop(result.toMat(), param.getSourceRegion());
      if (!result.equals(image)) image.release();
    }
    // Apply scaling
    if (param.getSourceRenderSize() != null) {
      PlanarImage scaledImage =
          ImageTransformer.scale(
              result.toMat(), param.getSourceRenderSize(), Imgproc.INTER_LANCZOS4);
      if (!scaledImage.equals(result)) result.release();
      result = scaledImage;
    }
    return result;
  }

  private PlanarImage applyFloatConversion(
      PlanarImage image, ImageDescriptor desc, int frameIndex) {
    ModalityLutModule mLut = desc.getModalityLutForFrame(frameIndex);
    boolean forceFloat = mLut.isReset();
    if (!forceFloat && mLut.getRescaleSlope().isEmpty()) return image;
    double slope = mLut.getRescaleSlope().orElse(1.0);
    double intercept = mLut.getRescaleIntercept().orElse(0.0);
    // The bits above High Bit carry the embedded overlays, not values: they must neither widen the
    // range nor be rescaled (the mask of ImageRendering does not apply to a float image)
    PlanarImage values = ImageRendering.getImageWithoutEmbeddedOverlay(image, desc, frameIndex);
    try {
      MinMaxLocResult minMax = DicomImageAdapter.getMinMaxValues(values, desc, frameIndex);
      Pair<Double, Double> rescale = getRescaleSlopeAndIntercept(slope, intercept, minMax);
      if (forceFloat || slope < 0.5 || rangeOutsideLut(rescale, desc)) {
        if (!forceFloat) {
          desc.resetModalityLutForFrame(frameIndex);
        }
        return convertToFloatImage(values, slope, intercept, rescale, desc);
      }
      // Keeps the overlay bits, read again from the stored values when the overlays are drawn
      return image;
    } finally {
      if (values != image) {
        values.release();
      }
    }
  }

  private static PlanarImage convertToFloatImage(
      PlanarImage input,
      double slope,
      double intercept,
      Pair<Double, Double> rescale,
      ImageDescriptor desc) {
    ImageCV dstImg = new ImageCV();
    boolean invertLUT =
        desc.getPhotometricInterpretation() == PhotometricInterpretation.MONOCHROME1;
    double alpha = slope;
    double beta = intercept;
    if (invertLUT) {
      alpha = -slope;
      beta = rescale.second() + rescale.first() - intercept;
    }
    input.toImageCV().convertTo(dstImg, CvType.CV_32F, alpha, beta);
    return dstImg;
  }

  private static boolean rangeOutsideLut(Pair<Double, Double> rescale, ImageDescriptor desc) {
    boolean outputSigned = rescale.first() < 0 || desc.isSigned();
    Pair<Double, Double> minMax = PixelDataUtils.getMinMax(desc.getBitsAllocated(), outputSigned);
    return rescale.first() + 1 < minMax.first() || rescale.second() - 1 > minMax.second();
  }

  private static Pair<Double, Double> getRescaleSlopeAndIntercept(
      double slope, double intercept, MinMaxLocResult minMax) {
    double min = minMax.minVal * slope + intercept;
    double max = minMax.maxVal * slope + intercept;
    return new Pair<>(Math.min(min, max), Math.max(min, max));
  }

  /** Gets the raw image data without transformations. */
  public PlanarImage getRawImage(int frameIndex, DicomImageReadParam param) throws IOException {
    return dis != null
        ? getRawImageFromFile(frameIndex, param)
        : getRawImageFromBytes(frameIndex, param);
  }

  /** Reads raw image data from file-based DICOM stream. */
  protected PlanarImage getRawImageFromFile(int frameIndex, DicomImageReadParam param)
      throws IOException {
    if (dis == null) {
      throw new IOException("No DicomInputStream available");
    }
    Attributes dcm = dis.getMetadata().getDicomObject();
    PixelDataInfo pixelInfo = extractPixelDataInfo(dcm);
    validatePixelData(pixelInfo);

    ExtendSegmentedInputImageStream segmentedStream =
        buildSegmentedImageInputStream(frameIndex, pixelInfo.fragments, pixelInfo.bulkData);

    return readImageFromSegments(segmentedStream, frameIndex, pixelInfo, param);
  }

  protected PlanarImage getRawImageFromBytes(int frameIndex, DicomImageReadParam param)
      throws IOException {
    if (bdis == null) {
      throw new IOException("No BytesWithImageDescriptor available");
    }

    ImageDescriptor desc = getImageDescriptor();
    String tsuid = bdis.getTransferSyntax();
    if (isEncapsulatedNative(tsuid)) {
      return readEncapsulatedNative(toArray(bdis.getBytes(frameIndex)), tsuid, desc, param);
    }
    int dcmFlags = buildBytesDecodingFlags(tsuid, desc, frameIndex, param);

    TransferSyntaxType type = TransferSyntaxType.forUID(tsuid);
    boolean isRawData = type == TransferSyntaxType.NATIVE || type == TransferSyntaxType.RLE;

    var buffer = createMatFromBytes(bdis.getBytes(frameIndex));
    ImageCV imageCV =
        isRawData
            ? readRawBytesData(buffer, dcmFlags, desc)
            : readCompressedBytesData(buffer, dcmFlags);

    if (imageCV.empty()) {
      throw new IOException(
          "Cannot decode the pixel data of frame %d (%s)".formatted(frameIndex, tsuid));
    }
    return applyReleaseImageAfterProcessing(
        StoredValues.normalize(imageCV, desc, isRawData), param);
  }

  /** Container for pixel data information extracted from DICOM attributes. */
  private record PixelDataInfo(
      Object pixelData,
      Fragments fragments,
      BulkData bulkData,
      boolean bigEndian,
      boolean floatPixelData,
      Holder pixelDataVR) {}

  private PixelDataInfo extractPixelDataInfo(Attributes dcm) {
    Holder pixelDataVR = new Holder();
    Object pixelData = null;
    boolean floatPixelData = false;

    // Try different pixel data tags in order of preference
    var tags = List.of(Tag.PixelData, Tag.FloatPixelData, Tag.DoubleFloatPixelData);
    for (int tag : tags) {
      pixelData = dcm.getValue(tag, pixelDataVR);
      if (pixelData != null) {
        floatPixelData = tag != Tag.PixelData;
        break;
      }
    }

    Fragments fragments = null;
    BulkData bulkData = null;
    boolean bigEndian = false;

    // Determine data structure and endianness
    if (pixelData instanceof BulkData b) {
      bulkData = b;
      bigEndian = bulkData.bigEndian();
    } else if (pixelData instanceof Fragments f) {
      fragments = f;
      bigEndian = fragments.bigEndian();
    }

    return new PixelDataInfo(
        pixelData, fragments, bulkData, bigEndian, floatPixelData, pixelDataVR);
  }

  private void validatePixelData(PixelDataInfo pixelInfo) {
    if (pixelInfo.pixelData == null || getImageDescriptor().getBitsStored() < 1) {
      throw new IllegalStateException("No valid pixel data in DICOM object");
    }
  }

  private PlanarImage readImageFromSegments(
      ExtendSegmentedInputImageStream segmentedStream,
      int frameIndex,
      PixelDataInfo pixelInfo,
      DicomImageReadParam param)
      throws IOException {

    if (segmentedStream.getSegmentCount() <= 0) {
      return null;
    }

    String tsuid = dis.getMetadata().getTransferSyntaxUID();
    if (isEncapsulatedNative(tsuid)) {
      byte[] data = readFrameBytes(segmentedStream, Integer.MAX_VALUE);
      return readEncapsulatedNative(data, tsuid, getImageDescriptor(), param);
    }
    int dcmFlags =
        buildDecodingFlags(tsuid, getImageDescriptor(), pixelInfo, segmentedStream, param);

    var positions = createMatOfDouble(segmentedStream.segmentPositions());
    var lengths = createMatOfDouble(segmentedStream.segmentLengths());
    TransferSyntaxType type = TransferSyntaxType.forUID(tsuid);
    boolean isRawData =
        pixelInfo.fragments == null
            || type == TransferSyntaxType.NATIVE
            || type == TransferSyntaxType.RLE;

    ImageCV imageCV =
        isRawData
            ? readRawImageData(
                segmentedStream,
                dcmFlags,
                getImageDescriptor(),
                pixelInfo,
                positions,
                lengths,
                tsuid)
            : readCompressedImageData(segmentedStream, dcmFlags, positions, lengths);

    if (imageCV.empty()) {
      // The native reader gives an empty image when the file cannot be opened or decoded
      throw new IOException(
          "Cannot read the pixel data of frame %d in %s"
              .formatted(frameIndex, segmentedStream.path()));
    }
    return applyReleaseImageAfterProcessing(
        StoredValues.normalize(imageCV, getImageDescriptor(), isRawData), param);
  }

  private ImageCV readRawImageData(
      ExtendSegmentedInputImageStream segmentedStream,
      int dcmFlags,
      ImageDescriptor desc,
      PixelDataInfo pixelInfo,
      MatOfDouble positions,
      MatOfDouble lengths,
      String tsuid)
      throws IOException {
    int bitsStored = desc.getBitsStored();
    int bits = (bitsStored <= 8 && desc.getBitsAllocated() > 8) ? 9 : bitsStored;
    int streamVR = pixelInfo.pixelDataVR.vr.numEndianBytes();

    var dicomParams =
        new MatOfInt(
            Imgcodecs.IMREAD_UNCHANGED,
            dcmFlags,
            desc.getColumns(),
            desc.getRows(),
            Imgcodecs.DICOM_CP_UNKNOWN,
            desc.getSamples(),
            bits,
            desc.isBanded() ? Imgcodecs.ILV_NONE : Imgcodecs.ILV_SAMPLE,
            streamVR);

    if (UID.DeflatedExplicitVRLittleEndian.equals(tsuid) && pixelInfo.bulkData != null) {
      return ImageCV.fromMat(
          Imgcodecs.dicomRawMatRead(
              frameBuffer(pixelInfo.bulkData, segmentedStream),
              dicomParams,
              desc.getPhotometricInterpretation().name()));
    }
    return ImageCV.fromMat(
        Imgcodecs.dicomRawFileRead(
            NativePaths.toNativePath(segmentedStream.path()),
            positions,
            lengths,
            dicomParams,
            desc.getPhotometricInterpretation().name()));
  }

  /**
   * Gives the bytes of one frame of deflated pixel data: the data set is inflated as a whole, so
   * the frame is taken at its offset in the inflated pixel data, read once for all the frames.
   */
  private Mat frameBuffer(BulkData bulkData, ExtendSegmentedInputImageStream segmentedStream)
      throws IOException {
    if (inflatedPixelData == null) {
      int length = bulkData.length();
      byte[] b;
      try (BufferedInputStream input = new BufferedInputStream(bulkData.openStream())) {
        b = input.readNBytes(length);
      }
      if (b.length != length) {
        // A partial buffer would be decoded as an image with missing rows
        throw new IOException(
            "Pixel data truncated: %d bytes read, %d expected".formatted(b.length, length));
      }
      inflatedPixelData = b;
    }
    long start = segmentedStream.segmentPositions()[0] - bulkData.offset();
    int length = segmentedStream.segmentLengths()[0];
    if (start < 0 || start + length > inflatedPixelData.length) {
      throw new IOException(
          "Pixel data truncated: frame at %d of %d bytes, %d available"
              .formatted(start, length, inflatedPixelData.length));
    }
    Mat buf = new Mat(1, length, CvType.CV_8UC1);
    buf.put(0, 0, inflatedPixelData, (int) start, length);
    return buf;
  }

  private ImageCV readCompressedImageData(
      ExtendSegmentedInputImageStream segmentedStream,
      int dcmFlags,
      MatOfDouble positions,
      MatOfDouble lengths) {
    return ImageCV.fromMat(
        Imgcodecs.dicomJpgFileRead(
            NativePaths.toNativePath(segmentedStream.path()),
            positions,
            lengths,
            dcmFlags,
            Imgcodecs.IMREAD_UNCHANGED));
  }

  private int buildDecodingFlags(
      String tsuid,
      ImageDescriptor desc,
      PixelDataInfo pixelInfo,
      ExtendSegmentedInputImageStream segmentedStream,
      DicomImageReadParam param) {
    TransferSyntaxType type = TransferSyntaxType.forUID(tsuid);
    PhotometricInterpretation pmi = desc.getPhotometricInterpretation();

    boolean rawData =
        pixelInfo.fragments == null
            || type == TransferSyntaxType.NATIVE
            || type == TransferSyntaxType.RLE;
    int dcmFlags = signedFlag(type, desc, rawData);
    if (!rawData && shouldConvertYbr2Rgb(pmi, tsuid, segmentedStream, param)) {
      dcmFlags |= Imgcodecs.DICOM_FLAG_YBR;
      if (type == TransferSyntaxType.JPEG_LS) {
        dcmFlags |= Imgcodecs.DICOM_FLAG_FORCE_RGB_CONVERSION;
      }
    }

    dcmFlags |= bigEndianFlag(pixelInfo.bigEndian, desc, pixelInfo.pixelDataVR.vr.numEndianBytes());
    if (pixelInfo.floatPixelData) dcmFlags |= Imgcodecs.DICOM_FLAG_FLOAT;
    if (UID.RLELossless.equals(tsuid)) dcmFlags |= Imgcodecs.DICOM_FLAG_RLE;

    return dcmFlags;
  }

  /**
   * 1-bit pixel data in OB has the same bytes in big endian as in little endian, the first pixel in
   * the least significant bit (PS3.5 8.1.1): the native reader up to 5.1.0-dcm read the bits of a
   * big endian stream the other way round. 1-bit data in OW (16-bit words to swap) needs the reader
   * fixed after 5.1.0-dcm.
   */
  private static int bigEndianFlag(boolean bigEndian, ImageDescriptor desc, int streamVR) {
    boolean swap = bigEndian && !(desc.getBitsAllocated() == 1 && streamVR == 1);
    return swap ? Imgcodecs.DICOM_FLAG_BIGENDIAN : 0;
  }

  private static int signedFlag(TransferSyntaxType type, ImageDescriptor desc, boolean rawData) {
    boolean signed =
        type.canEncodeSigned()
            && desc.isSigned()
            && !(rawData && StoredValues.needsUnsignedDecoding(desc));
    return signed ? Imgcodecs.DICOM_FLAG_SIGNED : Imgcodecs.DICOM_FLAG_UNSIGNED;
  }

  private ImageCV readRawBytesData(Mat buffer, int dcmFlags, ImageDescriptor desc) {
    return readRawMat(buffer, dcmFlags, desc, bdis.getPixelDataVR().numEndianBytes());
  }

  private static ImageCV readRawMat(Mat buffer, int dcmFlags, ImageDescriptor desc, int streamVR) {
    int bitsStored = desc.getBitsStored();
    int bits = (bitsStored <= 8 && desc.getBitsAllocated() > 8) ? 9 : bitsStored;

    var dicomParams =
        new MatOfInt(
            Imgcodecs.IMREAD_UNCHANGED,
            dcmFlags,
            desc.getColumns(),
            desc.getRows(),
            Imgcodecs.DICOM_CP_UNKNOWN,
            desc.getSamples(),
            bits,
            desc.isBanded() ? Imgcodecs.ILV_NONE : Imgcodecs.ILV_SAMPLE,
            streamVR);

    return ImageCV.fromMat(
        Imgcodecs.dicomRawMatRead(buffer, dicomParams, desc.getPhotometricInterpretation().name()));
  }

  private ImageCV readCompressedBytesData(Mat buffer, int dcmFlags) {
    return ImageCV.fromMat(Imgcodecs.dicomJpgMatRead(buffer, dcmFlags, Imgcodecs.IMREAD_UNCHANGED));
  }

  private int buildBytesDecodingFlags(
      String tsuid, ImageDescriptor desc, int frameIndex, DicomImageReadParam param) {
    TransferSyntaxType type = TransferSyntaxType.forUID(tsuid);
    PhotometricInterpretation pmi = desc.getPhotometricInterpretation();
    boolean rawData = type == TransferSyntaxType.NATIVE || type == TransferSyntaxType.RLE;
    int dcmFlags = signedFlag(type, desc, rawData);
    if (!rawData && shouldConvertYbr2Rgb(pmi, tsuid, frameIndex, param)) {
      dcmFlags |= Imgcodecs.DICOM_FLAG_YBR;
      if (type == TransferSyntaxType.JPEG_LS) {
        dcmFlags |= Imgcodecs.DICOM_FLAG_FORCE_RGB_CONVERSION;
      }
    }
    dcmFlags |= bigEndianFlag(bdis.isBigEndian(), desc, bdis.getPixelDataVR().numEndianBytes());
    if (bdis.isFloatPixelData()) dcmFlags |= Imgcodecs.DICOM_FLAG_FLOAT;
    if (UID.RLELossless.equals(tsuid)) dcmFlags |= Imgcodecs.DICOM_FLAG_RLE;

    return dcmFlags;
  }

  private boolean shouldConvertYbr2Rgb(
      PhotometricInterpretation pmi,
      String tsuid,
      ExtendSegmentedInputImageStream segmentedStream,
      DicomImageReadParam param) {
    BooleanSupplier isYbrModel =
        () -> {
          try (var channel = new SeekableInMemoryByteChannel(readFrameStart(segmentedStream))) {
            return isYbrModel(channel, pmi, param);
          } catch (IOException e) {
            LOG.error("Cannot read JPEG header", e);
            return pmi != PhotometricInterpretation.RGB;
          }
        };
    return shouldConvertYbr2Rgb(pmi, tsuid, isYbrModel);
  }

  /**
   * Reads the start of a frame, joining its fragments: the JPEG header of a frame split over
   * several fragments can span more than the first one.
   */
  private byte[] readFrameStart(ExtendSegmentedInputImageStream segmentedStream)
      throws IOException {
    return readFrameBytes(segmentedStream, MAX_JPEG_HEADER_LENGTH);
  }

  /** Reads the bytes of a frame, its fragments joined, up to {@code maxLength}. */
  private byte[] readFrameBytes(ExtendSegmentedInputImageStream segmentedStream, int maxLength)
      throws IOException {
    long[] positions = segmentedStream.segmentPositions();
    int[] lengths = segmentedStream.segmentLengths();
    long total = Arrays.stream(lengths).asLongStream().sum();
    ByteBuffer buffer = ByteBuffer.allocate((int) Math.min(total, maxLength));
    try (SeekableByteChannel channel =
        Files.newByteChannel(dis.getPath(), StandardOpenOption.READ)) {
      for (int i = 0; i < positions.length && buffer.hasRemaining(); i++) {
        channel.position(positions[i]);
        int end = Math.min(buffer.capacity(), buffer.position() + lengths[i]);
        buffer.limit(end);
        while (buffer.hasRemaining() && channel.read(buffer) > 0) {
          // read the segment
        }
        buffer.limit(buffer.capacity());
      }
    }
    return Arrays.copyOf(buffer.array(), buffer.position());
  }

  private boolean shouldConvertYbr2Rgb(
      PhotometricInterpretation pmi, String tsuid, int frameIndex, DicomImageReadParam param) {
    BooleanSupplier isYbrModel =
        () -> {
          try (var channel = new SeekableInMemoryByteChannel(bdis.getBytes(frameIndex).array())) {
            return isYbrModel(channel, pmi, param);
          } catch (Exception e) {
            LOG.error("Cannot read JPEG header", e);
            return pmi != PhotometricInterpretation.RGB;
          }
        };
    return shouldConvertYbr2Rgb(pmi, tsuid, isYbrModel);
  }

  private static boolean isYbrModel(
      SeekableByteChannel channel, PhotometricInterpretation pmi, DicomImageReadParam param)
      throws IOException {
    JPEGParser parser = new JPEGParser(channel);
    String tsuid = null;
    try {
      tsuid = parser.getTransferSyntaxUID();
    } catch (XPEGParserException e) {
      LOG.warn("Cannot parse JPEG type", e);
    }

    boolean ybrHeader = pmi != PhotometricInterpretation.RGB;
    if (tsuid != null && !TransferSyntaxType.isLossyCompression(tsuid)) {
      return ybrHeader;
    }
    boolean rgbStream = "RGB".equals(parser.getParams().colorPhotometricInterpretation());
    if (ybrHeader) {
      // PS3.5 8.2.1 requires the YBR samples the header declares; a stream marked as RGB (Adobe
      // APP14 transform 0, or components R G B) holds RGB samples that must not be converted again
      return !rgbStream;
    }
    boolean keepRgbForLossyJpeg =
        param != null && param.getKeepRgbForLossyJpeg().orElse(Boolean.FALSE);
    // Force YBR color model for JPEG Baseline when RGB has JFIF header or incorrect components
    return !keepRgbForLossyJpeg && !rgbStream;
  }

  private static boolean shouldConvertYbr2Rgb(
      PhotometricInterpretation pmi, String tsuid, BooleanSupplier isYbrModel) {
    return switch (pmi) {
      case MONOCHROME1, MONOCHROME2, PALETTE_COLOR, YBR_ICT, YBR_RCT -> false;
      default ->
          switch (tsuid) {
            // Only apply for IJG native decoder
            case UID.JPEGBaseline8Bit,
                UID.JPEGExtended12Bit,
                UID.JPEGSpectralSelectionNonHierarchical68,
                UID.JPEGFullProgressionNonHierarchical1012 ->
                isYbrModel.getAsBoolean();
            default -> pmi.name().startsWith("YBR");
          };
    };
  }

  /** Builds segmented input stream for frame data access. */
  private ExtendSegmentedInputImageStream buildSegmentedImageInputStream(
      int frameIndex, Fragments fragments, BulkData bulkData) throws IOException {
    ImageDescriptor desc = getImageDescriptor();
    if (bulkData != null && fragments == null) {
      return buildBulkDataStream(frameIndex, bulkData, desc);
    } else if (fragments != null) {
      return buildFragmentedStream(frameIndex, fragments, desc);
    } else {
      throw new IOException("Neither fragments nor BulkData available");
    }
  }

  private ExtendSegmentedInputImageStream buildBulkDataStream(
      int frameIndex, BulkData bulkData, ImageDescriptor desc) {
    int frameLength =
        desc.getPhotometricInterpretation()
            .frameLength(
                desc.getColumns(), desc.getRows(), desc.getSamples(), desc.getBitsAllocated());

    long[] offsets = {bulkData.offset() + (long) frameIndex * frameLength};
    int[] lengths = {frameLength};

    return new ExtendSegmentedInputImageStream(dis.getPath(), offsets, lengths, desc);
  }

  private ExtendSegmentedInputImageStream buildFragmentedStream(
      int frameIndex, Fragments fragments, ImageDescriptor desc) throws IOException {
    int fragmentCount = fragments.size();
    int frameCount = desc.getFrames();

    return frameCount >= fragmentCount - 1
        ? buildSingleFragmentStream(frameIndex, fragments, fragmentCount)
        : buildMultiFragmentStream(frameIndex, fragments, frameCount, fragmentCount);
  }

  private ExtendSegmentedInputImageStream buildSingleFragmentStream(
      int frameIndex, Fragments fragments, int fragmentCount) {
    int index = Math.min(frameIndex + 1, fragmentCount - 1);
    BulkData bulkData = (BulkData) fragments.get(index);

    long[] offsets = {bulkData.offset()};
    int[] lengths = {bulkData.length()};

    return new ExtendSegmentedInputImageStream(
        dis.getPath(), offsets, lengths, getImageDescriptor());
  }

  private ExtendSegmentedInputImageStream buildMultiFragmentStream(
      int frameIndex, Fragments fragments, int frameCount, int fragmentCount) throws IOException {

    return frameCount == 1
        ? buildAllFragmentsStream(frameIndex, fragments, fragmentCount)
        : buildPerFrameFragmentStream(frameIndex, fragments, frameCount, fragmentCount);
  }

  private ExtendSegmentedInputImageStream buildAllFragmentsStream(
      int frameIndex, Fragments fragments, int fragmentCount) {
    long[] offsets = new long[fragmentCount - 1];
    int[] lengths = new int[offsets.length];

    for (int i = 0; i < lengths.length; i++) {
      BulkData bulkData = (BulkData) fragments.get(i + frameIndex + 1);
      offsets[i] = bulkData.offset();
      lengths[i] = bulkData.length();
    }

    return new ExtendSegmentedInputImageStream(
        dis.getPath(), offsets, lengths, getImageDescriptor());
  }

  private ExtendSegmentedInputImageStream buildPerFrameFragmentStream(
      int frameIndex, Fragments fragments, int frameCount, int fragmentCount) throws IOException {
    if (fragmentsPositions.isEmpty()) {
      identifyFrameFragments(fragments, fragmentCount, frameCount);
    }

    if (fragmentsPositions.size() != frameCount) {
      throw new IOException(
          "Cannot match fragments to frames: " + fragmentsPositions.size() + " vs " + frameCount);
    }

    int startFragment = fragmentsPositions.get(frameIndex);
    int endFragment =
        (frameIndex + 1) >= fragmentsPositions.size()
            ? fragmentCount
            : fragmentsPositions.get(frameIndex + 1);

    long[] offsets = new long[endFragment - startFragment];
    int[] lengths = new int[offsets.length];

    for (int i = 0; i < offsets.length; i++) {
      BulkData bulkData = (BulkData) fragments.get(startFragment + i);
      offsets[i] = bulkData.offset();
      lengths[i] = bulkData.length();
    }

    return new ExtendSegmentedInputImageStream(
        dis.getPath(), offsets, lengths, getImageDescriptor());
  }

  /**
   * Finds the first fragment of each frame: from the Basic Offset Table (PS3.5 A.4), otherwise from
   * the start marker of each fragment. The Extended Offset Table is not read: it is only allowed
   * with one fragment per frame.
   */
  private void identifyFrameFragments(Fragments fragments, int fragmentCount, int frameCount)
      throws IOException {
    Path path = dis.getPath();
    try (SeekableByteChannel channel = Files.newByteChannel(path, StandardOpenOption.READ)) {
      List<Integer> starts =
          framesFromOffsets(fragments, readBasicOffsetTable(channel, fragments.get(0), frameCount));
      if (starts.isEmpty()) {
        for (int i = 1; i < fragmentCount; i++) {
          if (isFrameStart(channel, (BulkData) fragments.get(i))) {
            starts.add(i);
          }
        }
      }
      fragmentsPositions.addAll(starts);
    }
  }

  /** Reads a Basic Offset Table of {@code frameCount} values, or null when it has another size. */
  private static long[] readBasicOffsetTable(
      SeekableByteChannel channel, Object value, int frameCount) throws IOException {
    int length = 4 * frameCount;
    ByteBuffer buffer;
    if (value instanceof byte[] b && b.length == length) {
      buffer = ByteBuffer.wrap(b);
    } else if (value instanceof BulkData bulk && bulk.length() == length) {
      buffer = ByteBuffer.allocate(length);
      channel.position(bulk.offset());
      while (buffer.hasRemaining() && channel.read(buffer) > 0) {
        // read the whole table
      }
      buffer.flip();
    } else {
      return null;
    }
    if (buffer.remaining() != length) {
      return null;
    }
    buffer.order(ByteOrder.LITTLE_ENDIAN);
    long[] offsets = new long[frameCount];
    for (int i = 0; i < frameCount; i++) {
      offsets[i] = Integer.toUnsignedLong(buffer.getInt());
    }
    return offsets;
  }

  /**
   * Maps the offsets of an offset table, counted from the first byte of the first fragment item, to
   * fragment indexes; empty when an offset is not the start of a fragment item.
   */
  private static List<Integer> framesFromOffsets(Fragments fragments, long[] offsets) {
    List<Integer> starts = new ArrayList<>();
    if (offsets == null) {
      return starts;
    }
    long first = ((BulkData) fragments.get(1)).offset();
    int fragment = 1;
    for (long offset : offsets) {
      while (fragment < fragments.size()
          && ((BulkData) fragments.get(fragment)).offset() - first < offset) {
        fragment++;
      }
      if (fragment == fragments.size()
          || ((BulkData) fragments.get(fragment)).offset() - first != offset) {
        return new ArrayList<>();
      }
      starts.add(fragment++);
    }
    return starts;
  }

  /** Tells whether a fragment starts a JPEG, JPEG-LS, JPEG 2000 or JPEG XL stream. */
  private static boolean isFrameStart(SeekableByteChannel channel, BulkData bulk)
      throws IOException {
    ByteBuffer head = ByteBuffer.allocate(Math.min(12, Math.max(bulk.length(), 0)));
    channel.position(bulk.offset());
    while (head.hasRemaining() && channel.read(head) > 0) {
      // read the signature
    }
    byte[] b = Arrays.copyOf(head.array(), head.position());
    return startsWith(b, 0xFF, 0xD8, 0xFF) // JPEG and JPEG-LS SOI
        || startsWith(b, 0xFF, 0x4F, 0xFF, 0x51) // JPEG 2000 codestream SOC SIZ
        || startsWith(b, 0xFF, 0x0A) // JPEG XL codestream
        || startsWith(b, 0, 0, 0, 0x0C, 0x6A, 0x50, 0x20, 0x20) // JP2 signature box
        || startsWith(b, 0, 0, 0, 0x0C, 0x4A, 0x58, 0x4C, 0x20); // JPEG XL container
  }

  private static boolean startsWith(byte[] bytes, int... signature) {
    if (bytes.length < signature.length) {
      return false;
    }
    for (int i = 0; i < signature.length; i++) {
      if ((bytes[i] & 0xFF) != signature[i]) {
        return false;
      }
    }
    return true;
  }

  protected DicomImageReadParam ensureDicomParam(ImageReadParam param) {
    if (param instanceof DicomImageReadParam dicomParam) {
      return dicomParam;
    }
    return param == null ? new DicomImageReadParam() : new DicomImageReadParam(param);
  }

  private void resetInternalState() {
    StreamUtil.safeClose(dis);
    dis = null;
    bdis = null;
    fragmentsPositions.clear();
    inflatedPixelData = null;
  }

  private void checkFrameIndex(int frameIndex) {
    int maxFrames = getImageDescriptor().getFrames();
    if (frameIndex < 0 || frameIndex >= maxFrames) {
      throw new IndexOutOfBoundsException(
          "Frame index %d exceeds available frames (%d)".formatted(frameIndex, maxFrames));
    }
  }

  @Override
  public void dispose() {
    resetInternalState();
  }

  // Static utility methods

  public static ImageCV applyReleaseImageAfterProcessing(
      ImageCV imageCV, DicomImageReadParam param) {
    if (isReleaseImageAfterProcessing(param)) {
      imageCV.setReleasedAfterProcessing(true);
    }
    return imageCV;
  }

  public static boolean isReleaseImageAfterProcessing(DicomImageReadParam param) {
    return param != null && param.getReleaseImageAfterProcessing().orElse(Boolean.FALSE);
  }

  public static void closeMat(Mat mat) {
    if (mat != null) {
      mat.release();
    }
  }

  /** Checks if the transfer syntax is supported by this reader. */
  public static boolean isSupportedSyntax(String uid) {
    return switch (uid) {
      case UID.ImplicitVRLittleEndian,
          UID.ExplicitVRLittleEndian,
          UID.ExplicitVRBigEndian,
          UID.RLELossless,
          UID.JPEGBaseline8Bit,
          UID.JPEGExtended12Bit,
          UID.JPEGSpectralSelectionNonHierarchical68,
          UID.JPEGFullProgressionNonHierarchical1012,
          UID.JPEGLossless,
          UID.JPEGLosslessSV1,
          UID.JPEGLSLossless,
          UID.JPEGLSNearLossless,
          UID.JPEG2000Lossless,
          UID.JPEG2000,
          UID.JPEG2000MCLossless,
          UID.JPEG2000MC,
          UID.HTJ2KLossless,
          UID.HTJ2KLosslessRPCL,
          UID.HTJ2K,
          UID.JPEGXL,
          UID.JPEGXLLossless,
          UID.JPEGXLJPEGRecompression,
          UID.EncapsulatedUncompressedExplicitVRLittleEndian,
          UID.DeflatedImageFrameCompression ->
          true;
      default -> false;
    };
  }

  // Private utility methods for resource management

  private static boolean shouldBeBulkData(
      List<ItemPointer> itemPointer,
      String privateCreator,
      int tag,
      org.dcm4che3.data.VR vr,
      long length) {
    int tagNormalized = TagUtils.normalizeRepeatingGroup(tag);

    if (tagNormalized == Tag.WaveformData) {
      return itemPointer.size() == 1 && itemPointer.get(0).sequenceTag == Tag.WaveformSequence;
    }

    if (BULK_TAGS.contains(tagNormalized)) {
      return itemPointer.isEmpty();
    }

    if (TagUtils.isPrivateTag(tag)) {
      return length > 1000; // Don't read private values larger than 1KB into memory
    }

    return switch (vr) {
      case OB, OD, OF, OL, OW, UN -> length > 64;
      default -> false;
    };
  }

  /**
   * Whether the transfer syntax is one of the two that encapsulate native frames, one fragment per
   * frame: Encapsulated Uncompressed Explicit VR Little Endian, and Deflated Image Frame
   * Compression, where each frame is deflated on its own (RFC 1951, without a zlib header).
   */
  static boolean isEncapsulatedNative(String tsuid) {
    return UID.EncapsulatedUncompressedExplicitVRLittleEndian.equals(tsuid)
        || UID.DeflatedImageFrameCompression.equals(tsuid);
  }

  private PlanarImage readEncapsulatedNative(
      byte[] data, String tsuid, ImageDescriptor desc, DicomImageReadParam param)
      throws IOException {
    int frameLength =
        desc.getPhotometricInterpretation()
            .frameLength(
                desc.getColumns(), desc.getRows(), desc.getSamples(), desc.getBitsAllocated());
    byte[] frame = nativeFrame(data, tsuid, frameLength);
    // The frame is little endian whatever the VR of the fragments (OB)
    ImageCV imageCV =
        readRawMat(
            toMat(frame),
            signedFlag(TransferSyntaxType.NATIVE, desc, true),
            desc,
            Math.max(1, desc.getBitsAllocated() / 8));
    if (imageCV.empty()) {
      throw new IOException("Cannot decode the pixel data of a frame (%s)".formatted(tsuid));
    }
    return applyReleaseImageAfterProcessing(StoredValues.normalize(imageCV, desc, true), param);
  }

  /** The native bytes of one frame of an encapsulated native syntax, without padding. */
  static byte[] nativeFrame(byte[] data, String tsuid, int frameLength) throws IOException {
    if (!UID.DeflatedImageFrameCompression.equals(tsuid)) {
      if (data.length < frameLength) {
        throw new IOException(
            "Pixel data truncated: %d bytes in the frame, %d expected"
                .formatted(data.length, frameLength));
      }
      return data.length == frameLength ? data : Arrays.copyOf(data, frameLength);
    }
    Inflater inflater = new Inflater(true);
    try {
      inflater.setInput(data);
      byte[] frame = new byte[frameLength];
      int n = 0;
      while (n < frameLength && !inflater.finished()) {
        int read = inflater.inflate(frame, n, frameLength - n);
        if (read == 0 && (inflater.needsInput() || inflater.needsDictionary())) {
          break;
        }
        n += read;
      }
      if (n < frameLength) {
        throw new IOException(
            "Pixel data truncated: %d bytes inflated, %d expected".formatted(n, frameLength));
      }
      return frame;
    } catch (DataFormatException e) {
      throw new IOException("Cannot inflate the frame", e);
    } finally {
      inflater.end();
    }
  }

  private static byte[] toArray(ByteBuffer byteBuffer) {
    ByteBuffer b = byteBuffer.duplicate();
    b.rewind();
    byte[] out = new byte[b.limit()];
    b.get(out);
    return out;
  }

  private static Mat toMat(byte[] data) {
    Mat buffer = new Mat(1, data.length, CvType.CV_8UC1);
    buffer.put(0, 0, data);
    return buffer;
  }

  private static Mat createMatFromBytes(ByteBuffer byteBuffer) {
    Mat buffer = new Mat(1, byteBuffer.limit(), CvType.CV_8UC1);
    buffer.put(0, 0, byteBuffer.array());
    return buffer;
  }

  private static MatOfDouble createMatOfDouble(long[] values) {
    return new MatOfDouble(Arrays.stream(values).asDoubleStream().toArray());
  }

  private static MatOfDouble createMatOfDouble(int[] values) {
    return new MatOfDouble(Arrays.stream(values).asDoubleStream().toArray());
  }
}
