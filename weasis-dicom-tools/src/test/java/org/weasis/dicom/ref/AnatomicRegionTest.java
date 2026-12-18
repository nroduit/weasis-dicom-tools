/*
 * Copyright (c) 2025 Weasis Team and other contributors.
 *
 * This program and the accompanying materials are made available under the terms of the Eclipse
 * Public License 2.0 which is available at https://www.eclipse.org/legal/epl-2.0, or the Apache
 * License, Version 2.0 which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 */
package org.weasis.dicom.ref;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Tag;
import org.dcm4che3.data.VR;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.DisplayNameGenerator.ReplaceUnderscores;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.weasis.core.util.StringUtil;
import org.weasis.dicom.junit.DefaultLocale;
import org.weasis.dicom.macro.Code;
import org.weasis.dicom.macro.ItemCode;
import org.weasis.dicom.ref.AnatomicBuilder.Category;
import org.weasis.dicom.ref.AnatomicBuilder.ExtendedCategory;

@DefaultLocale(language = "en", country = "US")
@DisplayNameGeneration(ReplaceUnderscores.class)
class AnatomicRegionTest {

  // Test data constants using real DICOM values
  private static final String CUSTOM_CODE_VALUE = "86381001";
  private static final String CUSTOM_CODE_MEANING = "Skin of trunk";
  private static final String CUSTOM_CONTEXT_UID = "1.2.840.3.5.98";
  private static final String CUSTOM_CONTEXT_IDENTIFIER = "C13";

  // Test data sets for parameterized tests
  private static final List<BodyPart> SAMPLE_BODY_PARTS =
      List.of(
          BodyPart.ABDOMEN, BodyPart.HEAD_AND_NECK, BodyPart.HEART, BodyPart.LUNG, BodyPart.BRAIN);

  private static final List<SurfacePart> SAMPLE_SURFACE_PARTS =
      List.of(SurfacePart.IRIS, SurfacePart.CORNEA, SurfacePart.SKIN, SurfacePart.HAIR);

  private static final List<AnatomicModifier> SAMPLE_MODIFIERS =
      List.of(
          AnatomicModifier.LEFT,
          AnatomicModifier.RIGHT,
          AnatomicModifier.BILATERAL,
          AnatomicModifier.SURFACE,
          AnatomicModifier.MARGINAL);

  @Nested
  class Constructor_Tests {

    @ParameterizedTest(name = "creates region with {0}")
    @EnumSource(
        value = BodyPart.class,
        names = {"ABDOMEN", "HEART", "BRAIN", "LUNG"})
    void creates_region_with_body_part(BodyPart bodyPart) {
      var region = new AnatomicRegion(bodyPart);

      assertEquals(bodyPart, region.getRegion());
      assertTrue(region.getModifiers().isEmpty());
      assertNull(region.getCategory());
    }

    @ParameterizedTest(name = "creates region with {0}")
    @EnumSource(
        value = SurfacePart.class,
        names = {"IRIS", "CORNEA", "SKIN", "HAIR"})
    void creates_region_with_surface_part(SurfacePart surfacePart) {
      var region = new AnatomicRegion(surfacePart);

      assertEquals(surfacePart, region.getRegion());
      assertTrue(region.getModifiers().isEmpty());
      assertNull(region.getCategory());
    }

    @Test
    void creates_region_with_category_and_modifiers() {
      var modifiers = Set.of(AnatomicModifier.BILATERAL, AnatomicModifier.SURFACE);

      var region = new AnatomicRegion(Category.COMMON, BodyPart.ABDOMEN, modifiers);

      assertEquals(BodyPart.ABDOMEN, region.getRegion());
      assertEquals(Category.COMMON, region.getCategory());
      assertEquals(modifiers, region.getModifiers());
    }

    @Test
    void handles_null_modifiers_gracefully() {
      var region = new AnatomicRegion(Category.COMMON, BodyPart.ABDOMEN, null);

      assertEquals(BodyPart.ABDOMEN, region.getRegion());
      assertEquals(Category.COMMON, region.getCategory());
      assertNotNull(region.getModifiers());
      assertTrue(region.getModifiers().isEmpty());
    }

    @Test
    void throws_exception_for_null_region() {
      assertThrows(NullPointerException.class, () -> new AnatomicRegion(null));
      assertThrows(
          NullPointerException.class, () -> new AnatomicRegion(Category.COMMON, null, null));
    }

    @Test
    void handles_null_category_gracefully() {
      var modifiers = Set.of(AnatomicModifier.LEFT);

      var region = new AnatomicRegion(null, BodyPart.HEAD_AND_NECK, modifiers);

      assertEquals(BodyPart.HEAD_AND_NECK, region.getRegion());
      assertNull(region.getCategory());
      assertEquals(modifiers, region.getModifiers());
    }

    @ParameterizedTest
    @EnumSource(Category.class)
    void creates_region_with_all_standard_categories(Category category) {
      var region = new AnatomicRegion(category, BodyPart.ABDOMEN, Set.of());

      assertEquals(BodyPart.ABDOMEN, region.getRegion());
      assertEquals(category, region.getCategory());
    }
  }

  @Nested
  class Modifier_Management_Tests {

    private AnatomicRegion region;

    @BeforeEach
    void setUp() {
      region = new AnatomicRegion(BodyPart.ABDOMEN);
    }

    @ParameterizedTest(name = "adds {0} modifier correctly")
    @EnumSource(
        value = AnatomicModifier.class,
        names = {"LEFT", "RIGHT", "BILATERAL", "SURFACE", "MARGINAL"})
    void adds_modifier_correctly(AnatomicModifier modifier) {
      region.addModifier(modifier);

      assertTrue(region.getModifiers().contains(modifier));
      assertEquals(1, region.getModifiers().size());
    }

    @ParameterizedTest(name = "removes {0} modifier correctly")
    @EnumSource(
        value = AnatomicModifier.class,
        names = {"LEFT", "RIGHT", "BILATERAL", "SURFACE", "MARGINAL"})
    void removes_modifier_correctly(AnatomicModifier modifier) {
      region.addModifier(modifier);
      assertTrue(region.getModifiers().contains(modifier));

      region.removeModifier(modifier);

      assertFalse(region.getModifiers().contains(modifier));
      assertTrue(region.getModifiers().isEmpty());
    }

    @Test
    void handles_multiple_modifiers() {
      var modifiers =
          List.of(AnatomicModifier.LEFT, AnatomicModifier.SURFACE, AnatomicModifier.MARGINAL);
      modifiers.forEach(region::addModifier);

      assertEquals(modifiers.size(), region.getModifiers().size());
      modifiers.forEach(modifier -> assertTrue(region.getModifiers().contains(modifier)));
    }

    @Test
    void does_not_add_duplicate_modifiers() {
      region.addModifier(AnatomicModifier.BILATERAL);
      region.addModifier(AnatomicModifier.BILATERAL);

      assertEquals(1, region.getModifiers().size());
      assertTrue(region.getModifiers().contains(AnatomicModifier.BILATERAL));
    }

    @Test
    void removing_non_existent_modifier_is_noop() {
      assertDoesNotThrow(() -> region.removeModifier(AnatomicModifier.RIGHT));
      assertTrue(region.getModifiers().isEmpty());
    }

    @Test
    void handles_null_modifier_operations_gracefully() {
      assertDoesNotThrow(() -> region.addModifier(null));
      assertDoesNotThrow(() -> region.removeModifier(null));
    }

    @TestFactory
    Stream<DynamicTest> modifier_operations_with_various_combinations() {
      return SAMPLE_MODIFIERS.stream()
          .map(modifier ->
              DynamicTest.dynamicTest(
                  "Add and remove " + modifier.name(),
                  () -> {
                    var testRegion = new AnatomicRegion(BodyPart.LUNG);
                    testRegion.addModifier(modifier);
                    assertTrue(testRegion.getModifiers().contains(modifier));

                    testRegion.removeModifier(modifier);
                    assertFalse(testRegion.getModifiers().contains(modifier));
                  }));
    }
  }

  @Nested
  class DICOM_Read_Tests {

    @Test
    void returns_null_for_null_attributes() {
      assertNull(AnatomicRegion.read(null));
    }

    @Test
    void returns_null_for_empty_attributes() {
      assertNull(AnatomicRegion.read(new Attributes()));
    }

    @ParameterizedTest(name = "reads {0} from legacy body part examined")
    @MethodSource("bodyPartsWithLegacyCodes")
    void reads_anatomic_region_from_legacy_body_part_examined(BodyPart bodyPart) {
      var dcm = createAttributesWithLegacyCode(bodyPart.getLegacyCode());

      var region = AnatomicRegion.read(dcm);

      assertNotNull(region);
      assertEquals(bodyPart, region.getRegion());
      assertTrue(region.getModifiers().isEmpty());
      assertNull(region.getCategory());
    }

    @Test
    void reads_body_part_with_modifiers_from_anatomic_region_sequence() {
      var dcm = new Attributes();
      var regionAttr = createCodeAttributes(BodyPart.HEAD_AND_NECK);
      var modifiers = List.of(AnatomicModifier.LEFT, AnatomicModifier.SURFACE);
      addModifiersToRegion(regionAttr, modifiers);
      dcm.newSequence(Tag.AnatomicRegionSequence, 1).add(regionAttr);

      var region = AnatomicRegion.read(dcm);

      assertNotNull(region);
      assertEquals(BodyPart.HEAD_AND_NECK, region.getRegion());
      assertEquals(modifiers.size(), region.getModifiers().size());
      modifiers.forEach(modifier -> assertTrue(region.getModifiers().contains(modifier)));
    }

    @Test
    void reads_surface_part_from_anatomic_region_sequence() {
      var dcm = new Attributes();
      var regionAttr = createCodeAttributes(SurfacePart.IRIS);
      addModifiersToRegion(regionAttr, List.of(AnatomicModifier.RIGHT));
      dcm.newSequence(Tag.AnatomicRegionSequence, 1).add(regionAttr);

      var region = AnatomicRegion.read(dcm);

      assertNotNull(region);
      assertEquals(SurfacePart.IRIS, region.getRegion());
      assertEquals(1, region.getModifiers().size());
      assertTrue(region.getModifiers().contains(AnatomicModifier.RIGHT));
    }

    @Test
    void reads_custom_other_part_with_category_and_modifiers() {
      var dcm = createAttributesWithLaterality("U"); // Unknown laterality
      var regionAttr = createOtherPartAttributes();
      addModifiersToRegion(regionAttr, List.of(AnatomicModifier.SURFACE));
      dcm.newSequence(Tag.AnatomicRegionSequence, 1).add(regionAttr);

      var region = AnatomicRegion.read(dcm);

      assertNotNull(region);
      assertInstanceOf(OtherPart.class, region.getRegion());
      assertEquals(CUSTOM_CODE_VALUE, region.getRegion().getCodeValue());
      assertNull(region.getRegion().getLegacyCode());
      assertEquals(CUSTOM_CODE_MEANING, region.getRegion().getCodeMeaning());
      assertFalse(region.getRegion().isPaired());
      assertEquals(CodingScheme.SCT, region.getRegion().getCodingScheme());
      assertTrue(region.getModifiers().contains(AnatomicModifier.SURFACE));
    }

    @Test
    void returns_null_when_code_value_is_missing() {
      var dcm = new Attributes();
      var regionAttr = new Attributes();
      regionAttr.setString(Tag.CodeMeaning, VR.LO, "Some meaning");
      regionAttr.setString(Tag.CodingSchemeDesignator, VR.SH, CodingScheme.SCT.getDesignator());
      dcm.newSequence(Tag.AnatomicRegionSequence, 1).add(regionAttr);

      assertNull(AnatomicRegion.read(dcm));
    }

    @ParameterizedTest(name = "infers pairing from laterality {0}")
    @ValueSource(strings = {"L", "R", "B"})
    void infers_paired_from_laterality_even_without_modifiers(String laterality) {
      var dcm = createAttributesWithLaterality(laterality);
      var regionAttr = createCodeAttributes(createOtherPart(false));
      dcm.newSequence(Tag.AnatomicRegionSequence, 1).add(regionAttr);

      var region = AnatomicRegion.read(dcm);

      assertNotNull(region);
      assertTrue(region.getRegion().isPaired());
    }

    @ParameterizedTest(name = "handles {0} modifier for pairing determination")
    @EnumSource(
        value = AnatomicModifier.class,
        names = {"LEFT", "RIGHT", "BILATERAL"})
    void handles_laterality_modifier_in_pairing_determination(AnatomicModifier lateralityModifier) {
      var dcm = new Attributes();
      var regionAttr = createCodeAttributes(createOtherPart(false));
      addModifiersToRegion(regionAttr, List.of(lateralityModifier));
      dcm.newSequence(Tag.AnatomicRegionSequence, 1).add(regionAttr);

      var region = AnatomicRegion.read(dcm);

      assertNotNull(region);
      assertTrue(region.getRegion().isPaired());
    }

    @Test
    void does_not_infer_pairing_from_unknown_laterality() {
      var dcm = createAttributesWithLaterality("U");
      var regionAttr = createCodeAttributes(createOtherPart(false));
      dcm.newSequence(Tag.AnatomicRegionSequence, 1).add(regionAttr);

      var region = AnatomicRegion.read(dcm);

      assertNotNull(region);
      assertFalse(region.getRegion().isPaired());
    }

    @ParameterizedTest(name = "reads {0} as the chest region of PS3.16 Table L-1")
    @ValueSource(strings = {"CHEST", "THORAX"})
    void reads_chest_and_thorax_as_the_chest_region(String bodyPartExamined) {
      var region = AnatomicRegion.read(createAttributesWithLegacyCode(bodyPartExamined));

      assertNotNull(region);
      assertEquals(BodyPart.CHEST, region.getRegion());
      assertEquals("816094009", region.getRegion().getCodeValue());
      assertEquals("CHEST", region.getRegion().getLegacyCode());
    }

    private static Stream<Arguments> bodyPartsWithLegacyCodes() {
      return Stream.of(BodyPart.values())
          .filter(bp -> StringUtil.hasText(bp.getLegacyCode()))
          .limit(5) // Limit for test performance
          .map(Arguments::of);
    }
  }

  @Nested
  class DICOM_Write_Tests {

    @Test
    void handles_null_parameters_gracefully() {
      assertDoesNotThrow(() -> AnatomicRegion.write(null, null));
      assertDoesNotThrow(() -> AnatomicRegion.write(new Attributes(), null));
      assertDoesNotThrow(() -> AnatomicRegion.write(null, new AnatomicRegion(BodyPart.ABDOMEN)));
    }

    @Test
    void writes_body_part_with_legacy_code_and_modifiers() {
      var region = new AnatomicRegion(BodyPart.ABDOMEN);
      var modifiers = List.of(AnatomicModifier.LEFT, AnatomicModifier.SURFACE);
      modifiers.forEach(region::addModifier);

      var dcm = new Attributes();
      AnatomicRegion.write(dcm, region);

      assertEquals(BodyPart.ABDOMEN.getLegacyCode(), dcm.getString(Tag.BodyPartExamined));

      var written = dcm.getNestedDataset(Tag.AnatomicRegionSequence);
      assertNotNull(written);

      var code = new Code(written);
      assertEquals(BodyPart.ABDOMEN.getCodingScheme(), code.getCodingScheme());
      assertEquals(BodyPart.ABDOMEN.getCodeValue(), code.getExistingCodeValue());
      assertEquals(BodyPart.ABDOMEN.getCodeMeaning(), code.getCodeMeaning());

      var modSeq = written.getSequence(Tag.AnatomicRegionModifierSequence);
      assertNotNull(modSeq);
      assertEquals(modifiers.size(), modSeq.size());
    }

    @Test
    void writes_surface_part_without_legacy_code() {
      var region = new AnatomicRegion(SurfacePart.IRIS);

      var dcm = new Attributes();
      AnatomicRegion.write(dcm, region);

      assertFalse(StringUtil.hasText(dcm.getString(Tag.BodyPartExamined)));

      var written = dcm.getNestedDataset(Tag.AnatomicRegionSequence);
      assertNotNull(written);
      var code = new Code(written);
      assertEquals(SurfacePart.IRIS.getCodeValue(), code.getExistingCodeValue());
    }

    @Test
    void writes_custom_other_part_with_category_context() {
      var other = new OtherPart(CUSTOM_CODE_VALUE, CUSTOM_CODE_MEANING, CodingScheme.SCT, false);
      var region = new AnatomicRegion(Category.COMMON, other, Collections.emptySet());

      var dcm = new Attributes();
      AnatomicRegion.write(dcm, region);

      var written = dcm.getNestedDataset(Tag.AnatomicRegionSequence);
      var code = new Code(written);

      assertEquals(Category.COMMON.getContextUID(), code.getContextUID());
      assertEquals(Category.COMMON.getIdentifier(), code.getContextIdentifier());
    }

    @ParameterizedTest
    @EnumSource(BodyPart.class)
    void writes_region_without_modifiers(BodyPart bodyPart) {
      var region = new AnatomicRegion(bodyPart);

      var dcm = new Attributes();
      AnatomicRegion.write(dcm, region);

      var written = dcm.getNestedDataset(Tag.AnatomicRegionSequence);
      assertNotNull(written);
      assertNull(written.getSequence(Tag.AnatomicRegionModifierSequence));
    }

    @Test
    void writes_region_with_empty_modifier_set() {
      var region = new AnatomicRegion(null, BodyPart.HEAD_AND_NECK, new HashSet<>());

      var dcm = new Attributes();
      AnatomicRegion.write(dcm, region);

      var written = dcm.getNestedDataset(Tag.AnatomicRegionSequence);
      assertNotNull(written);
      assertNull(written.getSequence(Tag.AnatomicRegionModifierSequence));
    }
  }

  @Nested
  class Round_Trip_Serialization_Tests {

    @ParameterizedTest(name = "maintains integrity for {0}")
    @MethodSource("org.weasis.dicom.ref.AnatomicRegionTest#sampleBodyParts")
    void maintains_data_integrity_through_write_read_cycle_for_body_parts(BodyPart bodyPart) {
      var original = new AnatomicRegion(bodyPart);
      original.addModifier(AnatomicModifier.LEFT);

      var dcm = new Attributes();
      AnatomicRegion.write(dcm, original);
      var parsed = AnatomicRegion.read(dcm);

      assertNotNull(parsed);
      assertEquals(original.getRegion(), parsed.getRegion());
      assertEquals(original.getModifiers(), parsed.getModifiers());
    }

    @ParameterizedTest(name = "maintains integrity for {0}")
    @MethodSource("org.weasis.dicom.ref.AnatomicRegionTest#sampleSurfaceParts")
    void maintains_data_integrity_through_write_read_cycle_for_surface_parts(
        SurfacePart surfacePart) {
      var original = new AnatomicRegion(surfacePart);
      original.addModifier(AnatomicModifier.SURFACE);

      var dcm = new Attributes();
      AnatomicRegion.write(dcm, original);
      var parsed = AnatomicRegion.read(dcm);

      assertNotNull(parsed);
      assertEquals(original.getRegion().getCodeValue(), parsed.getRegion().getCodeValue());
      assertEquals(original.getModifiers(), parsed.getModifiers());
    }

    @Test
    void maintains_data_integrity_through_write_read_cycle_for_other_part() {
      var other = new OtherPart(CUSTOM_CODE_VALUE, CUSTOM_CODE_MEANING, CodingScheme.SCT, true);
      var original = new AnatomicRegion(Category.COMMON, other, Set.of(AnatomicModifier.RIGHT));

      var dcm = new Attributes();
      AnatomicRegion.write(dcm, original);
      var parsed = AnatomicRegion.read(dcm);

      assertNotNull(parsed);
      assertEquals(original.getRegion().getCodeValue(), parsed.getRegion().getCodeValue());
      assertEquals(original.getRegion().getCodeMeaning(), parsed.getRegion().getCodeMeaning());
      assertEquals(original.getRegion().isPaired(), parsed.getRegion().isPaired());
      assertEquals(original.getModifiers(), parsed.getModifiers());
    }
  }

  @Nested
  class Context_Group_Extension_Tests {

    private static final String CREATOR_UID = "1.2.840.3.5.97.1";

    private final ExtendedCategory extended =
        new ExtendedCategory(Category.ALL_REGIONS, CREATOR_UID, "Extended regions");
    private final AnatomicItem privateItem =
        new PrivateItem("HUG-1", "Private region", CodingScheme.DCM);

    @BeforeEach
    void register() {
      AnatomicBuilder.registerCategory(extended, List.of(BodyPart.ABDOMEN, privateItem));
    }

    @AfterEach
    void unregister() {
      AnatomicBuilder.unregisterCategory(extended);
    }

    @Test
    void writes_the_extension_attributes_for_a_private_code() {
      var dcm = new Attributes();
      AnatomicRegion.write(dcm, new AnatomicRegion(extended, privateItem, null));

      var code = new Code(dcm.getNestedDataset(Tag.AnatomicRegionSequence));
      assertEquals(Category.ALL_REGIONS.getContextUID(), code.getContextUID());
      assertEquals(Category.ALL_REGIONS.getIdentifier(), code.getContextIdentifier());
      assertEquals("Y", code.getContextGroupExtensionFlag());
      assertEquals(CREATOR_UID, code.getContextGroupExtensionCreatorUID());
    }

    @Test
    void writes_no_extension_attributes_for_a_standard_code_of_the_extension() {
      var dcm = new Attributes();
      AnatomicRegion.write(dcm, new AnatomicRegion(extended, BodyPart.ABDOMEN, null));

      var code = new Code(dcm.getNestedDataset(Tag.AnatomicRegionSequence));
      assertEquals(Category.ALL_REGIONS.getContextUID(), code.getContextUID());
      assertNull(code.getContextGroupExtensionFlag());
      assertNull(code.getContextGroupExtensionCreatorUID());
    }

    @Test
    void reads_back_the_extension_category_and_its_private_item() {
      var original = new AnatomicRegion(extended, privateItem, Set.of(AnatomicModifier.LEFT));
      var dcm = new Attributes();
      AnatomicRegion.write(dcm, original);

      var parsed = AnatomicRegion.read(dcm);
      assertNotNull(parsed);
      assertEquals(extended, parsed.getCategory());
      assertEquals(privateItem, parsed.getRegion());
      assertEquals(original.getModifiers(), parsed.getModifiers());
    }

    @Test
    void reads_the_standard_category_when_the_extension_is_not_registered() {
      var dcm = new Attributes();
      AnatomicRegion.write(dcm, new AnatomicRegion(extended, privateItem, null));
      AnatomicBuilder.unregisterCategory(extended);

      var parsed = AnatomicRegion.read(dcm);
      assertNotNull(parsed);
      assertEquals(Category.ALL_REGIONS, parsed.getCategory());
      assertInstanceOf(OtherPart.class, parsed.getRegion());
      assertEquals(privateItem.getCodeValue(), parsed.getRegion().getCodeValue());
    }
  }

  private record PrivateItem(String codeValue, String codeMeaning, CodingScheme codingScheme)
      implements AnatomicItem {

    @Override
    public String getCodeValue() {
      return codeValue;
    }

    @Override
    public String getCodeMeaning() {
      return codeMeaning;
    }

    @Override
    public CodingScheme getCodingScheme() {
      return codingScheme;
    }

    @Override
    public String getLegacyCode() {
      return null;
    }

    @Override
    public boolean isPaired() {
      return false;
    }

    @Override
    public boolean isContextGroupExtension() {
      return true;
    }
  }

  @Nested
  class String_Representation_Tests {

    @Test
    void formats_region_without_modifiers_correctly() {
      var region = new AnatomicRegion(BodyPart.ABDOMEN);

      assertEquals(BodyPart.ABDOMEN.getCodeMeaning(), region.toString());
    }

    @Test
    void formats_region_with_single_modifier_correctly() {
      var region = new AnatomicRegion(SurfacePart.IRIS);
      region.addModifier(AnatomicModifier.LEFT);

      var expected =
          SurfacePart.IRIS.getCodeMeaning() + " (" + AnatomicModifier.LEFT.getCodeMeaning() + ")";
      assertEquals(expected, region.toString());
    }

    @Test
    void formats_region_with_multiple_modifiers_correctly() {
      var region = new AnatomicRegion(BodyPart.HEAD_AND_NECK);
      region.addModifier(AnatomicModifier.LEFT);
      region.addModifier(AnatomicModifier.SURFACE);

      var result = region.toString();
      assertTrue(result.startsWith(BodyPart.HEAD_AND_NECK.getCodeMeaning()));
      assertTrue(result.contains(AnatomicModifier.LEFT.getCodeMeaning()));
      assertTrue(result.contains(AnatomicModifier.SURFACE.getCodeMeaning()));
      assertTrue(result.contains("("));
      assertTrue(result.contains(")"));
    }

    @Test
    void handles_empty_modifier_set_in_string_representation() {
      var region = new AnatomicRegion(null, BodyPart.HEAD_AND_NECK, new HashSet<>());

      assertEquals(BodyPart.HEAD_AND_NECK.getCodeMeaning(), region.toString());
    }
  }

  @Nested
  class Edge_Cases_and_Error_Handling_Tests {

    @Test
    void handles_legacy_code_lookup_correctly() {
      var dcm = createAttributesWithLegacyCode(BodyPart.HEAD_AND_NECK.getLegacyCode());

      var region = AnatomicRegion.read(dcm);

      assertNotNull(region);
      assertEquals(BodyPart.HEAD_AND_NECK, region.getRegion());
    }

    @Test
    void keeps_an_unknown_legacy_code_as_a_term_written_back_alone() {
      var region = AnatomicRegion.read(createAttributesWithLegacyCode(" TETE "));

      assertNotNull(region);
      assertEquals(new BodyPartTerm("TETE"), region.getRegion());
      assertNull(region.getRegion().getCodeValue());
      assertTrue(region.getGroups().isEmpty());

      var out = new Attributes();
      AnatomicRegion.write(out, region);
      assertEquals("TETE", out.getString(Tag.BodyPartExamined));
      assertNull(out.getSequence(Tag.AnatomicRegionSequence), "a term has no code to write");
    }

    @ParameterizedTest
    @ValueSource(strings = {"SNM3", "99SDM", "snm3"})
    void reads_a_retired_code_under_an_older_snomed_designator(String designator) {
      var dcm = new Attributes();
      var item = new Attributes();
      item.setString(Tag.CodeValue, VR.SH, "T-04000");
      item.setString(Tag.CodingSchemeDesignator, VR.SH, designator);
      item.setString(Tag.CodeMeaning, VR.LO, "Breast");
      dcm.newSequence(Tag.AnatomicRegionSequence, 1).add(item);

      var region = AnatomicRegion.read(dcm);

      assertEquals(BodyPart.BREAST, region.getRegion());
      assertTrue(region.isIn(RegionGroup.BREAST));
    }

    @Test
    void reads_a_retired_snomed_rt_code_as_its_body_part() {
      var dcm = new Attributes();
      var item = new Attributes();
      item.setString(Tag.CodeValue, VR.SH, "T-28000");
      item.setString(Tag.CodingSchemeDesignator, VR.SH, "SRT");
      item.setString(Tag.CodeMeaning, VR.LO, "Lung");
      dcm.newSequence(Tag.AnatomicRegionSequence, 1).add(item);

      var region = AnatomicRegion.read(dcm);

      assertEquals(BodyPart.LUNG, region.getRegion());
      assertTrue(region.isIn(RegionGroup.CHEST));
    }

    @Test
    void reads_every_term_of_table_l1_including_the_former_gaps() {
      var upperLimb = AnatomicRegion.read(createAttributesWithLegacyCode("UPPERLIMB"));
      var aorta = AnatomicRegion.read(createAttributesWithLegacyCode("DESCAORTA"));

      assertAll(
          () -> assertEquals(BodyPart.UPPER_LIMB, upperLimb.getRegion()),
          () -> assertTrue(upperLimb.isIn(RegionGroup.UPPER_EXTREMITY)),
          () -> assertEquals("281130003", aorta.getRegion().getCodeValue()),
          () ->
              assertEquals(
                  BodyPart.URINARY_TRACT,
                  AnatomicRegion.read(createAttributesWithLegacyCode("URINARYTRACT")).getRegion()),
          () ->
              assertEquals(
                  BodyPart.STIFLE, AnatomicBuilder.getBodyPartFromRetiredSrtCode("T-15728")));
    }

    // Every code of CID 4031 (PS3.16, current edition) is a common body part
    @Test
    void every_common_anatomic_region_of_cid_4031_is_a_common_body_part() {
      List<String> cid4031 =
          List.of(
              "102292000",
              "110517009",
              "110621006",
              "110639002",
              "110861005",
              "113197003",
              "113257007",
              "1217253001",
              "1217254007",
              "1217256009",
              "1217257000",
              "122494005",
              "122495006",
              "122496007",
              "1231522001",
              "13648007",
              "13881006",
              "14742008",
              "14975008",
              "15776009",
              "16953009",
              "16982005",
              "2095001",
              "21306003",
              "22356005",
              "22943007",
              "24136001",
              "27949001",
              "28231008",
              "28273000",
              "29707007",
              "29836001",
              "30021000",
              "30315005",
              "303270005",
              "30608006",
              "32849002",
              "34402009",
              "34516001",
              "34707002",
              "361078006",
              "363654007",
              "371195002",
              "371398005",
              "38266002",
              "38848004",
              "39723000",
              "40983000",
              "41216001",
              "416152001",
              "416319003",
              "416550000",
              "416775004",
              "417437006",
              "421060004",
              "42575006",
              "431491007",
              "44567001",
              "45048000",
              "45289007",
              "4596009",
              "51299004",
              "53120007",
              "53505006",
              "53620006",
              "54019009",
              "54735007",
              "55024004",
              "56459004",
              "56873002",
              "58742003",
              "59066005",
              "61685007",
              "63337009",
              "64234005",
              "64688005",
              "66019005",
              "661005",
              "67734004",
              "68367000",
              "69536005",
              "69695003",
              "69930009",
              "70258002",
              "706342009",
              "70925003",
              "71341001",
              "71854001",
              "72001000",
              "72410000",
              "72696002",
              "737561001",
              "74386004",
              "74670003",
              "7569003",
              "76505004",
              "76752008",
              "774007",
              "7844006",
              "79601000",
              "79741001",
              "80144004",
              "80891009",
              "816092008",
              "816094009",
              "81745001",
              "818981001",
              "818982008",
              "85050009",
              "85562004",
              "85856004",
              "86598002",
              "87342007",
              "87953007",
              "89546000",
              "89837001",
              "91397008",
              "91609006",
              "955009");

      List<String> missing =
          cid4031.stream()
              .filter(c -> {
                BodyPart part = BodyPart.fromCode(c);
                return part == null || !part.isCommon();
              })
              .toList();

      assertEquals(List.of(), missing);
      assertEquals(cid4031.size(), AnatomicBuilder.getCommonBodyParts().size());
    }

    @Test
    void reads_the_former_code_of_the_descending_aorta() {
      var dcm = new Attributes();
      var item = new Attributes();
      item.setString(Tag.CodeValue, VR.SH, "32672002");
      item.setString(Tag.CodingSchemeDesignator, VR.SH, "SCT");
      item.setString(Tag.CodeMeaning, VR.LO, "Descending aorta");
      dcm.newSequence(Tag.AnatomicRegionSequence, 1).add(item);

      assertAll(
          () -> assertEquals(BodyPart.DESCENDING_AORTA, AnatomicRegion.read(dcm).getRegion()),
          () -> assertEquals(BodyPart.DESCENDING_AORTA, BodyPart.fromCode("32672002")));
    }

    @Test
    void reads_a_lower_case_legacy_code() {
      var region = AnatomicRegion.read(createAttributesWithLegacyCode("chest"));

      assertEquals(BodyPart.CHEST, region.getRegion());
    }

    @Test
    void exposes_the_groups_of_the_region() {
      var cap = new AnatomicRegion(BodyPart.CHEST_ABDOMEN_AND_PELVIS);
      var wholeBody = new AnatomicRegion(BodyPart.ENTIRE_BODY);

      assertAll(
          () ->
              assertEquals(
                  Set.of(RegionGroup.CHEST, RegionGroup.ABDOMEN, RegionGroup.PELVIS),
                  cap.getGroups()),
          () -> assertTrue(cap.isIn(RegionGroup.ABDOMEN)),
          () -> assertFalse(cap.isIn(RegionGroup.HEAD)),
          () ->
              assertTrue(
                  wholeBody.isIn(RegionGroup.LOWER_EXTREMITY), "whole body lies in every group"));
    }

    @ParameterizedTest(name = "handles {0} laterality")
    @ValueSource(strings = {"L", "R", "B", "U", "", "INVALID"})
    void handles_various_laterality_values(String laterality) {
      var dcm = createAttributesWithLaterality(laterality);
      var regionAttr = createCodeAttributes(createOtherPart(false));
      dcm.newSequence(Tag.AnatomicRegionSequence, 1).add(regionAttr);

      var region = AnatomicRegion.read(dcm);

      assertNotNull(region);
      boolean shouldBePaired = StringUtil.hasText(laterality) && !"U".equals(laterality);
      assertEquals(shouldBePaired, region.getRegion().isPaired());
    }
  }

  // ---------- Test data creation methods (prefer real data over mocks) ----------

  private static Stream<BodyPart> sampleBodyParts() {
    return SAMPLE_BODY_PARTS.stream();
  }

  private static Stream<SurfacePart> sampleSurfaceParts() {
    return SAMPLE_SURFACE_PARTS.stream();
  }

  private static Attributes createAttributesWithLegacyCode(String legacyCode) {
    var dcm = new Attributes();
    dcm.setString(Tag.BodyPartExamined, VR.CS, legacyCode);
    return dcm;
  }

  private static Attributes createAttributesWithLaterality(String laterality) {
    var dcm = new Attributes();
    dcm.setString(Tag.FrameLaterality, VR.CS, laterality);
    return dcm;
  }

  private static Attributes createCodeAttributes(ItemCode code) {
    var attrs = new Attributes();
    attrs.setString(Tag.CodeValue, VR.SH, code.getCodeValue());
    attrs.setString(Tag.CodingSchemeDesignator, VR.SH, code.getCodingScheme().getDesignator());
    attrs.setString(Tag.CodeMeaning, VR.LO, code.getCodeMeaning());
    return attrs;
  }

  private static Attributes createOtherPartAttributes() {
    var attrs = new Attributes();
    attrs.setString(Tag.CodeValue, VR.SH, CUSTOM_CODE_VALUE);
    attrs.setString(Tag.CodingSchemeDesignator, VR.SH, CodingScheme.SCT.getDesignator());
    attrs.setString(Tag.CodeMeaning, VR.LO, CUSTOM_CODE_MEANING);
    attrs.setString(Tag.ContextUID, VR.UI, CUSTOM_CONTEXT_UID);
    attrs.setString(Tag.ContextIdentifier, VR.SH, CUSTOM_CONTEXT_IDENTIFIER);
    return attrs;
  }

  private static OtherPart createOtherPart(boolean paired) {
    return new OtherPart("X-" + System.nanoTime(), "Custom Test Part", CodingScheme.SCT, paired);
  }

  private static void addModifiersToRegion(
      Attributes regionAttr, List<AnatomicModifier> modifiers) {
    if (modifiers.isEmpty()) {
      return;
    }

    var modSeq = regionAttr.newSequence(Tag.AnatomicRegionModifierSequence, modifiers.size());
    modifiers.forEach(modifier -> modSeq.add(createModifierAttributes(modifier)));
  }

  private static Attributes createModifierAttributes(AnatomicModifier modifier) {
    var attrs = new Attributes();
    attrs.setString(Tag.CodeValue, VR.SH, modifier.getCodeValue());
    attrs.setString(Tag.CodingSchemeDesignator, VR.SH, modifier.getCodingScheme().getDesignator());
    attrs.setString(Tag.CodeMeaning, VR.LO, modifier.getCodeMeaning());
    return attrs;
  }
}
