-- 绑定本地自营商品工作室实拍图，消除外部随机图依赖
UPDATE product
SET name = 'Booth 自营简约陶瓷马克杯 350ml',
    sub_title = '釉下彩厚壁保温杯身，居家办公常备',
    pic = '/images/products/p1.jpg',
    sale = CASE WHEN sale = 0 THEN 152 ELSE sale END
WHERE id = 1;

UPDATE product SET pic = '/images/products/p2.jpg' WHERE id = 2;
UPDATE product SET pic = '/images/products/p3.jpg' WHERE id = 3;
UPDATE product SET pic = '/images/products/p4.jpg' WHERE id = 4;
UPDATE product SET pic = '/images/products/p5.jpg' WHERE id = 5;
UPDATE product SET pic = '/images/products/p6.jpg' WHERE id = 6;
UPDATE product SET pic = '/images/products/p7.jpg' WHERE id = 7;
UPDATE product SET pic = '/images/products/p8.jpg' WHERE id = 8;

UPDATE home_banner
SET pic = '/images/products/p2.jpg'
WHERE id = 1;
