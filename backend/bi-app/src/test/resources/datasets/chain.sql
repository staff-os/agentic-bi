-- 选数据集开发库：连锁零售。几张业务表有意使用相近的字段名。
create table ls_shop (
  shop_id int primary key comment '门店ID',
  shop_name varchar(40) comment '门店名称',
  city varchar(20) comment '城市'
);
comment on table ls_shop is '门店资料表';
create table ls_goods (
  goods_id int primary key comment '商品ID',
  goods_name varchar(40) comment '商品名称',
  category varchar(20) comment '品类'
);
comment on table ls_goods is '商品资料表';
create table ls_sale (
  sale_no varchar(20) primary key comment '销售单号',
  shop_id int comment '门店ID',
  goods_id int comment '商品ID',
  sale_date date comment '销售日期',
  cashier varchar(20) comment '收银方式',
  quantity int comment '数量（件）',
  sale_amount decimal(12,2) comment '销售金额（元）',
  discount_amount decimal(12,2) comment '优惠金额（元）',
  foreign key (shop_id) references ls_shop(shop_id),
  foreign key (goods_id) references ls_goods(goods_id)
);
comment on table ls_sale is '门店销售单';
create table ls_online (
  order_no varchar(20) primary key comment '网店订单号',
  goods_id int comment '商品ID',
  order_date date comment '下单日期',
  platform varchar(20) comment '电商平台',
  province varchar(20) comment '收货省份',
  quantity int comment '数量（件）',
  order_amount decimal(12,2) comment '订单金额（元）',
  discount_amount decimal(12,2) comment '优惠金额（元）',
  freight decimal(12,2) comment '运费（元）',
  foreign key (goods_id) references ls_goods(goods_id)
);
comment on table ls_online is '网店订单';
create table ls_purchase (
  purchase_no varchar(20) primary key comment '采购单号',
  goods_id int comment '商品ID',
  arrive_date date comment '到货日期',
  supplier varchar(40) comment '供应商',
  quantity int comment '数量（件）',
  purchase_amount decimal(12,2) comment '采购金额（元）',
  freight decimal(12,2) comment '运费（元）',
  foreign key (goods_id) references ls_goods(goods_id)
);
comment on table ls_purchase is '采购到货单';
create table ls_return (
  return_no varchar(20) primary key comment '退货单号',
  shop_id int comment '门店ID',
  goods_id int comment '商品ID',
  return_date date comment '退货日期',
  reason varchar(20) comment '退货原因',
  quantity int comment '数量（件）',
  refund_amount decimal(12,2) comment '退款金额（元）',
  foreign key (shop_id) references ls_shop(shop_id),
  foreign key (goods_id) references ls_goods(goods_id)
);
comment on table ls_return is '退货单';
insert into ls_shop select x, array['人民路','解放路','中山路','建设路','滨江路','学院路','和平路','长宁路'][x] || '店', array['南京','苏州','合肥','宁波'][mod(x * 3, 4) + 1] from system_range(1, 8) as n(x);
insert into ls_goods select x, array['保温杯','雨伞','毛巾','台灯','背包','风扇','拖鞋','水壶','抱枕','地垫','收纳箱','挂钟'][x], array['日用','家居','箱包','电器'][mod(x * 5, 4) + 1] from system_range(1, 12) as n(x);
insert into ls_sale select 'XS' || lpad(x, 7, '0'), mod(x * 5 + x / 7, 8) + 1, mod(x * 7 + x / 11, 12) + 1, dateadd(day, -mod(x * 17, 430) - 1, date '2026-12-15'), array['现金','扫码','刷卡'][mod(x * 2 + x / 5, 3) + 1], 1 + mod(x * 3, 5), 20 + mod(x * 131, 480) + mod(x, 7) * 0.9, mod(x * 29, 25) from system_range(1, 5000) as n(x);
insert into ls_online select 'WD' || lpad(x, 7, '0'), mod(x * 5 + x / 13, 12) + 1, dateadd(day, -mod(x * 19, 430) - 1, date '2026-12-15'), array['天猫','京东','拼多多'][mod(x * 2 + x / 9, 3) + 1], array['江苏省','浙江省','安徽省','山东省'][mod(x * 3 + x / 8, 4) + 1], 1 + mod(x * 7, 4), 25 + mod(x * 113, 560) + mod(x, 5) * 1.3, mod(x * 31, 40), 5 + mod(x * 3, 12) from system_range(1, 4200) as n(x);
insert into ls_purchase select 'CG' || lpad(x, 7, '0'), mod(x * 11 + x / 5, 12) + 1, dateadd(day, -mod(x * 13, 430) - 1, date '2026-12-15'), array['华美日用','宁波恒达','苏州锦程','义乌通源'][mod(x * 3 + x / 6, 4) + 1], 50 + mod(x * 37, 400), 800 + mod(x * 211, 9000) + mod(x, 9) * 2.1, 30 + mod(x * 17, 260) from system_range(1, 1500) as n(x);
insert into ls_return select 'TH' || lpad(x, 7, '0'), mod(x * 3 + x / 4, 8) + 1, mod(x * 5 + x / 3, 12) + 1, dateadd(day, -mod(x * 11, 430) - 1, date '2026-12-15'), array['质量问题','尺寸不合','不喜欢','发错货'][mod(x * 3 + x / 7, 4) + 1], 1 + mod(x, 3), 18 + mod(x * 97, 420) + mod(x, 6) * 0.7 from system_range(1, 1300) as n(x);
create schema gold;
create view gold.s as select t.*, t.sale_date d, h.shop_name, h.city, g.goods_name, g.category from public.ls_sale t join public.ls_shop h on h.shop_id = t.shop_id join public.ls_goods g on g.goods_id = t.goods_id;
create view gold.o as select t.*, t.order_date d, g.goods_name, g.category from public.ls_online t join public.ls_goods g on g.goods_id = t.goods_id;
create view gold.p as select t.*, t.arrive_date d, g.goods_name, g.category from public.ls_purchase t join public.ls_goods g on g.goods_id = t.goods_id;
create view gold.r as select t.*, t.return_date d, h.shop_name, h.city, g.goods_name, g.category from public.ls_return t join public.ls_shop h on h.shop_id = t.shop_id join public.ls_goods g on g.goods_id = t.goods_id;
