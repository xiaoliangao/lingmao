package com.lingmao.scm.module.basic.service.impl;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class SkuCodesTest {

    @ParameterizedTest
    @CsvSource(value = {"XL,XL", "XXL,XXL", "2XL,2XL", "4XL,4XL", "40x50,40X50", "40cmx50cm,40X50",
            "40X50CM,40X50", "40*50,40X50", "40×50,40X50", "40cm×50cm,40X50", "40x50CM,40X50", "40MMX50毫米,40X50",
            "60cm,60", "15 cm,15", "M,M", "*,NULL", "cm,NULL", "'',NULL", "NULL,NULL"}, nullValues = "NULL")
    void specCode_removesEachDimensionUnit(String spec, String code) {
        assertThat(SkuCodes.specCodeOf(spec)).isEqualTo(code);
    }
}
