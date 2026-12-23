-- 单表问数开发库：汽修连锁。维修工单是一张宽表，配件出库关联供应商资料。
create table rp_supplier (
  supplier_id int primary key comment '供应商ID',
  supplier_name varchar(40) comment '供应商名称',
  region varchar(20) comment '供应商地区'
);
comment on table rp_supplier is '供应商资料表';
create table rp_order (
  order_no varchar(20) primary key comment '工单号',
  work_date date comment '维修日期',
  branch varchar(20) comment '门店',
  car_brand varchar(20) comment '车辆品牌',
  service_type varchar(20) comment '维修项目',
  technician varchar(20) comment '技师',
  labor_fee decimal(12,2) comment '工时费（元）',
  parts_fee decimal(12,2) comment '配件费（元）',
  hours decimal(8,1) comment '维修工时（小时）'
);
comment on table rp_order is '维修工单';
create table rp_part (
  part_no varchar(20) primary key comment '出库单号',
  supplier_id int comment '供应商ID',
  out_date date comment '出库日期',
  part_name varchar(20) comment '配件名称',
  quantity int comment '出库数量（件）',
  amount decimal(12,2) comment '出库金额（元）',
  foreign key (supplier_id) references rp_supplier(supplier_id)
);
comment on table rp_part is '配件出库单';
insert into rp_supplier select x, array['瑞达汽配','恒通配件','金轮贸易','远航汽配','顺达配件'][x], array['华东','华南','华东','华北','华南'][x] from system_range(1, 5) as n(x);
insert into rp_order select 'WX' || lpad(x, 7, '0'), dateadd(day, -mod(x * 17, 430) - 1, date '2026-12-15'), array['城东店','城西店','高新店','南站店'][mod(x * 3 + x / 7, 4) + 1], array['大众','丰田','本田','宝马','比亚迪'][mod(x * 7 + x / 5, 5) + 1], array['保养','钣喷','轮胎','电瓶'][mod(x * 5 + x / 9, 4) + 1], array['李强','王伟','赵磊','孙鹏','周凯','吴刚'][mod(x * 5 + x / 11, 6) + 1], 60 + mod(x * 131, 940) + mod(x, 7) * 0.9, 30 + mod(x * 173, 1900) + mod(x, 5) * 1.3, 0.5 + mod(x * 7, 12) * 0.5 from system_range(1, 3000) as n(x);
insert into rp_part select 'CK' || lpad(x, 7, '0'), mod(x * 3 + x / 7, 5) + 1, dateadd(day, -mod(x * 13, 430) - 1, date '2026-12-15'), array['机油','刹车片','火花塞','空调滤芯'][mod(x * 5 + x / 3, 4) + 1], 1 + mod(x * 7, 9), 40 + mod(x * 97, 860) + mod(x, 6) * 0.7 from system_range(1, 1800) as n(x);
create schema gold;
create view gold.o as select t.*, t.work_date d from public.rp_order t;
create view gold.p as select t.*, t.out_date d, s.supplier_name, s.region from public.rp_part t join public.rp_supplier s on s.supplier_id = t.supplier_id;
