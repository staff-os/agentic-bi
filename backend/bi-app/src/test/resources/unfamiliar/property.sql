-- 复测库：物业管理。首轮盲测修正之后新写，运行前冻结。
create table dim_project (
  project_code varchar(10) primary key comment '项目编码',
  project_name varchar(40) comment '项目名称',
  district varchar(20) comment '所在区域',
  property_type varchar(20) comment '物业类型'
);
comment on table dim_project is '物业项目';
create table dim_vendor (
  vendor_id int primary key comment '服务商ID',
  vendor_name varchar(60) comment '服务商名称',
  vendor_level varchar(4) comment '服务商等级'
);
comment on table dim_vendor is '服务商名录';
create table fee_bill (
  bill_no varchar(20) primary key comment '账单编号',
  project_code varchar(10) comment '项目编码',
  bill_date date comment '出账日期',
  fee_type varchar(20) comment '收费项目',
  pay_state varchar(4) comment '缴费状态：Y=已缴，N=欠费',
  receivable decimal(12,2) comment '应收金额（元）',
  received decimal(12,2) comment '实收金额（元）'
);
comment on table fee_bill is '物业费账单';
create table repair_order (
  repair_id int primary key comment '报修单号',
  project_code varchar(10) comment '项目编码',
  vendor_id int comment '服务商ID',
  report_date date comment '报修日期',
  repair_type varchar(20) comment '报修类别',
  urgent int comment '是否加急：0-否 1-是',
  finish_hours decimal(8,1) comment '完成时长（小时）',
  material_cost decimal(10,2) comment '材料费（元）',
  labor_cost decimal(10,2) comment '人工费（元）'
);
comment on table repair_order is '报修单';
insert into dim_project select 'WY' || lpad(x, 2, '0'), array['金色家园','碧水湾','阳光城','翡翠公馆','滨江一号','创新大厦','梧桐里','紫荆花园'][x],
  array['城东','城西','高新'][mod(x, 3) + 1], array['住宅','写字楼','商铺'][case when x = 6 then 2 when x in (4, 7) then 3 else 1 end] from system_range(1, 8) as n(x);
insert into dim_vendor select x, array['安捷机电工程有限公司','华清管道服务有限公司','恒通电梯股份有限公司','佳洁环境服务有限公司','安捷消防科技有限公司'][x],
  array['A','B','C'][mod(x, 3) + 1] from system_range(1, 5) as n(x);
insert into fee_bill select 'ZD' || lpad(x, 7, '0'), 'WY' || lpad(mod(x * 5 + x / 13, 8) + 1, 2, '0'), dateadd(day, -mod(x * 19, 470) - 1, date '2026-12-15'),
  array['物业服务费','停车费','水电公摊'][mod(x * 2 + x / 6, 3) + 1], case when mod(x, 8) = 0 then 'N' else 'Y' end,
  90 + mod(x * 113, 700) + mod(x, 5) * 0.9, case when mod(x, 8) = 0 then 0 else 90 + mod(x * 113, 700) + mod(x, 5) * 0.9 end
from system_range(1, 6100) as n(x);
insert into repair_order select x, 'WY' || lpad(mod(x * 3 + x / 7, 8) + 1, 2, '0'), mod(x * 2 + x / 9, 5) + 1, dateadd(day, -mod(x * 7, 470) - 1, date '2026-12-15'),
  array['水管漏水','电路故障','电梯故障','门禁损坏'][mod(x * 3 + x / 10, 4) + 1], case when mod(x, 6) = 0 then 1 else 0 end,
  2 + mod(x * 23, 90) * 0.7, 20 + mod(x * 71, 600) + mod(x, 9) * 0.7, 50 + mod(x * 31, 260)
from system_range(1, 3300) as n(x);
create schema gold;
create view gold.a as select t.*, t.bill_date d, p.project_name, p.district, p.property_type from public.fee_bill t join public.dim_project p on p.project_code = t.project_code;
create view gold.r as select t.*, t.report_date d, p.project_name, p.district, p.property_type, v.vendor_name, v.vendor_level from public.repair_order t join public.dim_project p on p.project_code = t.project_code join public.dim_vendor v on v.vendor_id = t.vendor_id;
