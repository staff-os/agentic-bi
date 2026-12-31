-- 单字取值的开发库：苗木销售与体检登记。两份业务互不相关，取值都只有一个字。
create table seedling_sale (
  sale_id int primary key comment '销售单号',
  sale_date date comment '销售日期',
  species varchar(10) comment '树种',
  plot varchar(20) comment '苗圃',
  sale_amount decimal(12,2) comment '苗木销售额（元）'
);
comment on table seedling_sale is '苗木销售单';
create table checkup (
  checkup_id int primary key comment '体检单号',
  checkup_date date comment '体检日期',
  gender varchar(2) comment '性别',
  checkup_package varchar(20) comment '体检套餐',
  risk_level varchar(4) comment '风险等级',
  checkup_fee decimal(12,2) comment '体检费（元）'
);
comment on table checkup is '体检登记单';
insert into seedling_sale select x, dateadd('DAY', -mod(x, 40), date '2026-12-14'), array['松','竹','梅'][mod(x, 3) + 1],
  array['南坡苗圃','北坡苗圃'][mod(x, 2) + 1], 100 + x * 7 from system_range(1, 90) as n(x);
insert into checkup select x, dateadd('DAY', -mod(x, 40), date '2026-12-14'), array['男','女'][mod(x, 2) + 1],
  array['基础套餐','全面套餐','入职套餐'][mod(x, 3) + 1],
  array['高','中','低'][mod(x, 5) / 2 + 1], 200 + x * 3 from system_range(1, 80) as n(x);
create schema gold;
create view gold.sale as select * from public.seedling_sale where sale_date between date '2026-12-01' and date '2026-12-31';
create view gold.exam as select * from public.checkup where checkup_date between date '2026-12-01' and date '2026-12-31';
