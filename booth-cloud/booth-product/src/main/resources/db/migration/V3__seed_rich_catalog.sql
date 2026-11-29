-- 丰富自营演示目录：3 品牌、6 分类（二级层次）、7 商品与 16 多规格 SKU（保留 V2 中的 id=1）

INSERT IGNORE INTO brand (id, name, first_letter, logo, sort, show_status)
VALUES (2, '青岚家居', 'Q', NULL, 1, 1),
       (3, '轻木数码', 'Q', NULL, 2, 1),
       (4, '素织生活', 'S', NULL, 3, 1);

INSERT IGNORE INTO category (id, parent_id, name, level, keywords, sort, nav_status, show_status)
VALUES (2, 1, '餐厨器皿', 2, '马克杯 陶瓷 餐具 饭盒', 1, 1, 1),
       (3, 1, '咖啡茶具', 2, '手冲壶 滤杯 茶具 随行杯', 2, 1, 1),
       (4, 0, '数码配件', 1, '充电 数据线 支架 键盘', 2, 1, 1),
       (5, 4, '桌面外设', 2, '支架 键盘 桌垫', 1, 1, 1),
       (6, 4, '充电线材', 2, '氮化镓 快充 数据线', 2, 1, 1),
       (7, 0, '居家服饰', 1, '纯棉 家居服 盖毯', 3, 1, 1);

INSERT IGNORE INTO product (id, category_id, brand_id, product_sn, name, sub_title, pic, price, original_price,
                             unit, sale, sort, publish_status, new_status, recommend_status, gift_integration,
                             brand_name, category_name, deleted)
VALUES (2, 2, 2, 'QL-CUP-202', '青岚白釉陶瓷手冲咖啡杯套组', '1280℃ 高温素烧，适配日常手冲与办公室冲泡',
        'https://picsum.photos/seed/booth-prod-2/600/600', 89.00, 129.00, '套', 186, 1, 1, 1, 1, 10, '青岚家居', '餐厨器皿', 0),
       (3, 3, 2, 'QL-KTL-305', '青岚细口手冲咖啡壶 600ml', '食品级 304 不锈钢天鹅颈导流嘴，控水稳定',
        'https://picsum.photos/seed/booth-prod-3/600/600', 149.00, 199.00, '把', 94, 2, 1, 1, 1, 15, '青岚家居', '咖啡茶具', 0),
       (4, 3, 2, 'QL-FLT-308', 'V60 肋骨陶瓷手冲滤杯', '螺旋导流筋设计，萃取均匀不堵水',
        'https://picsum.photos/seed/booth-prod-4/600/600', 59.00, 79.00, '个', 240, 3, 1, 0, 1, 5, '青岚家居', '咖啡茶具', 0),
       (5, 6, 3, 'QM-GAN-65W', '轻木 65W 氮化镓三口快充头', '双 C 口 + A 口多协议快充，折叠插脚便携差旅',
        'https://picsum.photos/seed/booth-prod-5/600/600', 119.00, 159.00, '个', 312, 4, 1, 1, 1, 12, '轻木数码', '充电线材', 0),
       (6, 5, 3, 'QM-STD-108', '铝合金折叠笔记本电脑支架', '六档角度调节，硅胶防滑保护机身',
        'https://picsum.photos/seed/booth-prod-6/600/600', 79.00, 109.00, '台', 165, 5, 1, 0, 1, 8, '轻木数码', '桌面外设', 0),
       (7, 5, 3, 'QM-PAD-900', '超纤皮革防水桌面大鼠标垫', '900×400mm 加宽桌面保护，双面双色可选',
        'https://picsum.photos/seed/booth-prod-7/600/600', 49.00, 69.00, '张', 278, 6, 1, 0, 0, 5, '轻木数码', '桌面外设', 0),
       (8, 7, 4, 'SZ-BLT-401', '素织新疆长绒棉针织空调盖毯', '水洗柔感工艺，四季度四季可用可机洗',
        'https://picsum.photos/seed/booth-prod-8/600/600', 169.00, 229.00, '条', 120, 7, 1, 1, 1, 16, '素织生活', '居家服饰', 0);

INSERT IGNORE INTO sku (id, product_id, sku_code, spec_data, price, stock, lock_stock, low_stock, sale)
VALUES (2, 2, 'QL-CUP-202-W250', JSON_ARRAY(JSON_OBJECT('key', '颜色', 'value', '月白'), JSON_OBJECT('key', '容量', 'value', '250ml')),
        89.00, 120, 0, 10, 102),
       (3, 2, 'QL-CUP-202-G320', JSON_ARRAY(JSON_OBJECT('key', '颜色', 'value', '烟灰'), JSON_OBJECT('key', '容量', 'value', '320ml')),
        99.00, 95, 0, 10, 84),
       (4, 3, 'QL-KTL-305-BLK', JSON_ARRAY(JSON_OBJECT('key', '颜色', 'value', '哑光黑'), JSON_OBJECT('key', '容量', 'value', '600ml')),
        149.00, 80, 0, 8, 58),
       (5, 3, 'QL-KTL-305-SLV', JSON_ARRAY(JSON_OBJECT('key', '颜色', 'value', '拉丝银'), JSON_OBJECT('key', '容量', 'value', '600ml')),
        149.00, 65, 0, 8, 36),
       (6, 4, 'QL-FLT-308-W12', JSON_ARRAY(JSON_OBJECT('key', '颜色', 'value', '素白'), JSON_OBJECT('key', '规格', 'value', '1-2人份')),
        59.00, 180, 0, 10, 145),
       (7, 4, 'QL-FLT-308-W24', JSON_ARRAY(JSON_OBJECT('key', '颜色', 'value', '素白'), JSON_OBJECT('key', '规格', 'value', '2-4人份')),
        69.00, 140, 0, 10, 95),
       (8, 5, 'QM-GAN-65W-WHT', JSON_ARRAY(JSON_OBJECT('key', '颜色', 'value', '冰川白'), JSON_OBJECT('key', '套装', 'value', '单头')),
        119.00, 200, 0, 15, 190),
       (9, 5, 'QM-GAN-65W-CAB', JSON_ARRAY(JSON_OBJECT('key', '颜色', 'value', '曜石黑'), JSON_OBJECT('key', '套装', 'value', '含100W快充线')),
        139.00, 150, 0, 15, 122),
       (10, 6, 'QM-STD-108-SLV', JSON_ARRAY(JSON_OBJECT('key', '颜色', 'value', '深空银'), JSON_OBJECT('key', '材质', 'value', '铝合金')),
        79.00, 160, 0, 10, 95),
       (11, 6, 'QM-STD-108-GRY', JSON_ARRAY(JSON_OBJECT('key', '颜色', 'value', '深空灰'), JSON_OBJECT('key', '材质', 'value', '铝合金')),
        79.00, 130, 0, 10, 70),
       (12, 7, 'QM-PAD-900-BWN', JSON_ARRAY(JSON_OBJECT('key', '颜色', 'value', '栗棕/灰'), JSON_OBJECT('key', '尺寸', 'value', '900×400mm')),
        49.00, 260, 0, 15, 160),
       (13, 7, 'QM-PAD-900-GRN', JSON_ARRAY(JSON_OBJECT('key', '颜色', 'value', '松绿/米'), JSON_OBJECT('key', '尺寸', 'value', '900×400mm')),
        49.00, 210, 0, 15, 118),
       (14, 8, 'SZ-BLT-401-OAT-S', JSON_ARRAY(JSON_OBJECT('key', '颜色', 'value', '燕麦米'), JSON_OBJECT('key', '尺寸', 'value', '120×150cm')),
        169.00, 90, 0, 8, 54),
       (15, 8, 'SZ-BLT-401-OAT-L', JSON_ARRAY(JSON_OBJECT('key', '颜色', 'value', '燕麦米'), JSON_OBJECT('key', '尺寸', 'value', '150×200cm')),
        199.00, 75, 0, 8, 42),
       (16, 8, 'SZ-BLT-401-BLU-S', JSON_ARRAY(JSON_OBJECT('key', '颜色', 'value', '雾霾蓝'), JSON_OBJECT('key', '尺寸', 'value', '120×150cm')),
        169.00, 85, 0, 8, 24),
       (17, 8, 'SZ-BLT-401-BLU-L', JSON_ARRAY(JSON_OBJECT('key', '颜色', 'value', '雾霾蓝'), JSON_OBJECT('key', '尺寸', 'value', '150×200cm')),
        199.00, 60, 0, 8, 0);

UPDATE home_banner
SET pic = 'https://picsum.photos/seed/booth-home-1/1200/360'
WHERE id = 1 AND pic LIKE '%via.placeholder.com%';

INSERT IGNORE INTO home_recommend (product_id, type, sort, status)
VALUES (2, 1, 1, 1),
       (3, 1, 2, 1),
       (5, 1, 3, 1),
       (8, 1, 4, 1),
       (2, 2, 1, 1),
       (4, 2, 2, 1),
       (5, 2, 3, 1),
       (6, 2, 4, 1);
