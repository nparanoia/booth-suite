package com.booth.product.service;

import com.booth.product.entity.Attr;
import com.booth.product.entity.ProductAttrValue;
import com.booth.product.entity.Sku;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class ProductSearchDocServiceTest {

    @Test
    void versionUsesShanghaiEpochMillisAndIncludesAttrUpdateTime() {
        LocalDateTime productTime = LocalDateTime.of(2026, 1, 1, 8, 0, 0);
        LocalDateTime attrTime = LocalDateTime.of(2026, 2, 1, 12, 0, 0);
        long expectedProduct = productTime.atZone(ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli();
        long expectedAttr = attrTime.atZone(ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli();

        assertThat(ProductSearchDocService.epoch(productTime)).isEqualTo(expectedProduct);
        assertThat(ProductSearchDocService.epoch(null)).isEqualTo(1L);

        Sku sku = new Sku();
        sku.setUpdateTime(productTime);
        ProductAttrValue value = new ProductAttrValue();
        value.setAttrId(9L);
        value.setUpdateTime(productTime);
        Attr attr = new Attr();
        attr.setId(9L);
        attr.setUpdateTime(attrTime);

        assertThat(ProductSearchDocService.version(productTime, List.of(sku), List.of(value), Map.of(9L, attr)))
                .isEqualTo(expectedAttr);
    }
}
