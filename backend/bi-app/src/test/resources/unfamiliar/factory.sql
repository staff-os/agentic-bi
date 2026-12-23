-- 盲测库三：制造执行。字母编码写在注释里，主键与外键名称相同但没有声明外键。
create table dim_line (
  line_code varchar(10) primary key comment '产线编码',
  line_name varchar(20) comment '产线名称',
  workshop varchar(20) comment '车间',
  plant varchar(20) comment '工厂'
);
comment on table dim_line is '产线';
create table dim_product (
  product_code varchar(20) primary key comment '产品编码',
  product_name varchar(40) comment '产品名称',
  series varchar(20) comment '产品系列'
);
comment on table dim_product is '产品';
create table prod_report (
  report_id int primary key comment '报工单号',
  line_code varchar(10) comment '产线编码',
  product_code varchar(20) comment '产品编码',
  work_date date comment '生产日期',
  shift varchar(2) comment '班次，D=白班，N=夜班',
  plan_qty int comment '计划产量（件）',
  good_qty int comment '合格数量（件）',
  scrap_qty int comment '报废数量（件）',
  work_hours decimal(8,2) comment '工时（小时）',
  energy_kwh decimal(10,2) comment '耗电量（度）'
);
comment on table prod_report is '生产报工';
create table eq_downtime (
  downtime_id int primary key comment '停机记录ID',
  line_code varchar(10) comment '产线编码',
  down_date date comment '停机日期',
  reason_type varchar(20) comment '停机原因',
  down_minutes int comment '停机时长（分钟）',
  repair_cost decimal(10,2) comment '维修费用（元）'
);
comment on table eq_downtime is '设备停机记录';
insert into dim_line select 'L' || lpad(x, 2, '0'), array['冲压一线','冲压二线','焊装一线','焊装二线','涂装线','总装一线','总装二线','注塑线','机加线'][x],
  array['冲压车间','冲压车间','焊装车间','焊装车间','涂装车间','总装车间','总装车间','注塑车间','机加车间'][x],
  array['苏州工厂','重庆工厂','苏州工厂','重庆工厂','苏州工厂','苏州工厂','重庆工厂','佛山工厂','佛山工厂'][x] from system_range(1, 9) as n(x);
insert into dim_product select 'P' || (1000 + x), array['前保险杠','后保险杠','左前车门','右前车门','引擎盖','仪表台','座椅骨架','轮毂','中控面板','后备箱盖','转向节','油箱'][x],
  array['外饰件','外饰件','车身件','车身件','车身件','内饰件','内饰件','底盘件','内饰件','车身件','底盘件','底盘件'][x] from system_range(1, 12) as n(x);
insert into prod_report select x, 'L' || lpad(mod(x * 5, 9) + 1, 2, '0'), 'P' || (1001 + mod(x * 7 + x / 9, 12)),
  dateadd(day, -mod(x * 13, 450) - 1, date '2026-12-15'), case when mod(x * 3 + x / 11, 5) < 3 then 'D' else 'N' end,
  110 + mod(x * 37, 60), 90 + mod(x * 29, 40) * case when mod(x * 5, 9) + 1 = 5 then 1 - 0.3 * greatest(0, month(dateadd(day, -mod(x * 13, 450) - 1, date '2026-12-15')) - 8) else 1 end,
  mod(x * 11, 9), 6 + mod(x * 7, 20) * 0.5, 50 + mod(x * 43, 300) from system_range(1, 7000) as n(x);
insert into eq_downtime select x, 'L' || lpad(mod(x * 7, 9) + 1, 2, '0'), dateadd(day, -mod(x * 11, 450) - 1, date '2026-12-15'),
  array['设备故障','换模','缺料','计划保养'][mod(x * 3 + x / 7, 4) + 1], 5 + mod(x * 31, 180), mod(x * 47, 2600) from system_range(1, 1500) as n(x);
create schema gold;
create view gold.r as select t.*, t.work_date d, l.line_name, l.workshop, l.plant, p.product_name, p.series from public.prod_report t join public.dim_line l on l.line_code = t.line_code join public.dim_product p on p.product_code = t.product_code;
create view gold.e as select t.*, t.down_date d, l.line_name, l.workshop, l.plant from public.eq_downtime t join public.dim_line l on l.line_code = t.line_code;
