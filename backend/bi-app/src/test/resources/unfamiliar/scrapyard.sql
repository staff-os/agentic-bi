-- 单位相除、注释取值和动作字的开发库：废品回收与车间用电，两份业务互不相关。
create table scrap_intake (
  intake_id int primary key comment '回收单号',
  intake_date date comment '回收日期',
  scrap_kind varchar(20) comment '废品种类',
  haul_mode varchar(20) comment '运输方式',
  settle_mode smallint comment '结算方式（1现金 2转账 3月结）',
  scrap_weight decimal(10,2) comment '回收重量（吨）',
  haul_fee decimal(12,2) comment '运输费（元）'
);
comment on table scrap_intake is '废品回收单';
create table power_reading (
  reading_id int primary key comment '抄表单号',
  reading_date date comment '抄表日期',
  workshop varchar(20) comment '车间',
  machine_count int comment '开机台数（台）',
  run_days int comment '运转天数（天）',
  power_used decimal(12,2) comment '用电量（度）',
  power_fee decimal(12,2) comment '电费（元）'
);
comment on table power_reading is '车间抄表单';
create table grain_delivery (
  delivery_id int primary key comment '送货单号',
  delivery_date date comment '送货日期',
  gross_weight decimal(10,2) comment '毛重（吨）',
  net_weight decimal(10,2) comment '净重（吨）',
  delivery_fee decimal(12,2) comment '送粮费（元）'
);
comment on table grain_delivery is '粮食送货单';
insert into scrap_intake select x, dateadd('DAY', -mod(x, 40), date '2026-12-14'), array['废钢','废纸','废铝'][mod(x, 3) + 1],
  array['专线','拼车'][mod(x, 2) + 1], mod(x, 3) + 1, 1 + mod(x, 7) * 0.5, 80 + x * 3 from system_range(1, 90) as n(x);
insert into power_reading select x, dateadd('DAY', -mod(x, 40), date '2026-12-14'), array['一车间','二车间'][mod(x, 2) + 1],
  1 + mod(x, 4), 1 + mod(x, 3), 100 + x * 5, 60 + x * 4 from system_range(1, 80) as n(x);
insert into grain_delivery select x, dateadd('DAY', -mod(x, 40), date '2026-12-14'), 3 + mod(x, 5), 2 + mod(x, 5), 50 + x from system_range(1, 60) as n(x);
create schema gold;
create view gold.scrap as select * from public.scrap_intake where intake_date between date '2026-12-01' and date '2026-12-31';
create view gold.power as select * from public.power_reading where reading_date between date '2026-12-01' and date '2026-12-31';
